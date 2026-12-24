---
title: 工作区文件监听与预览刷新对齐 ZCode 架构移植计划
type: plan
status: active
owner: wwz
created: 2026-12-16
last_reviewed: 2026-12-16
scope: domain + infrastructure + case + trigger + app + ui + docs
supersedes:
superseded_by:
---

# 工作区文件监听与预览刷新对齐 ZCode 架构移植计划

> 2026-12-22 计划审计确认已完成，归档。

> 目标：把 ZCode 的**文件系统 watcher 驱动工作区文件树与预览刷新**架构移植到 Cute-agent，
> 针对 Cute-agent 的 DDD 分层、canonical `/rows/stream` 单连接、`WorkspaceStore` 端口和版本化内容 URL 做适配。
>
> 核心原则只有一句：**工作区文件树和文件预览以真实文件系统为事实源，由 watcher 驱动失效和重读；
> Agent 事件只负责对话展示和低延迟提示，不再承担“文件树/预览必须刷新”的正确性责任。**
>
> 本文已于 2026-12-16 实施，实施记录和验证证据见第 12 节。

## 1. 背景与问题

### 1.1 现象一：后台子 Agent 写文件后，左侧“全部文件”不刷新

后台任务已经完成，右侧子 Agent 面板和文件 tab 里能看到新文件，但左侧“全部文件”仍停留在旧列表；
刷新页面或重新打开文件面板后才出现。

当前链路是：

```text
子 Agent 写文件
  -> WorkspaceFileEventPrinter 发布 workspace_file 到根会话事件总线
  -> SessionProjectionService 订阅 AgentSessionEventBus 并翻译成 workspace.changed 通知
  -> /rows/stream 的 notice 帧
  -> sessionNoticeBus
  -> useWorkspaceDirectoryBrowser / useSessionWorkspaceFiles
```

问题在于这条链路把“文件树是否刷新”绑在了 Agent 会话事件订阅的存活上：

- 根会话 run 收尾时，`AgentStreamProjection.completeSessionObservers()` 调用
  `eventBus.completeSession(request.getSessionId())`。
- `AgentSessionStreamHub.completeSession()` 会完成该会话的 `SessionSubscriber`；
  `SessionProjectionService` 的订阅被关闭，后续 `workspace_file` 帧不再进入行投影。
- 后台子 Agent 的写文件发生在根 run 结束之后，即使文件已经真实落盘，
  `workspace.changed` 也送不到已经打开的前端文件树。
- 页面刷新后 `/rows/stream` 重新建立快照并恢复订阅，所以列表又“突然正确”了。

相关现状代码：

- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentStreamProjection.java`
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/AgentSessionStreamHub.java`
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java`
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/WorkspaceFileUiEventAdapter.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/WorkspaceFileEventPrinter.java`

### 1.2 现象二：覆写文件后，右侧预览仍显示旧内容

文件已经重新写入成功，但已打开的右侧预览仍显示旧版本；手动点击预览头部的“刷新”后才更新。

当前链路里有两个叠加问题：

1. **主 Agent 覆写没有统一失效信号**  
   `WorkspaceFileEventPrinter` 目前主要挂在子 Agent 输出链路上；主 Agent 的 `workspace_write` /
   `workspace_edit` 直接写盘，不会像子 Agent 一样统一发布 `workspace_file` 失效通知。

2. **前端文件目录优先保留旧 manifest 的版本化 URL**  
   `ui/src/components/ActionView/workspaceFiles.ts` 的 `collectWorkspaceFiles` 会优先保留带
   `version` 的 workspace 清单条目；如果旧 manifest 还留在 catalog 中，主 Agent 覆写后的新文件事实
   没有进入 catalog，`ActionView` 仍用旧 `version` 的 URL 渲染预览。
   手动点击刷新时，`ActionView.refreshActiveFile()` 调用
   `agentWorkspaceApi.statFile()`，拿到新版本并写入 `fileOverrides`，所以手动刷新看起来有效。

相关现状代码：

- `ui/src/components/ActionView/ActionView.tsx`
- `ui/src/components/ActionView/workspaceFiles.ts`
- `ui/src/components/ActionView/fileTabFreshness.ts`
- `ui/src/services/agentWorkspace.ts`
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/file/WorkspaceFileApplicationService.java`
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/workspace/LocalFsWorkspaceStore.java`

### 1.3 为什么不能继续在旧链路上补丁

已有的两份计划分别解决了局部问题：

- `docs/plans/active/2026-11-30-workspace-file-realtime-tree-sync-plan.md`：
  把子 Agent 文件事件发布到根会话总线；
- `docs/plans/active/2026-12-13-workspace-preview-freshness-and-cache-plan.md`：
  版本化 URL + `stat` 对账 + 打开中预览的事件驱动更新。

但它们仍把 `workspace_file` / `workspace.changed` 当成文件树和预览的**主要失效源**。
只要事实源仍是“Agent 事件有没有送到”，以下来源就天然不可靠：

- 主 Agent 直接写盘；
- 后台子 Agent 在父 run 结束后写盘；
- 终端、外部编辑器、E2B 镜像同步写盘；
- SSE 断线、重连、会话订阅生命周期变化。

继续给 `workspace_file` 增加发送点，只会让文件新鲜度依赖越来越多的业务分支。
这次按 ZCode 的做法，把事实源换掉。
旧的文件失效消息链路（`workspace_file` / `workspace.changed`）不保留兼容，按第 3.6 节直接删除。

## 2. ZCode 的设计模型

### 2.1 一句话

ZCode 的文件树和预览不等待 Agent 事件，而是直接监听工作区文件系统：

- **文件树**：监听 workspace 根目录和当前展开的目录；
- **预览**：文件变化后重新读真实文件；
- **Agent 事件**：只用于时间线、工具卡和产物摘要，不是文件树/预览的正确性前提。

### 2.2 ZCode 的关键实现

| 层 | ZCode 实现 | 行为 |
|---|---|---|
| watcher 服务 | `packages/services/src/fileWatcher/fileWatcherService.ts` | 用 `fs.watch` 按目录建立 watcher；默认非递归；同一 watcher 150ms 防抖；事件带 `dirPath` 和可选的 `changedPath` |
| watcher 契约 | `packages/services/src/fileWatcher/fileWatcher.ts` | `watch({ path, recursive? })`、`unwatch({ id })`、`onDynamicChange(id)`、`disposeAll()` |
| 文件树监听范围 | `packages/ui/src/workspace-file-tree/useWorkspaceFileTreeWatchers.ts` | 只监听 workspace 根目录和当前展开目录；展开/折叠时动态注册/释放 |
| 文件树刷新策略 | `packages/ui/src/workspace-file-tree/useWorkspaceFileTreeData.ts` | watcher 只刷新发生变化的目录；300ms 防抖；并发上限 2；超过 50 个目录变化回退刷新根目录和展开目录；请求版本号防止旧结果覆盖新结果 |
| 目录删除/重命名 | `packages/ui/src/workspace-file-tree/useWorkspaceFileTreeData.ts` | 读取失败时裁剪旧子树并刷新父目录；手动刷新失败则保留旧树，不误判目录被删 |
| 文本预览 | `packages/ui/src/PreviewPane.tsx` | 通过 `fileService.readTextFile` 直接读真实文件，不依赖旧 artifact URL |
| PPTX 预览 | `packages/ui/src/hooks/usePptxFileWatch.ts`、`PreviewPane.tsx` | 监听文件所在目录；`changedPath` 匹配后递增 `reloadGeneration`；重新 `stat`、分段读取并校验文件大小 |
| tab 身份 | `packages/ui/src/lib/workspaceSidePane.ts` | 同一文件使用稳定 `sourceKey` 复用预览 tab，但文件源变化时替换内容 |
| 远端工作区 | `packages/desktop/src/host/remoteWorkspaceServiceCollection.ts` | 远端 workspace 也注册同一个 `IFileWatcherService`，watcher 在文件所在端执行 |
| 子 Agent | `apps/zcode-cli/packages/core/src/subagent/runner.ts` | 子 Agent 携带同一个 `workingDirectory` / `workspaceRoot`；写工作区文件自然触发同一个 watcher |

### 2.3 ZCode 值得移植的四条不变量

1. **工作区文件系统是唯一事实源。**  
   文件列表和预览的新鲜度来自真实文件，不来自“某个 Agent 事件是否发到前端”。

2. **监听范围是根目录 + 已展开目录，不是整棵 Agent 树。**  
   只为用户当前看得见的目录建立 watcher，避免大仓库全量扫描和无效监听。

3. **watcher 事件只是“失效信号”，不是文件数据。**  
   收到事件后重新读目录或 `stat` 文件，前端不直接拿事件载荷拼文件树。

4. **预览 tab 身份稳定，内容可以替换。**  
   同一个相对路径始终是同一个 tab；刷新只更新版本、URL 和内容，不创建重复 tab，也不改变用户当前选择。

### 2.4 ZCode 的 `outputFile` 不是工作区文件

ZCode 子 Agent 的运行档案 `outputFile` 属于运行过程产物，不是用户工作区的交付文件。
文件树和预览只关心 `workspaceRoot` 下的真实文件，二者不能混为一谈。
Cute-agent 当前也没有 Agent `outputFile` 设计，本次移植不引入它。

## 3. Cute-agent 目标架构

### 3.1 总体结构

```text
主 Agent / 子 Agent / 后台 Agent / 终端 / 外部编辑器 / E2B 镜像同步
        │ 写真实文件
        ▼
Workspace 根目录（WorkspaceService 解析的 root）
        │
        ▼
LocalFsWorkspaceFileWatcher（infrastructure）
        │ 150ms 防抖，输出 dirPath + 可选 changedPath
        ▼
WorkspaceFileWatchApplicationService（case）
        │ 会话授权、路径校验、注册/释放、路由到观察会话
        ▼
SessionProjectionService.publishWorkspaceWatchNotice()
        │ 直接写入当前 /rows/stream 的 live sinks
        ▼
canonical /rows/stream notice（kind = workspace.watch）
        │ leader SSE 收到后通过 BroadcastChannel 转发 follower tab
        ▼
前端 workspaceFileWatch 消费：
  ├─ 左侧文件树：按目录刷新
  ├─ 会话文件清单：stat 受影响文件或重读清单
  └─ 右侧预览：重新 stat + 版本化 URL / reloadGeneration 重载
```

### 3.2 为什么复用 `/rows/stream`，不新增第二条 SSE

ZCode 的 watcher 事件能通过一条 RPC 通道复用，不需要每个目录开一条连接。
Cute-agent 的对应物是已经收敛好的 canonical `/rows/stream`：

- `docs/plans/active/2026-12-10-session-stream-connection-budget-root-fix-plan.md`
  已经明确 `/rows/stream` 是会话展示的唯一实时来源，浏览器同源连接数有预算；
- `sessionConnection` 已经把 leader 收到的原始帧通过 `BroadcastChannel` 转发给 follower tab；
- `SessionProjectionService` 已经提供 `publishSessionTitleNotice()` 这种“run 结束后仍向活 sink
  直接补 notice”的先例。

因此本次不新增 `/api/agent/workspace/watch/stream`，而是：

1. 用 HTTP `POST/DELETE` 管理目录 watcher 注册；
2. 用现有 `/rows/stream` 的 `notice` 帧下发 `workspace.watch`；
3. 在 `SessionProjectionService` 中新增直接广播入口，不经过 `AgentSessionEventBus` 的 run 订阅。

这样既保持 ZCode “watcher 独立于 Agent run 生命周期”的设计模型，也不破坏 Cute-agent 的单连接预算。

### 3.3 后端分层设计

#### 3.3.1 Domain：文件监听端口

新增 domain 端口（与 `WorkspaceStore` 同属工作区能力，不依赖 Spring/HTTP）：

```java
public interface WorkspaceFileWatcher {
    WatchRegistration watch(Path workspaceRoot, String relativeDir, boolean recursive);

    void unwatch(String watchId);

    AutoCloseable subscribe(String watchId, Consumer<WorkspaceFileWatchEvent> listener);

    void disposeAll();
}
```

事件只暴露工作区相对路径，避免把宿主机绝对路径带到 API 和前端：

```java
public record WorkspaceFileWatchEvent(
        String watchId,
        String dirPath,        // "" 表示工作区根目录；其余为工作区相对路径
        String changedPath,    // 可选；只有防抖窗口内唯一明确变更路径时才带
        boolean invalidated    // 目录删除、重命名、WatchService overflow 等
) {}
```

#### 3.3.2 Infrastructure：本地文件监听实现

新增 `LocalFsWorkspaceFileWatcher`，职责：

- 使用 `java.nio.file.WatchService` 监听目录，而不是每个目录起一个线程；
- 对外仍是 ZCode 风格的 per-directory `watch/unwatch` 注册；
- 内部按 `(workspaceRoot, relativeDir, recursive)` 复用底层 OS watcher，
  多个前端注册共享同一个 watcher，引用计数归零才释放；
- 每个注册独立 150ms 防抖：
  - 防抖窗口内只有一个明确路径：事件带 `changedPath`；
  - 多个路径或路径未知：省略 `changedPath`，让前端重读整个目录；
- `OVERFLOW`、目录被删除、`WatchKey` 失效：发出 `invalidated=true`，不抛异常到上层；
- 用 `WorkspaceService.resolveSessionWorkspaceRootReadOnly()` 解析根目录，
  用 `WorkspacePathGuard` 保证 `relativeDir` 不越界；
- 不跟随符号链接，和 `LocalFsWorkspaceStore` 的排除规则保持一致；
- 进程关闭时 `disposeAll()` 释放全部 `WatchKey` 和线程。

`cute-tool` 的 E2B 同步当前以本地 workspace 为用户可见真相源，远端执行镜像同步落盘后，
本地 watcher 会自然看到变化。纯远端、没有本地落盘的 `WorkspaceStore` 未来只需提供同端口实现；
本计划不伪造轮询兜底。

#### 3.3.3 Case：注册编排与事件路由

新增 `WorkspaceFileWatchApplicationService`：

1. 用现有 `ConversationSessionAuthorizationService` 校验 `userId + sessionId` 访问权；
2. 通过 `WorkspaceService.resolveSessionWorkspaceRootReadOnly(sessionId)` 解析真实 workspace 根，
   并解析 canonical `rootSessionId`（需要把 `WorkspaceService` 里现有的根会话解析能力公开成可复用方法）；
3. 调用 `WorkspaceFileWatcher.watch(...)` 注册目录，返回 `watchId`；
4. 记录 `watchId -> { userId, viewSessionId, rootSessionId, relativeDir }`；
5. 订阅 watcher 事件，映射成 `workspace.watch` notice：

```json
{
  "kind": "workspace.watch",
  "source": "watcher",
  "rootSessionId": "root-session",
  "sessionId": "view-session",
  "watchId": "watch-123",
  "dirPath": "reports",
  "changedPath": "reports/summary.pdf",
  "eventType": "changed"
}
```

   - `changedPath` 存在：前端只重读该路径 / 父目录；
   - `changedPath` 不存在：前端重读 `dirPath` 这一层；
   - `invalidated=true`：前端裁剪该目录子树并刷新父目录；
   - 同一个 watcher 被多个观察会话注册时，按不同 `viewSessionId` 各发一份，
     保证根会话视图和子会话工作区视图都能收到；
6. 提供 `unwatch(userId, watchId)`，校验归属后释放；
7. 会话 `/rows/stream` 最后一个 sink 关闭时，清理该观察会话的 watcher 注册；
   进程关闭时 `disposeAll()`；
8. 对每个会话设置 watcher 数量上限（例如 256），超限返回结构化失败，防止异常前端拖垮服务。

`SessionProjectionService` 新增直接广播入口：

```java
public void publishWorkspaceWatchNotice(String sessionId, Map<String, Object> payload)
```

实现方式与现有 `publishSessionTitleNotice` 一致：找到当前 `LiveSession`，直接调用
`live.broadcastNotice(payload)`，不依赖 `AgentSessionEventBus` 订阅是否还在。
只要 `/rows/stream` 还有 sink，run 是否结束不影响 watcher 通知送达。

#### 3.3.4 前置根因修复：run 终态不能误杀持久观察订阅

即使 watcher 通知不依赖 `AgentSessionEventBus`，`completeSession()` 误完成
`SessionProjectionService` 订阅仍然是现有 canonical 流丢失后续通知的根因。

本次同期修复：

- 区分“run 终态完成”与“会话观察订阅完成”；
- `AgentStreamProjection.completeSessionObservers()` 不应让
  `SessionProjectionService` 的持久观察订阅被 `AgentSessionStreamHub` 的 `SessionSubscriber.complete()`
  关闭；
- 保留现有 per-run 连接收口语义，只调整 session-scoped 订阅的完成边界；
- 新增回归测试：run 结束后 canonical `/rows/stream` 仍能收到
  `session.title` / `workspace.watch` 这类 session-scoped notice；
  新 run 到来时也不会重复订阅或丢帧。

#### 3.3.5 Trigger：HTTP 注册接口

新增 `AgentWorkspaceWatchController`（与 `AgentWorkspaceController` 同属工作区读取面）：

```text
POST   /api/agent/workspace/watch
       body: { sessionId, path?, recursive? }
       resp: { watchId, rootSessionId, dirPath, recursive }

DELETE /api/agent/workspace/watch/{watchId}
       resp: 204 / 结构化失败
```

约束：

- 必须走现有登录态与 session 归属校验；
- `path` 是工作区相对目录，空值或省略表示根目录；
- 服务端不接受绝对路径，不返回绝对路径；
- `recursive` 默认 `false`；文件树只使用非递归监听；
- 返回体不包含宿主机路径。

### 3.4 前端设计

#### 3.4.1 新增 watcher API 与事件类型

在 `ui/src/services/agentWorkspace.ts` 增加：

```ts
watchDirectory(sessionId: string, params: { path?: string; recursive?: boolean }): Promise<{
  watchId: string;
  rootSessionId: string;
  dirPath: string;
  recursive: boolean;
}>;

unwatchDirectory(watchId: string): Promise<void>;
```

在 `ui/src/conversation/data/sessionNoticeBus.ts` 的类型层补充
`WorkspaceWatchNotice` 解析辅助（可以放在 `workspaceFileWatch.ts` 中，避免总线承担业务解析）：

```ts
type WorkspaceWatchEvent = {
  kind: "workspace.watch";
  source: "watcher";
  rootSessionId: string;
  sessionId: string;
  watchId?: string;
  dirPath: string;
  changedPath?: string;
  eventType: "changed" | "invalidated";
};
```

#### 3.4.2 `useWorkspaceFileTreeWatchers`（对齐 ZCode）

新增 `ui/src/components/ActionView/useWorkspaceFileTreeWatchers.ts`：

- 输入：
  - `sessionId`
  - `watchedDirectoryPaths: Set<string>`（`""` 根目录 + 当前展开目录）
  - `enabled`（工作区可见/激活时才监听）
  - `onDirectoryChange(dirPath)`
- 维护：
  - `registrations: Map<relativeDir, { watchId, unwatch }>`
  - `pendingRegistrationPaths`
  - `watcherGenerationRef`（切换会话/工作区/服务时让旧异步注册失效并 unwatch）
- 展开目录时注册 `watch({ path: relativeDir, recursive: false })`；
  折叠目录时 `unwatch(watchId)`；
- 组件卸载、会话切换、工作区隐藏时释放全部注册；
- 注册失败只记录告警，不阻塞文件树首次加载和手动刷新；
- 收到 `/rows/stream` 快照（重连/切回会话）时重新对齐 watcher 注册，
  并让文件树刷新根目录 + 已展开目录，弥补断线期间未送达的事件。

#### 3.4.3 `useWorkspaceDirectoryBrowser` 改造

当前 `useWorkspaceDirectoryBrowser` 已经有按层懒加载、目录缓存、请求 token 和
`workspace.changed` 消费；本次保留按层懒加载、目录缓存和请求 token，
删除旧 `workspace.changed` 消费，替换为 watcher 事件，并补齐 ZCode 的刷新策略：

1. **把展开状态提升到 hook**

   `WorkspaceFileTree` 当前把 `expanded` 放在每个 `TreeNode` 内部，
   `useWorkspaceDirectoryBrowser` 无法知道哪些目录已展开，也就无法按 ZCode 方式监听
   “根目录 + 展开目录”。

   改造为：

   - `useWorkspaceDirectoryBrowser` 维护 `expandedPaths: Set<string>`；
   - 暴露 `toggleDirectory(path, expanded)` 或受控 `expandedPaths` + `onToggleDirectory`；
   - `WorkspaceFileTree` 支持受控展开状态，同时保留无 hook 场景的本地兜底；
   - `TaskFileSidebar` 与 `WorkspaceHomePanel` 复用同一份展开状态。

2. **监听集合**

   ```ts
   const watchedDirectoryPaths = useMemo(
     () => new Set(["", ...expandedPaths]),
     [expandedPaths]
   );
   ```

   通过 `useWorkspaceFileTreeWatchers` 注册；只有 `enabled`（工作区实际可见）时才注册。
   工作区收起时释放 watcher 并标记 `dirty=true`，重新展开时刷新根目录 + 展开目录。

3. **watcher 刷新队列**

   收到 `workspace.watch` 后：

   - 把 `event.dirPath` 加入 `pendingWatchRefreshPaths`；
   - 300ms 防抖合并；
   - 如果待刷新目录数超过 `50`，回退刷新 `["", ...expandedPaths]`；
   - 否则并发上限 `2` 逐目录重读，不扫整棵树；
   - 使用 `workspaceGeneration + refreshBatchVersion + per-directory requestToken`
     防止旧请求晚返回覆盖新目录；
   - watcher 刷新时，目录读取失败按“目录可能被删除/重命名”处理：
     裁剪该目录及后代 layer，刷新父目录；
   - 手动刷新失败仍保留旧树并显示错误，不误删用户看到的内容。

4. **彻底删除旧失效消息消费**

   - 删除 `useWorkspaceDirectoryBrowser` 中对 `workspace.changed` 的订阅、
     `paths` 解析、按路径 `stat` 以及相关兼容分支；
   - 文件树只消费 `workspace.watch`；
   - 重连/快照时由 `useWorkspaceFileTreeWatchers` 重新对齐 watcher 注册，
     并刷新根目录 + 展开目录；不再由 `sessionConnection` 伪造 `workspace.changed` 快照通知；
   - 旧 `workspace_file` 控制帧不再进入文件树，不存在“watcher 与旧通知双发”的兼容分支。

#### 3.4.4 `useSessionWorkspaceFiles` 改造

`ui/src/pages/Home/useSessionWorkspaceFiles.ts` 是会话级完整清单缓存，服务于 catalog、
结论卡文件匹配和自动打开最新文件。它也需要消费 watcher 事件：

- 收到 `workspace.watch`：
  - `changedPath` 存在且当前清单已加载：只 `statFile(changedPath)`，按 120ms 防抖合并，
    单批最多 20 个路径，更新缓存中的对应条目；
  - `changedPath` 缺失、`invalidated=true` 或 `stat` 失败：120ms 防抖后重读完整清单；
- 保留当前 request version 防旧结果覆盖新结果；
- 清单尚未加载时忽略 watcher 事件，避免后台会话产生无意义请求；
- 删除 `workspace.changed` 消费；同时删除 `useConversationStream` 中
  `workspace_file` / `workspace.changed` 解析和 `onWorkspaceFilesChanged` 回调链，
  由 `useSessionWorkspaceFiles` 直接订阅 `workspace.watch`；
- 该 hook 只更新当前会话可见的清单，不改变其他会话缓存。

#### 3.4.5 预览 watcher 与 `ActionView` 刷新

新增 `ui/src/components/ActionView/useWorkspaceFilePreviewWatch.ts`：

- 输入：`sessionId`、当前选中文件的 `relativePath`、`enabled`；
- 计算文件所在目录（根目录文件为 `""`），注册一个目录 watcher；
- 收到 `workspace.watch` 时：
  - `changedPath` 存在且与当前文件规范化路径相同：触发重载；
  - `changedPath` 缺失：保守触发重载（同 ZCode `usePptxFileWatch` 的行为）；
  - `invalidated=true`：触发一次 `stat`，文件不存在则进入缺失态；
- 120ms 防抖，避免 Agent 连续写入导致反复重载；
- 文件切换或预览关闭时 unwatch；
- 与文件树 watcher 共用服务端 watcher，不增加额外 OS watcher 数量。

`ActionView` 刷新逻辑调整：

1. 把 `refreshActiveFile` 拆成两种来源：
   - 手动刷新：保留当前“先 `stat`，版本未变提示文件未变化”的语义；
   - watcher 刷新：不弹“文件未变化”，而是始终重新对账并刷新预览。
2. watcher 刷新流程：

   ```text
   workspace.watch
     -> useWorkspaceFilePreviewWatch 递增 reloadGeneration
     -> ActionView 调 statFile(relativePath)
     -> 更新 fileOverrides / openTabs 的 version、url、size、modifiedAt
     -> 递增 reloadGeneration，强制 renderer 重读
   ```

3. **版本碰撞的兜底**

   现有 `version` 由 `mtime + size + fileKey` 生成，极短时间内的同大小覆写可能得到相同
   `version`。watcher 刷新不能只依赖“version 是否变化”：

   - 每次 watcher 驱动刷新都递增 `reloadGeneration`；
   - 预览 URL 在本次渲染中附加一次性 `rev=<reloadGeneration>` 查询参数，
     让浏览器把它当作新的资源 URL，绕过旧 `immutable` 缓存；
   - 服务端对带 `rev` 的请求返回 `Cache-Control: no-cache`（或至少不返回 immutable），
     确保即使 `v` 相同也重新读取真实文件；
   - `rev` 只用于当前渲染，不写回持久 catalog，避免污染文件身份。

4. **tab 身份稳定**

   继续使用 `workspaceFileKey`（`relativePath` 优先）和 `workspaceTabKey` 作为 tab 身份。
   刷新只替换同一 tab 的 URL / version / 内容，不新建 tab，不改变当前选中 tab。

5. **缺失态**

   `statFile` 返回不存在或 watcher 报 `invalidated` 时，将 tab 标记为 missing，
   显示缺失原因；不要继续展示旧内容且不提示。

6. **可访问性与体验**

   - 给预览头部“刷新”按钮补 `aria-label="刷新"`，与左侧文件栏按钮一致；
   - 顺带核对预览头部其它纯图标按钮的 `title` / `aria-label` 一致性；
   - 刷新时尽量复用现有 `workspaceTabScrollRestore` 保持滚动位置；必须 remount 的
     PDF/PPTX 渲染器优先恢复锚点或滚动比例。

### 3.5 ZCode 与 Cute-agent 映射表

| ZCode 设计 | Cute-agent 适配 |
|---|---|
| `IFileWatcherService.watch/unwatch/onDynamicChange` | `WorkspaceFileWatcher` 端口 + `LocalFsWorkspaceFileWatcher` + `WorkspaceFileWatchApplicationService` + `POST/DELETE /api/agent/workspace/watch` |
| 单条 RPC 通道复用 watcher 事件 | 复用 canonical `/rows/stream` 的 notice 通道，不新增 SSE |
| `fs.watch` + 150ms 防抖 + `changedPath` | Java `WatchService` + 150ms 防抖 + 相对路径 `changedPath` |
| workspace 根 + 展开目录监听 | `""` + `expandedPaths` 监听集合，隐藏时释放 |
| 300ms 防抖、并发 2、50 目录阈值 | 同样参数和回退策略，加请求版本保护 |
| 目录删除裁剪子树并刷父目录 | watcher 刷新失败时裁剪 layer、刷新父目录；手动刷新失败保留旧树 |
| 预览直接读真实文件 | 保留现有 HTTP 内容接口，但由 watcher 驱动 `stat` + 版本化 URL + `reloadGeneration` |
| PPTX 目录 watcher + `reloadGeneration` | 抽成通用 `useWorkspaceFilePreviewWatch`，覆盖所有文件预览类型 |
| `workspaceSidePane` 稳定 `sourceKey` | 复用现有 `workspaceFileKey` / `workspaceTabKey`，只替换内容不换 tab |
| 远端 workspace 注册同一 watcher 服务 | 本地/E2B 镜像落盘由本地 watcher 捕获；未来纯远端实现同端口 |
| Agent 事件与文件树/预览解耦 | 删除旧 `workspace_file` / `workspace.changed` 文件失效链路；文件树/预览只消费 `workspace.watch` |

### 3.6 旧文件失效消息链路移除清单

本次不保留旧链路兼容，以下内容全部删除或收敛，不能留下“旧消息还能触发文件树/预览”的分支。

#### 后端移除

- 删除 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/adapter/port/WorkspaceFileUiEventPort.java`；
- 删除 `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/WorkspaceFileUiEventAdapter.java`；
- 删除 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/WorkspaceFileEventPrinter.java`
  中“发布根会话 `workspace_file` 事件”的职责；
- 删除 `SubAgentRunner` 对 `WorkspaceFileEventPrinter` 的包装和
  `resolveWorkspaceFileUiEventPort()`；
- 删除 `CuteRuntimeDependencies` / `CuteRuntimeAutoConfiguration` 中
  `WorkspaceFileUiEventPort` 字段、getter 和装配；
- 删除 `SessionProjectionService.noticePayload()` 的 `case "workspace_file"` 分支、
  `workspace.changed` 生成逻辑和只为此服务的 `workspaceChangedPaths()` / `collectPaths()`；
- 删除 `ConversationLiveProjector` 中为 `workspace_file` 保留的忽略逻辑；
- 删除 `AgentSessionStreamFrame` 中“会话树文件同步使用 `workspace_file`”的协议说明；
- 删除对应测试和夹具：
  `WorkspaceFileUiEventAdapterTest`、`WorkspaceFileEventPrinterTest`，
  以及 `SessionProjectionServiceTest` / `ConversationLiveProjectorTest` /
  `ConversationFrameWireTest` 中 `workspace_file` / `workspace.changed` 用例。

#### 前端移除

- 删除 `ui/src/utils/chat/workspaceFileEvents.ts` 及其测试；
- 删除 `useConversationStream` 中：
  - `workspace_file` 控制包白名单；
  - `readWorkspaceFileEvent` 解析；
  - `workspace.changed` 通知分支；
  - `onWorkspaceFilesChanged` 参数和调用；
- 删除 `Home` → `ChatView` → `useConversationStream` 的
  `onWorkspaceFilesChanged` / `applyLiveWorkspaceFiles` 旧事件回调链；
- 删除 `sessionConnection` 在快照时伪造的
  `emitSessionNotice(..., { kind: "workspace.changed", source: "snapshot" })`；
- 删除 `useWorkspaceDirectoryBrowser` / `useSessionWorkspaceFiles` 中
  `workspace.changed` 订阅和 `paths` 兼容分支；
- 删除 `sseParsers`、`sessionNoticeBus`、`sessionConnection`、
  `conversation/protocol` fixtures 和测试中 `workspace_file` / `workspace.changed` 用例；
- 新增的 `workspace.watch` 是唯一的工作区文件失效通知，不新增旧 kind 别名。

#### 保留边界

- 保留普通单会话时间线里的 `file` 事件、工具卡和产物摘要；它们不是跨会话工作区失效消息；
- 若子 Agent 隔离流不可用、需要回退到父流，仍可在父流 printer 包装处保留最小的
  `workspaceOnly` 时间线隔离标记，避免子 Agent 文件卡混入父时间线；
  该隔离逻辑不再发布任何根会话文件事件，也不携带 `workspace_file` 协议。

## 4. 目标与非目标

### 4.1 目标

1. 后台子 Agent 在根 run 结束后写文件，左侧“全部文件”在 1 秒内自动出现新文件，无需刷新。
2. 主 Agent、子 Agent、外部编辑器覆写已打开文件，右侧预览自动更新到最新内容。
3. 文件树只监听根目录和展开目录，只刷新变化目录，不做全仓扫描。
4. 不新增 SSE 长连接；复用 `/rows/stream` 的 notice 通道，保持连接预算。
5. 多标签页、会话切换、重连、子会话工作区视图都能收敛到正确文件状态。
6. 文件树、预览、tab 身份、缓存版本和缺失态保持一致，不产生重复 tab 或旧 URL 复活。
7. 新增实现和回归测试，并同步更新受影响的架构/参考文档。

### 4.2 非目标

- 不引入 Agent `outputFile` / 运行档案体系。
- 不改变工作区路径守卫和会话树共享 workspace 的产品边界。
- 不把工作区 HTTP 文件接口改写成 RPC 文件服务；保留现有版本化 URL 和 `/content` 契约。
- 不新增第二条 SSE 长连接，不为每个展开目录单独开连接。
- 不新增任何 `workspace_file` / `workspace.changed` 文件失效消息；
  旧链路按第 3.6 节直接删除，不保留兼容分支。
- 不改时间线、工具卡和产物摘要的既有展示协议。
- 不重写 PDF/PPTX/Office/HTML 等预览渲染器；只调整预览数据源刷新和重载触发。
- 不改数据库表结构，不新增 Execution Ledger 表。

## 5. 成功标准

1. **后台文件可见**：根会话已停止/收尾后，后台子 Agent 写新文件，左侧文件树自动出现，
   不需要刷新页面或重新打开面板。
2. **覆写自动刷新**：已打开的文本、Markdown、HTML、图片、PDF、Office、PPTX 预览，
   被主 Agent 或外部写入覆写后自动显示新内容；不需要手动点刷新。
3. **同版本碰撞可刷新**：同一文件在极短时间内被同大小内容覆写，watcher 刷新仍能触发重新读取，
   不命中旧 `immutable` 缓存。
4. **监听范围正确**：只监听 workspace 根和当前展开目录；未展开子目录不建立 watcher；
   隐藏工作区不保留 watcher。
5. **请求不失控**：连续 60 个文件变化时，UI 防抖合并，刷新并发不超过 2；
   超过 50 个目录时回退刷新根目录和展开目录，不出现请求风暴或页面卡死。
6. **旧响应不覆盖新结果**：并发刷新和 `stat` 返回乱序时，文件树和预览保持最新版本。
7. **目录删除/重命名**：旧子树被裁剪，父目录刷新；已打开预览进入缺失态。
8. **重连收敛**：断线/重连、切会话、刷新页面后，watcher 重新注册并刷新根 + 展开目录，
   不依赖漏掉的 watcher 事件补发。
9. **多标签页一致**：同一会话两个标签页都能更新；关闭一个标签页不影响另一个；
   不出现 watcher 泄漏或重复注册风暴。
10. **子会话视图一致**：从子 Agent 工作区视图打开文件时，同样能收到同一 workspace 的变化。
11. **无障碍一致**：右侧预览刷新按钮具有可访问名称 `刷新`，与左侧刷新按钮一致。
12. **旧链路已删除**：代码中不再存在 `workspace_file` / `workspace.changed` 文件失效链路，
    也不存在 watcher 与旧通知双发的兼容分支。
13. **无回归**：现有文件树懒加载、手动刷新、版本化缓存、工具卡打开文件、单会话时间线文件卡行为不变。

## 6. 实施步骤

### P0：前置根因修复与契约冻结（0.5–1 天）

目的：先解决“run 终态误杀持久观察订阅”的根因，避免新 watcher 通道之外仍有旧链路继续丢通知。

1. 调整 `AgentStreamProjection` / `AgentSessionStreamHub` / `SessionProjectionService`
   的完成边界：
   - run 终态只收口 per-run 观察连接；
   - session-scoped 的 `SessionProjectionService` 订阅不因 run 结束被 `complete()` 关闭；
   - 保留下一轮 run 到来时的 resync/resume 行为。
2. 在 `SessionProjectionService` 增加 `publishWorkspaceWatchNotice(sessionId, payload)`，
   复用 `LiveSession.broadcastNotice`，并验证在 `completed=true` 且仍有 sink 时可送达。
3. 补回归测试：
   - `AgentSessionStreamHubTest` / `AgentStreamProjectionCompletionTest`：
     run 结束后 session 订阅不被误杀，下一轮不重复订阅；
   - `SessionProjectionServiceTest`：run 结束后 direct notice 仍送达 live sink；
     无 sink 时安全忽略。

完成标志：现有 canonical `/rows/stream` 在 run 结束后仍能收到 session-scoped notice。

### P1：后端 watcher 核心与注册接口（2–3 天）

1. Domain：
   - 新增 `WorkspaceFileWatcher`、`WorkspaceFileWatchEvent`、`WatchRegistration`；
   - 在 `WorkspaceService` 暴露可复用的 canonical root session 解析方法。
2. Infrastructure：
   - 新增 `LocalFsWorkspaceFileWatcher`（`WatchService`、150ms 防抖、
     `changedPath` 规则、引用计数、`invalidated`、`disposeAll`）；
   - 接入 `WorkspacePathGuard`，拒绝越界和符号链接目录；
   - 加轻量诊断计数（当前 watcher 数、注册数、丢弃/合并事件数）。
3. Case：
   - 新增 `WorkspaceFileWatchApplicationService`；
   - 校验会话归属、解析 root、注册/释放、按 `viewSessionId` 路由 notice；
   - 监听 `/rows/stream` 最后 sink 关闭事件并清理该会话注册；
   - 增加每会话 watcher 数量上限。
4. Trigger：
   - 新增 `AgentWorkspaceWatchController`：
     `POST /api/agent/workspace/watch`、`DELETE /api/agent/workspace/watch/{watchId}`；
   - 复用现有认证与响应包装。
5. 测试：
   - `LocalFsWorkspaceFileWatcherTest`：创建/修改/删除、150ms 防抖、
     单路径 `changedPath`、多路径省略 `changedPath`、越界拒绝、目录删除清理；
   - `WorkspaceFileWatchApplicationServiceTest`：权限、root 解析、归属校验、
     按观察会话发 notice、清理、上限；
   - `AgentWorkspaceWatchControllerTest`：接口成功/失败/越权。

完成标志：不依赖前端即可通过测试观察到 watcher 事件被正确路由到会话观察流。

### P2：前端文件树 watcher 化（2–3 天）

1. `ui/src/services/agentWorkspace.ts`：
   - 新增 `watchDirectory` / `unwatchDirectory` 类型与请求方法。
2. 新增 `ui/src/components/ActionView/useWorkspaceFileTreeWatchers.ts`：
   - 按 `["", ...expandedPaths]` 动态注册/释放；
   - `enabled` 门控、卸载清理、异步注册 generation 保护；
   - 快照/重连时重新对齐 watcher 注册。
3. 改造 `useWorkspaceDirectoryBrowser.ts`：
   - 提升 `expandedPaths` 状态并暴露受控展开 API；
   - 接入 `useWorkspaceFileTreeWatchers`；
   - 实现 300ms 防抖、并发 2、>50 回退根 + 展开目录；
   - 补 `workspaceGeneration` / `refreshBatchVersion` / 目录级 request token；
   - watcher 刷新失败时裁剪子树并刷父目录；手动刷新失败保留旧树；
   - 删除 `workspace.changed` 订阅和兼容分支，只消费 `workspace.watch`。
4. 改造 `WorkspaceFileTree.tsx`：
   - 支持受控 `expandedPaths`（同时保留无 hook 的本地兜底）；
   - 展开时通知 hook 加载该目录并注册 watcher。
5. 改造 `TaskFileSidebar.tsx` / `WorkspaceHomePanel.tsx`：
   - 传入工作区 `active`/`enabled`，隐藏时释放 watcher；
   - 重新显示时刷新根 + 展开目录。
6. 测试：
   - `useWorkspaceFileTreeWatchers.test.tsx`；
   - `useWorkspaceDirectoryBrowser.test.tsx` 增加 watcher、防抖、并发、批量回退、
     旧响应、目录删除、隐藏/恢复用例，并断言旧 `workspace.changed` 不再触发刷新。

完成标志：文件树完全由 watcher 驱动，后台子 Agent 写文件时无需任何 Agent 事件即可出现。

### P3：会话清单与预览 watcher 化（2–3 天）

1. `useSessionWorkspaceFiles.ts`：
   - 消费 `workspace.watch`：`changedPath` 时 `stat`，否则重读清单；
   - 120ms 防抖、批量上限、失败回退整树；
   - 删除 `workspace.changed` 消费，保留 request version。
2. 新增 `useWorkspaceFilePreviewWatch.ts`：
   - 监听当前文件所在目录；
   - 匹配 `changedPath` / 缺失时保守重载 / `invalidated` 时对账；
   - 120ms 防抖、卸载 unwatch、会话/文件切换 generation 保护。
3. 改造 `ActionView.tsx`：
   - 接入 `useWorkspaceFilePreviewWatch`；
   - `refreshActiveFile` 区分手动刷新和 watcher 刷新；
   - watcher 刷新更新 `fileOverrides` / `openTabs`，并递增 `reloadGeneration`；
   - 预览 URL 支持一次性 `rev` 参数，服务端对 `rev` 请求返回 no-cache；
   - 保持 `workspaceFileKey` / `workspaceTabKey` 稳定，不新增 tab；
   - 文件缺失时标记 missing；
   - 刷新按钮补 `aria-label="刷新"`，检查预览头图标按钮可访问名称；
   - 评估复用滚动恢复，避免刷新后丢失阅读位置。
4. 预览内容服务端适配：
   - `AgentWorkspaceController.content` 识别 `rev` 查询参数：
     带 `rev` 时不返回 `immutable`，返回最新内容；
   - 保持原有 `v` / `ETag` / `If-None-Match` 行为不变。
5. 测试：
   - `useSessionWorkspaceFiles.test.tsx`：watcher 路径 stat、缺路径整树、防抖、失败回退；
   - `useWorkspaceFilePreviewWatch.test.tsx`：匹配/不匹配/无 changedPath/invalidated/卸载；
   - `ActionView` 或 `fileTabFreshness.test.ts`：版本变化、同版本强制刷新、
     tab 身份稳定、missing 态、手动刷新与 watcher 刷新差异；
   - `AgentWorkspaceControllerTest`：`rev` 请求不返回 immutable。

完成标志：主 Agent、子 Agent、外部写入覆写已打开文件时，右侧预览自动更新且不产生重复 tab。

### P4：旧链路删除与真实浏览器 E2E（1–2 天）

1. 按第 3.6 节完成后端和前端旧链路删除：
   - 删除 `WorkspaceFileUiEventPort`、`WorkspaceFileUiEventAdapter`、
     `WorkspaceFileEventPrinter` 的根会话发布职责和装配；
   - 删除 `SessionProjectionService` / `ConversationLiveProjector` /
     `AgentSessionStreamFrame` 中的 `workspace_file` 协议分支；
   - 删除前端 `workspaceFileEvents`、`workspace_file` / `workspace.changed` 解析、
     `onWorkspaceFilesChanged` 回调链、快照伪造 `workspace.changed` 和旧测试夹具；
   - 用全局搜索验收代码中不再残留 `workspace_file` / `workspace.changed` /
     `WorkspaceFileUiEventPort` / `WorkspaceFileUiEventAdapter` /
     `WorkspaceFileEventPrinter` / `readWorkspaceFileEvent`。
2. 确认以下场景均不再依赖旧文件消息：
   - 主 Agent 写/改文件；
   - 前台子 Agent；
   - 后台子 Agent（根 run 已结束）；
   - 两层嵌套子 Agent；
   - 外部编辑器/终端写文件；
   - E2B 镜像同步落盘。
3. 验证多标签页：
   - leader 连接收到 notice，follower 通过 BroadcastChannel 收到；
   - 两个标签页各自展开不同目录时，watcher 注册和释放正确；
   - 关闭一个标签页不影响另一个。
4. 验证资源回收：
   - 关闭工作区/切会话/卸载组件释放 watcher；
   - 最后一个 `/rows/stream` sink 关闭时清理该会话注册；
   - 进程关闭时 `disposeAll()`。
5. 真实浏览器 E2E 按第 8 节执行。

### P5：文档同步与收尾（0.5 天）

1. 按第 10 节更新架构、参考和测试地图文档；
2. 运行文档检查脚本；
3. 在本文补“实施记录”和验证证据，完成后按生命周期归档。

## 7. 关键接口与数据结构草案

### 7.1 后端注册接口

```json
POST /api/agent/workspace/watch
{
  "sessionId": "session-root",
  "path": "reports",
  "recursive": false
}

{
  "watchId": "watch-1720000000-1",
  "rootSessionId": "session-root",
  "dirPath": "reports",
  "recursive": false
}
```

```json
DELETE /api/agent/workspace/watch/watch-1720000000-1
```

### 7.2 `/rows/stream` notice 帧

```json
{
  "frameType": "notice",
  "payload": {
    "kind": "workspace.watch",
    "source": "watcher",
    "rootSessionId": "session-root",
    "sessionId": "session-view",
    "watchId": "watch-1720000000-1",
    "dirPath": "reports",
    "changedPath": "reports/summary.pdf",
    "eventType": "changed"
  }
}
```

字段语义：

| 字段 | 说明 |
|---|---|
| `dirPath` | 被监听的工作区相对目录；`""` 表示根目录 |
| `changedPath` | 可选；仅在防抖窗口内唯一明确变化路径时出现 |
| `eventType` | `changed` 或 `invalidated` |
| `invalidated` | 目录删除、重命名、watcher key 失效或事件溢出；前端应重读/裁剪该目录 |
| `sessionId` | 发起该 watcher 注册的观察会话；根会话和子会话视图分别路由 |

约定：

- watcher 事件不是文件数据，不进入时间线，不写入数据库，不分配 `eventSeq`；
- 不补发断线期间的 watcher 事件；
- 前端在快照/重连时重新注册并刷新根目录 + 展开目录。

### 7.3 前端刷新队列

```text
workspace.watch
  -> 合并到 pendingDirectoryPaths / pendingFilePaths
  -> 300ms 防抖（文件树）
  -> pending 目录数 > 50 ? 刷新根 + 展开目录 : 并发 2 刷新变化目录
  -> 目录级 request token / batch version 校验
  -> 更新 layers / catalog / preview
```

## 8. 验证方式

### 8.1 后端测试

按改动模块定向运行，再扩大到相关模块：

- `LocalFsWorkspaceFileWatcherTest`：目录事件、防抖、`changedPath`、越界、清理；
- `WorkspaceFileWatchApplicationServiceTest`：授权、root 解析、路由、释放、上限；
- `AgentWorkspaceWatchControllerTest`：注册/释放接口；
- `SessionProjectionServiceTest` / `AgentSessionStreamHubTest` / `AgentStreamProjectionCompletionTest`：
  run 终态后 session-scoped 订阅和 direct notice 的存活；
- `AgentWorkspaceControllerTest`：`rev` 请求不返回 immutable，原有 `v`/ETag 行为不变。

命令以 `CLAUDE.md` 为准，优先单类测试，再跑相关模块测试；不把此前已经存在的
全量测试失败混入本次改动结论，若全量仍有既有失败，单独列出基线。

### 8.2 前端测试

- `npx tsc -b`；
- 定向 `vitest`：
  - `useWorkspaceFileTreeWatchers.test.tsx`
  - `useWorkspaceDirectoryBrowser.test.tsx`
  - `useSessionWorkspaceFiles.test.tsx`
  - `useWorkspaceFilePreviewWatch.test.tsx`
  - `fileTabFreshness.test.ts`
  - `ActionView` / `FileList` / `WorkspaceFileTree` 相关测试
- 运行 `pnpm lint`（或项目当前 lint 命令），只处理本次改动引入的问题。

### 8.3 真实浏览器 E2E

按用户要求使用 **Orca 一键启动脚本 + EGO/ego-browser** 操作真实浏览器，
不使用 Playwright / bsk / opencli 替代。

测试矩阵：

| 编号 | 场景 | 期望 |
|---|---|---|
| E2E-1 | 主 Agent 写新文件 | 左侧文件树自动出现；右侧可预览 |
| E2E-2 | 主 Agent 覆写已打开文本/Markdown/HTML | 右侧自动显示新内容，无需手动刷新 |
| E2E-3 | 主 Agent 覆写已打开 PDF/Office/PPTX/图片 | 右侧自动重载到新内容，不显示旧缓存 |
| E2E-4 | 根会话停止后，后台子 Agent 写 `bg-child.txt` | 左侧“全部文件”自动出现，不需要刷新页面 |
| E2E-5 | 前台子 Agent、两层嵌套子 Agent 写文件 | 根会话文件树实时出现，子会话预览正确 |
| E2E-6 | 外部编辑器/终端写同一工作区文件 | 文件树和已打开预览自动更新 |
| E2E-7 | 同大小、极短间隔覆写同一文件 | watcher 刷新仍显示新内容（验证 `rev` 兜底） |
| E2E-8 | 脚本连续创建 60 个文件 | 1–2 秒内收敛，请求不风暴、页面不卡死 |
| E2E-9 | 删除/重命名已展开目录或已打开文件 | 旧子树裁剪/刷新父目录；预览进入缺失态 |
| E2E-10 | 切换会话、收起再展开工作区、刷新页面 | watcher 重新注册，目录与预览状态正确 |
| E2E-11 | 同一会话两个标签页打开 | 两页都更新；关闭一个不影响另一个 |
| E2E-12 | 从子会话工作区视图打开文件，后台写同工作区 | 子会话视图同样收到 watcher 更新 |
| E2E-13 | E2B 沙箱写文件后镜像同步 | 同步落盘后文件树/预览更新 |
| E2E-14 | 右侧预览刷新按钮可访问性 | 按钮有 `aria-label="刷新"`，可被辅助技术定位 |

### 8.4 性能与资源检查

- 监听数 = 可见工作区的根目录 + 展开目录；隐藏/关闭后归零；
- 连续写文件时服务端 watcher 事件经过 150ms 防抖，前端经过 300ms 合并；
- 目录刷新并发不超过 2，超过 50 个目录回退根 + 展开目录；
- 无全仓递归扫描；
- 多标签页不产生 watcher 泄漏；进程关闭后线程和 `WatchKey` 全部释放。

## 9. 风险与回退

| 风险 | 影响 | 缓解 |
|---|---|---|
| Windows/Linux/macOS watcher 事件语义不同 | 重命名、删除、批量写入可能事件缺失或重复 | 服务端 150ms 防抖 + 未知/批量省略 `changedPath` + `invalidated` + 前端重读目录 + 快照/重连刷新 |
| 网络文件系统 / 远程挂载不支持原生 watcher | 变化延迟或漏事件 | 作为已知限制记录；E2B 走本地镜像落盘；纯远端未来提供宿主侧 watcher 实现 |
| watcher 注册泄漏 | 资源占用、事件风暴 | 引用计数、显式 unwatch、sink 关闭清理、每会话上限、`disposeAll`、诊断计数 |
| 旧链路删除不彻底 | 旧消息仍能触发刷新、双发或死代码残留 | 按第 3.6 节逐项删除并跑全局 `rg` 验收；同步删除旧测试和 fixtures |
| 版本碰撞 + immutable 缓存 | 同大小同 mtime 覆写仍显示旧内容 | watcher 刷新递增 `reloadGeneration`，预览 URL 带一次性 `rev`，服务端对 `rev` 返回 no-cache |
| 旧请求晚返回 | 旧目录/旧版本覆盖新结果 | 保留并补齐 generation / batch version / per-directory request token |
| 子会话与根会话 workspace 相同 | notice 路由错误导致子视图不刷新 | 注册记录 `viewSessionId + rootSessionId`，按观察会话路由；根/子各自注册 |
| 预览 remount 丢滚动位置 | 体验退化 | 复用 `workspaceTabScrollRestore`；必要时只在内容变化时重载，保持 tab 不切换 |
| 新链路异常需要快速回退 | 文件树/预览暂时不自动刷新 | 关闭 watcher 消费后回退为手动刷新/重新打开工作区；不恢复旧 `workspace_file` / `workspace.changed` 链路 |

回退原则：

- watcher 只影响文件树/预览的新鲜度，不改变文件内容接口、账本和工具执行；
- 若 watcher 实现异常，前端降级为手动刷新/重新打开工作区；
  不恢复旧 `workspace_file` / `workspace.changed` 文件失效消息；
- 旧链路的端口、适配器、事件解析、回调和测试夹具在本次一并删除，不留兼容窗口；
- 不修改已有用户未提交改动，不回滚其它计划。

## 10. 文档影响

- 新增/更新：
  - `docs/architecture/workspace-and-artifacts.md`：把“文件树/预览以文件系统 watcher 为事实源”写入当前系统怎么做、主调用链、关键不变量；删除旧 `workspace_file` / `workspace.changed` 同步链路的当前行为描述。
  - `docs/reference/frontend-file-preview-contract.md`：增加预览 watcher 刷新、`reloadGeneration`、`rev` 兜底、稳定 tab 身份、缺失态和刷新按钮可访问性约定。
  - `docs/reference/api-catalog.md`：新增 `POST/DELETE /api/agent/workspace/watch` 和内容接口 `rev` 参数说明。
  - `docs/reference/event-catalog.md`：新增 `workspace.watch` notice 契约，说明其不进入时间线、不落库、不补发；删除 `workspace_file` / `workspace.changed` 的当前契约说明，并在历史变更说明中标注已移除。
  - `docs/architecture/runtime/sse-stream.md` 或 `docs/architecture/frontend-architecture.md`：说明 watcher notice 复用 `/rows/stream`，不新增 SSE。
  - `docs/reference/test-suite-map.md`：登记新增后端/前端测试。
  - `docs/architecture/known-drift.md`：登记并修正旧文档中仍把 `workspace_file` / `workspace.changed` 写成当前文件树/预览失效源的描述。
  - `docs/plans/active/2026-11-30-workspace-file-realtime-tree-sync-plan.md` 与
    `docs/plans/active/2026-12-13-workspace-preview-freshness-and-cache-plan.md`：
    标注其中“根会话文件事件总线”部分已被本计划取代并移除，不删除历史计划。
- 是否需要更新能力地图：否；用户可见能力不变，只是文件树/预览实时性和一致性修复。
- 是否需要更新架构文档：是。
- 是否需要更新参考文档：是。
- 是否需要写决策记录：建议实现完成后补一条“工作区文件新鲜度以文件系统 watcher 为事实源”的轻量决策记录。
- 是否需要更新 known-drift：是，若现有文档仍把 Agent 文件事件描述成唯一失效源。
- 是否需要重跑 zread：否。
- 验证人 / 日期：wwz / 2026-12-16

## 11. 结论与遗留项

### 11.1 结论

本次不是继续给 `workspace_file` 增加发送点，而是按 ZCode 的设计模型换掉事实源：

- 文件树监听工作区根和展开目录，只刷新变化目录；
- 预览在文件变化后重新 `stat` 并读取真实内容；
- watcher 独立于 Agent run 生命周期，后台子 Agent 和外部写入都能触发；
- watcher 事件复用现有 `/rows/stream`，不增加 SSE 连接预算；
- 旧 `workspace_file` / `workspace.changed` 文件失效消息链路彻底删除，不保留兼容；
  普通单会话时间线 `file` 事件和工具卡不受影响。

### 11.2 遗留项

- 纯远端、没有本地镜像落盘的 `WorkspaceStore` 的 watcher 实现，留待引入该存储形态时补。
- 大仓库下 watcher 数量与平台句柄上限的长期监控和自动降级策略。
- 预览刷新后的滚动位置恢复，优先复用现有恢复机制，必要时按渲染器补。
- 旧 `workspace_file` / `workspace.changed` 代码删除后，需要在收尾时用全局搜索确认零残留。
- 既有全量测试中的历史失败不作为本次验收阻断项，但实现后需要记录本次相关测试结果和既有失败基线。

## 12. 实施记录

### 12.1 实施完成（2026-12-16）

- P0 根因收口：`AgentSessionEventBus.subscribePersistent` + `AgentSessionStreamHub`
  持久订阅，run 终态不再关闭 session-scoped 观察订阅。
- P1 后端 watcher：新增 `WorkspaceFileWatcher` 端口、
  `LocalFsWorkspaceFileWatcher`、`WorkspaceFileWatchApplicationService`、
  `AgentWorkspaceWatchController`、`SessionProjectionIdleEvent`；
  `WorkspaceService` 公开根会话解析；最后一个观察 sink 关闭时释放 watcher。
- P2 notice 通道：`SessionProjectionService.publishWorkspaceWatchNotice` 直接写 live
  sink，复用 canonical `/rows/stream`，不新增 SSE、不落库、不补发。
- P3 前端文件树：新增 `useWorkspaceFileTreeWatchers`；`useWorkspaceDirectoryBrowser`
  改为受控展开状态 + 动态 watcher + 300ms 防抖 + 并发 2 + 50 目录降级；
  `TaskFileSidebar` / `WorkspaceHomePanel` 接入。
- P4 前端预览与清理：新增 `useWorkspaceFilePreviewWatch`；预览 120ms 防抖、
  `stat` 对账、缺失态、`rev` 一次性刷新参数；刷新按钮补 `aria-label="刷新"`。
- 删除旧链路：`WorkspaceFileUiEventPort`、`WorkspaceFileUiEventAdapter`、
  `WorkspaceFileEventPrinter`、前端 `workspaceFileEvents` 及对应测试全部移除；
  `WorkspaceOnlyPrinter` 只用于子 Agent 回退父流时隔离文件卡。

### 12.2 自动化验证

- `pnpm exec tsc -b`：通过。
- 前端定向测试：10 个测试文件、82 个用例全部通过，覆盖
  `useWorkspaceDirectoryBrowser.test.tsx`、`useWorkspaceFilePreviewWatch.test.tsx`、
  `workspaceFileWatch.test.ts`、`useSessionWorkspaceFiles.test.tsx`、
  `sessionConnection.test.ts` 等。
- `mvn -q -pl Cute-agent-app -am clean test-compile -DskipTests`：通过。
- 后端定向测试：`WorkspaceOnlyPrinterTest`、`LocalFsWorkspaceFileWatcherTest`、
  `WorkspaceFileWatchApplicationServiceTest`、`SessionProjectionServiceTest`、
  `ConversationFrameWireTest`、`ConversationLiveProjectorTest`、
  `AgentWorkspaceControllerTest`、`AgentWorkspaceWatchControllerTest`、
  `AgentSessionStreamHubTest` 全部通过。
- 旧协议全局搜索：代码中 `workspace_file`、`workspace.changed`、
  `WorkspaceFileUiEventPort`、`WorkspaceFileUiEventAdapter`、
  `WorkspaceFileEventPrinter`、`readWorkspaceFileEvent` 零残留。

### 12.3 文档同步

已更新 `workspace-and-artifacts`、`frontend-file-preview-contract`、`api-catalog`、
`event-catalog`、`sse-stream`、`frontend-architecture`、`test-suite-map`、
`known-drift`、`session-preview-contract`、`session-follow-and-live-projection-contract`
与 `timeline-render-contract`；两份旧计划已标注被本计划取代。

### 12.4 真实浏览器 E2E

使用仓库一键启动脚本重启前后端，再用 EGO/ego-browser v2.3.1 操作真实
`http://localhost:3000/`（登录用户 root1）。验证结果：

- 外部终端在会话工作区写入 `e2e-watch-external.txt`：左侧“全部文件”计数从 1
  自动变为 2，未刷新页面。
- 覆写已打开的 `e2e-tool-contract.txt`：右侧预览自动从 `E2E_TOOL_CONTRACT_OK`
  更新为 `PREVIEW_AUTO_RELOAD_OK`，未点击刷新。
- 同大小、20ms 间隔连续覆写：预览最终显示 `SAME_SIZE_WRITE_BBBB`。
- 新增并展开 `watcher-dir`，在展开目录内写 `new-inside.txt`：文件自动出现，
  目录大小同步更新。
- 删除 `watcher-dir`：左侧子树自动裁剪，已打开的 `inner.txt` tab 显示
  “文件不可读取 / 文件不存在”。
- 连续写入 60 个文件：目录列表刷新为 50 条 + “显示更多（剩余 10）”，
  展开后可见 `f60.txt`，页面保持可交互。
- 整页刷新后重新打开文件面板，再写 `post-reload.txt`：文件自动出现，确认
  watcher 重新注册。
- 两个浏览器标签页同时打开同一会话，写 `dual-tab.txt`：两页都自动出现。
- 真实后台子 Agent：主 Agent 返回 `DISPATCHED` 后，子 Agent 写入
  `bg-child.txt`；随后保持左侧列表打开，再次派发后台子 Agent，根 run 返回
  `DISPATCHED_2` 后 `bg-child-2.txt` 实时出现在列表，无需刷新。
- 预览刷新按钮确认为 `aria-label="刷新"`；相邻复制链接/下载按钮也有可访问名称。

截图证据：

- `C:/Users/WWZ/ego/cute-watcher-e2e-20261216/preview-after-overwrite.png`
- `C:/Users/WWZ/ego/cute-watcher-e2e-20261216/preview-same-size.png`
- `C:/Users/WWZ/ego/cute-watcher-e2e-20261216/after-dir-delete-now.png`
