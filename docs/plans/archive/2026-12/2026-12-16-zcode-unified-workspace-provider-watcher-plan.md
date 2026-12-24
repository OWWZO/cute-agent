---
title: 统一 Workspace Provider 与 Watcher 抽象（对齐 ZCode）移植计划
type: plan
status: completed
owner: wwz
created: 2026-12-16
last_reviewed: 2026-12-16
scope: domain + infrastructure + case + trigger + ui + docs
supersedes:
superseded_by:
---

# 统一 Workspace Provider 与 Watcher 抽象（对齐 ZCode）移植计划

> 2026-12-22 计划审计确认已完成，归档。

> 目标：把“文件树 / stat / 内容 / 监听”收敛到一个**按会话寻址的 Workspace Provider** 抽象下，
> 让 `case`、`trigger`、前端协议、事件总线都不再感知文件到底在本地磁盘、远端沙箱还是对象存储。
> 云迁移时只新增一个 Provider 实现，不改 API、不改前端、不改 watcher 生命周期编排。
>
> 本文已于 2026-12-16 实施，落地记录见第 8 节。

## 1. 现在的问题：抽象做到了一半

上一轮已经把“文件树和预览刷新”从 Agent 事件改成文件系统 watcher 驱动，方向是对的。
但当前接口仍是三块拼起来的：

| 关注点 | 当前类型 | 泄漏点 |
| --- | --- | --- |
| 列表 / stat / 读内容 | `WorkspaceStore` | 上层 `WorkspaceFileApplicationService` 依赖具体存储；内容固定返回 Spring `Resource` |
| 监听 | `WorkspaceFileWatcher` | 入参是 `Path workspaceRoot` + 相对目录，强绑定本地文件系统 |
| 根目录解析 | `WorkspaceService` | `resolveSessionWorkspaceRoot*()` 直接返回 `Path`，被 `case` 层 watcher 编排调用 |

具体调用链：

```text
AgentWorkspaceWatchController
  -> WorkspaceFileWatchApplicationService
       -> WorkspaceService.resolveSessionWorkspaceRootReadOnly(sessionId)   // 返回 Path
       -> WorkspaceFileWatcher.watch(Path, relativeDir, recursive)          // Path 入参
  -> watchId 回传前端
  -> 事件 -> SessionProjectionService.publishWorkspaceWatchNotice
```

问题不在“有没有接口”，而在于**接口的寻址方式仍是宿主机路径**：

1. 云端工作区没有“本地 `Path`”，`WorkspaceFileWatcher.watch(Path, ...)` 无法实现。
2. `WorkspaceStore.open()` 固定返回 `Resource`，对象存储更适合返回签名 URL 或重定向。
3. 一个前端目录 = 一个后端 watch 注册，没有“逻辑订阅 / 物理监听”分层；云端按次计费或
   只能轮询时，重复注册会放大成本。
4. 事件只有 `changedPath + invalidated`，没有 `provider / kind / seq / revision`，
   云端“目录级失效、批量变更、断线重同步”表达不完整。
5. `WorkspaceService` 同时承担“根目录解析”和“Path 级读写授权”，本地存储实现反向依赖它，
   换成远端后这层依赖会整体失效。

结论：**要做的是把寻址单位从 `Path` 改成 `WorkspaceRef`，把能力从三个端口合成一个 Provider，
并在应用层增加逻辑订阅注册表。**

## 2. 目标模型

### 2.1 四个核心概念

```text
WorkspaceRef        会话工作区的稳定身份（sessionId + rootSessionId + providerId）
WorkspaceProvider   某个存储后端的能力集合：list / stat / open / watch
WorkspaceWatchRegistry  应用层逻辑订阅注册表：去重、引用计数、会话生命周期释放
WorkspaceChangeEvent    统一变更事实：目录失效、文件变更、重同步
```

前端、HTTP API、`/rows/stream` 的 notice 形状保持不变；变化只发生在 Java 侧实现内部。

### 2.2 领域接口草案

`Cute-agent-domain/.../workspace/` 新增（示意签名，实施时按项目风格收敛）：

```java
public record WorkspaceRef(
        String providerId,
        String sessionId,
        String rootSessionId
) {}

public interface WorkspaceProvider {

    WorkspaceCapabilities capabilities();

    WorkspaceTree list(WorkspaceRef ref, String path, Integer limit,
                       Integer maxDepth, boolean includeDirectories);

    WorkspaceEntry stat(WorkspaceRef ref, String path);

    WorkspaceContent open(WorkspaceRef ref, String path);

    WorkspaceWatch watch(WorkspaceRef ref, String relativeDir, boolean recursive);

    void unwatch(WorkspaceRef ref, String physicalWatchId);

    AutoCloseable subscribe(WorkspaceRef ref, String physicalWatchId,
                            Consumer<WorkspaceChangeEvent> listener);
}

public record WorkspaceCapabilities(
        boolean recursiveWatch,
        boolean preciseFileEvents,
        boolean needsPolling,
        boolean supportsSignedUrl
) {}
```

统一事件：

```java
public record WorkspaceChangeEvent(
        String providerId,
        String watchId,
        String rootSessionId,
        String sessionId,
        String dirPath,
        String changedPath,      // 目录级失效时为 null
        WorkspaceChangeKind kind,
        long sequence,           // provider 内单调递增，断线/乱序判断用
        long occurredAt,
        boolean invalidated
) {}

public enum WorkspaceChangeKind {
    CREATED, MODIFIED, DELETED, RENAMED, INVALIDATED, RESYNC
}
```

内容下发改为“本地流 / 重定向 / 签名 URL”三态：

```java
public sealed interface WorkspaceContent
        permits StreamContent, RedirectContent, SignedUrlContent {

    String fileName();
    long size();
    String contentType();
    String version();
}
```

`AgentWorkspaceController` 对三态分别处理：

- `StreamContent`：现有行为，`ResponseEntity<Resource>` + `ETag` + `no-cache`。
- `RedirectContent`：`302` 到预签名地址，缓存头交给目标存储。
- `SignedUrlContent`：直接写 `Location` 并对客户端声明不缓存。

这样前端拿到的 `previewUrl` / `downloadUrl` 形状不变，只是后端可能返回重定向。

### 2.3 逻辑订阅与物理监听分离

当前：每个前端目录注册 = 一个 `watchId` = 一份底层监听。

目标：

```text
前端 watch(sessionId, dir, recursive)
  -> WorkspaceWatchRegistry 生成 logicalWatchId
  -> 物理 key = (providerId, rootSessionId, dir, recursive)
  -> 已有物理 watch 则引用计数 +1，复用 watchId
  -> 最后一个逻辑订阅释放时才 unwatch 物理监听
```

同时保留每会话上限、用户归属校验、`SessionProjectionIdleEvent` 释放，行为与现在一致。

收益：

- 同一个根会话开多个标签页、多个子会话查看同一目录，只占一份物理监听。
- 云端按“订阅数”计费或轮询时，成本可控。
- Provider 可以按物理 key 做批量轮询、共享快照、合并事件。

### 2.4 事件语义

所有 Provider 必须遵守同一条规则：**事件只是失效信号，客户端收到后重新 list / stat，不把事件当数据。**

- 本地实现：能给出精确 `changedPath` 就给，`OVERFLOW` / 目录删除给 `INVALIDATED`。
- 轮询实现：只保证目录级 `INVALIDATED`，可以不带 `changedPath`。
- 远端推送实现：可给精确路径，但依然要求客户端重读。
- `sequence` 回退或断档时，Provider 发 `RESYNC`，前端整目录重拉。

## 3. 改造清单

### P1 领域契约（domain）

- 新增 `WorkspaceRef`、`WorkspaceProvider`、`WorkspaceCapabilities`、
  `WorkspaceChangeEvent`、`WorkspaceChangeKind`、`WorkspaceContent`。
- 把 `WorkspaceStore` 的 `list / stat / open` 与 `WorkspaceFileWatcher` 的
  `watch / unwatch / subscribe` 合并进 `WorkspaceProvider`。
- `WorkspaceEntry`、`WorkspaceTree` 从 `WorkspaceStore` 内嵌 record 提升为独立类型，
  避免 Provider 实现反向依赖旧端口。
- 删除旧端口（不做兼容层，仓库内没有外部消费者）。

验证：`domain` 模块 `mvn -pl Cute-agent-domain test` 通过；新增契约测试覆盖事件枚举与内容三态。

### P2 本地 Provider（infrastructure）

- 新增 `LocalFsWorkspaceProvider`，内部组合现有 `LocalFsWorkspaceStore` 的遍历逻辑与
  `LocalFsWorkspaceFileWatcher` 的 `WatchService` 逻辑。
- `WorkspaceService` 的 `Path` 解析保留在 `infrastructure` 内部，作为
  `LocalFsWorkspaceProvider.resolveRoot(WorkspaceRef)` 的私有实现细节。
- `WorkspaceService` 缩回“Agent 工具路径解析与授权”，不再被文件 API / watcher 编排直接调用。
- 本地 Provider 的 `capabilities()` 返回
  `recursiveWatch=true, preciseFileEvents=true, needsPolling=false, supportsSignedUrl=false`。
- 内容返回 `StreamContent`，`Resource` 只在 `infrastructure` 内出现。

验证：`LocalFsWorkspaceProviderTest` 覆盖 list / stat / open / watch / unwatch / 递归 / 忽略目录 / 符号链接拒绝；
现有 `LocalFsWorkspaceFileWatcherTest`、`LocalFsWorkspaceStoreTest` 迁移或删除。

### P3 应用层注册表（case）

- 新增 `WorkspaceWatchRegistry`：逻辑 watchId、物理 key 去重、引用计数、上限、归属校验。
- `WorkspaceFileWatchApplicationService` 改为：
  - 用 `WorkspaceRefFactory` 解析 `(providerId, sessionId, rootSessionId)`；
  - 只调用 `WorkspaceProvider.watch / subscribe / unwatch`；
  - 事件翻译成现有 `workspace.watch` payload，并补充 `provider`、`kind`、`sequence`。
- `WorkspaceFileApplicationService` 改为依赖 `WorkspaceProvider` + `WorkspaceRefFactory`，
  不再依赖 `WorkspaceStore`。
- 保持 `SessionProjectionIdleEvent` 释放语义；新增“同一物理 watch 最后一个逻辑订阅释放才真正 unwatch”的测试。

验证：`WorkspaceFileWatchApplicationServiceTest`、`SessionProjectionServiceTest`、
`ConversationFrameWireTest` 通过；新增多标签页复用物理监听的用例。

### P4 内容下发（trigger）

- `AgentWorkspaceController.content()` 支持 `WorkspaceContent` 三态。
- `rev` 语义保持不变：带 `rev` 时强制 `private, no-cache` 且不返回 304。
- `RedirectContent` / `SignedUrlContent` 不参与 `ETag` 304 判断。
- `AuthenticationFilter` 的免登录路径规则保持不变。

验证：`AgentWorkspaceWatchControllerTest`、内容接口测试；
新增“重定向内容不带本地 ETag”的用例。

### P5 前端协议（ui）

- `workspaceFileWatch.ts` 增加可选字段 `provider`、`kind`、`sequence`；
  `kind === "resync"` 时触发整目录重拉。
- `useWorkspaceFileTreeWatchers` / `useWorkspaceFilePreviewWatch` 的注册/释放逻辑不变，
  只增加对 `RESYNC` 与 `RENAMED` 的容错。
- 不新增轮询，不改变 300ms / 120ms 防抖与并发上限。

验证：`workspaceFileWatch.test.ts`、`useWorkspaceDirectoryBrowser.test.tsx`、
`useWorkspaceFilePreviewWatch.test.tsx` 通过。

### P6 云端预演（不接真实云）

- 新增测试专用 `InMemoryRemoteWorkspaceProvider`，模拟：
  - 只有目录级失效；
  - `sequence` 断档触发 `RESYNC`；
  - `open()` 返回 `SignedUrlContent`。
- 用同一组契约测试跑 `LocalFsWorkspaceProvider` 与 `InMemoryRemoteWorkspaceProvider`，
  证明 `case` / `trigger` / 前端协议没有本地假设。
- 未来接 S3 / OSS / 远端沙箱时，只需实现 `WorkspaceProvider` 并注册 `providerId`。

验证：参数化契约测试全绿；`rg "java.nio.file.Path" Cute-agent-case Cute-agent-trigger` 对文件 API 零命中。

### P7 文档同步

- 更新 `docs/architecture/workspace-and-artifacts.md`：Provider 能力模型、逻辑/物理 watch。
- 更新 `docs/reference/frontend-file-preview-contract.md`：内容三态与 `RESYNC`。
- 更新 `docs/reference/api-catalog.md`、`docs/reference/event-catalog.md`：
  `workspace.watch` 新字段、watch 注册与释放语义。
- 更新 `docs/architecture/runtime/sse-stream.md`、`docs/architecture/known-drift.md`。

验证：`powershell -File scripts/check-docs.ps1` 零失败。

## 4. 改前改后对比

| 维度 | 改前 | 改后 |
| --- | --- | --- |
| 寻址单位 | `sessionId` + `Path` 混用 | `WorkspaceRef` 统一寻址 |
| 存储能力 | `WorkspaceStore` 三个方法 | `WorkspaceProvider` 能力集合 + 能力声明 |
| 监听入参 | 宿主机 `Path` | `WorkspaceRef` + 相对目录 |
| 监听复用 | 每个前端目录一份物理监听 | 逻辑订阅去重，物理监听引用计数 |
| 事件内容 | `changedPath + invalidated` | 增加 `provider / kind / sequence / RESYNC` |
| 内容下发 | 固定 `Resource` | 本地流 / 重定向 / 签名 URL |
| 云端迁移 | 需要改 case、trigger、frontend | 只新增 Provider 实现 |
| 本地路径泄漏 | `case` 直接调用 `WorkspaceService` 拿 `Path` | 本地路径封在 `infrastructure` |

## 5. 明确不做的事

- 不改前端文件树交互、不改预览 UI、不改防抖与并发策略。
- 不引入消息队列、不引入 Redis、不做分布式 watch 协调。
- 不保留 `WorkspaceStore` / `WorkspaceFileWatcher` 兼容层；仓库内一次替换干净。
- 不把 `workspace.watch` 改成轮询；云端 Provider 内部自己决定轮询还是推送。
- 不新增用户可见的持久产物目录设计。

## 6. 风险与取舍

1. **一次替换两个端口，改动面比补丁大。**  
   但保留双端口会让“Path 泄漏”继续存在，云迁移时仍要二次改；这里选择一次收敛。

2. **`WorkspaceService` 职责收缩可能影响 Agent 工具链。**  
   Agent 工具仍走原有 `WorkspaceService.resolveWritablePath` 等路径；
   只把“文件 API / watcher”从它身上摘下来，工具行为不变。

3. **逻辑/物理 watch 去重增加状态。**  
   用单一 `WorkspaceWatchRegistry` 承载，锁粒度按会话；测试覆盖并发注册/释放与上限。

4. **`RESYNC` 语义需要前端配合。**  
   前端只做“整目录重拉”，不引入新状态机；即使后端暂不发送，也不影响现有行为。

## 7. 验收标准

- `WorkspaceProvider` 是文件列表、stat、内容、监听的唯一入口。
- `case`、`trigger` 的文件相关代码不出现 `java.nio.file.Path`。
- 两个标签页看同一会话同一目录，只产生一份物理监听。
- 本地 Provider 与内存远端 Provider 跑同一组契约测试全绿。
- 后台子 Agent 写文件、覆写已打开文件、删除目录、`RESYNC` 四类场景行为与当前一致或更好。
- `scripts/check-docs.ps1` 零失败。

## 8. 实施记录

### 8.1 落地内容

- 领域层：新增 `WorkspaceRef`、`WorkspaceContext`、`WorkspaceProvider`、
  `WorkspaceCapabilities`、`WorkspaceChangeEvent`、`WorkspaceChangeKind`、
  `WorkspaceEntry`、`WorkspaceTree`、`WorkspaceContent`（三态）；
  删除 `WorkspaceStore`、`WorkspaceFileWatcher`。
- 基础设施层：新增 `LocalFsWorkspaceProvider`（组合包内
  `LocalFsWorkspaceStore` 与 `LocalFsWorkspaceFileWatcher`）和
  `LocalFsWorkspaceContext`；宿主机 `Path` 解析只留在这两个类内部。
  watcher 事件改为 `WorkspaceChangeEvent`，带 `changeKind / sequence / occurredAt`。
- 应用层：新增 `WorkspaceProviderRegistry`（按 `providerId` 选实现）和
  `WorkspaceWatchRegistry`（逻辑订阅去重、物理监听引用计数、会话释放）；
  `WorkspaceFileApplicationService` / `WorkspaceFileWatchApplicationService` /
  `WorkspaceArchiveApplicationService` 不再依赖 `Path`。
- 触发层：`workspace.watch` 响应增加 `providerId`；内容端点支持
  `StreamContent` / `RedirectContent` / `SignedUrlContent`，重定向返回 302 且不带本地 ETag。
- 前端：`workspaceFileWatch` 解析 `provider / changeKind / sequence / occurredAt / resync`；
  目录浏览器收到 `RESYNC` 时走整目录重拉，预览把它当作失效信号。

### 8.2 验证

- `mvn -DskipTests -pl Cute-agent-app -am compile` 通过。
- `mvn -DskipTests -pl Cute-agent-app -am test-compile` 通过。
- `LocalFsWorkspaceProviderWatchTest`：3/3。
- `LocalFsWorkspaceProviderTest`：13/13。
- `WorkspaceProviderContractTest`：4/4（目录级失效、签名 URL、RESYNC）。
- `WorkspaceFileApplicationServiceTest` + `WorkspaceFileWatchApplicationServiceTest`
  + `WorkspaceArchiveApplicationServiceTest`：7/7。
- `AgentWorkspaceControllerTest`：5/5；`AgentWorkspaceWatchControllerTest`：2/2。
- `pnpm exec tsc -b` 通过；前端相关 4 个测试文件 15/15。

### 8.3 已知边界

- 目前只有 `local` Provider；远端实现尚未接入，但契约测试已用内存 Provider 预演。
- 归档下载对远端 Provider 仍是同步流式写 zip；对象存储批量打包需要后续按
  `capabilities()` 决定是否走异步任务。
- 旧的 `workspace_file` / `workspace.changed` 兼容层没有保留，符合本计划约定。
