---
title: Workspace 文件预览新鲜度与高性能缓存计划：版本化 URL + Stat 对账
type: plan
status: active
owner: wwz
created: 2026-12-13
last_reviewed: 2026-12-13
scope: workspace content API、WorkspaceStore、ActionView 文件 tab、useSessionWorkspaceFiles、PDF/PPTX/Office 预览
supersedes:
superseded_by: 2026-12-16-zcode-workspace-file-watcher-architecture-port-plan.md
---

# Workspace 文件预览新鲜度与高性能缓存计划：版本化 URL + Stat 对账

> 2026-12-16 更新：本文中依赖 `workspace_file` / `workspace.changed` 做文件失效广播的部分
> 已被 `2026-12-16-zcode-workspace-file-watcher-architecture-port-plan.md` 取代并删除。
> 版本化 URL、`v` / `ETag` 与 `stat` 对账仍是当前设计；实时失效改由文件系统 watcher
> 通过 `workspace.watch` 驱动，并新增 `rev` 强制刷新。

## 1. 结论

当前文件预览的问题不是“文件读错了”，而是三个事实没有对齐：

1. 内容 URL 是稳定的，但文件内容会变；
2. 后端允许浏览器缓存 60 秒，但 URL 没有版本号；
3. 工具卡和 workspace 文件树使用了两套文件身份，工具卡的旧快照 URL 会覆盖实时 URL。

本计划不引入新表，不改会话行协议，也不要求每次打开都重新下载整份文件。
根治方案是：

> 文件内容 URL 带版本号；版本没变就命中浏览器缓存，版本变了 URL 就变；
> 前端用相对路径作为文件身份，打开/刷新时只做一次轻量 `stat` 对账。

这样同时满足两个目标：

- 文件未变更：URL 不变，内容走浏览器缓存，打开快。
- 文件已变更：`modifiedAt / size / version` 变化，URL 变化，立即读到最新内容。

首版只做 HTTP 层和前端文件身份，不新建 `ai_agent_conversation_row` 之类的投影表，
也不把文件内容复制进数据库。

## 2. 背景与问题

### 2.1 当前现场

用户场景：

1. 右侧已经打开一个 PDF / PPT / Word 文件；
2. Agent 修改了同一个文件；
3. 用户点“刷新”，或从主对话工具卡重新打开；
4. 界面仍可能显示旧内容，或者重新打开后反而回到旧快照。

代码证据：

- 后端内容 URL 没有版本参数：
  `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/file/WorkspaceFileApplicationService.java:77`
- 后端明确允许浏览器缓存 60 秒：
  `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentWorkspaceController.java:120`
- 刷新按钮只是递增 `refreshToken`，让组件重建：
  `ui/src/components/ActionView/ActionView.tsx:1354`
  `ui/src/components/ActionView/ActionView.tsx:1382`
- 文件 tab 合并时明确优先保留 tab 自己的旧 URL：
  `ui/src/components/ActionView/ActionView.tsx:380`
- 工具卡打开文件时，使用工具卡携带的 `previewUrl`：
  `ui/src/components/ActionView/ActionView.tsx:662`
- `workspace.changed` 只触发左侧文件列表重读：
  `ui/src/pages/Home/useSessionWorkspaceFiles.ts:145`

### 2.2 当前实际有几层缓存

| 缓存层 | 是否缓存文件字节 | 刷新按钮是否清掉 | 影响 |
|---|---:|---:|---|
| React / ahooks `useRequest` | 否 | 组件重建后重新请求 | 这层不是主要问题 |
| `workspaceTabStateCache` | 否 | 不清 | 会恢复旧 tab 对象，包括旧 URL |
| `useSessionWorkspaceFiles` 会话文件清单 | 否 | 不清 | 只更新列表，不会自动更新已打开预览 |
| 浏览器 HTTP 缓存 | 是 | 不清 | 同一 URL + `max-age=60`，60 秒内可能返回旧内容 |
| `fileUrl` memo | 否 | 不清 | 只缓存 URL 字符串归一化结果，不缓存内容 |

因此“点刷新会清缓存”只对 React 组件层成立；浏览器 HTTP 缓存、tab 状态缓存和文件清单缓存都没有被真正对账。

### 2.3 为什么工具卡重新打开更危险

当前文件有两个身份体系：

- workspace 文件：`resourceKey = relativePath`，URL 是
  `/api/agent/workspace/{sessionId}/content?path=...`
- 工具卡产物：`resourceKey` 可能来自 `ossUrl / downloadUrl`，URL 可能是
  `/tool/v1/file_tool/preview/{requestId}/{file}`

相关代码：

- workspace 文件身份：
  `ui/src/services/agentWorkspace.ts:52`
- 工具卡文件归一化：
  `ui/src/utils/taskArtifacts.ts:227`
- `ActionView` 合并时 `tab.url` 优先：
  `ui/src/components/ActionView/ActionView.tsx:380`
- `openFileInTab` 使用传入文件自己的 `previewUrl`：
  `ui/src/components/ActionView/ActionView.tsx:662`

所以从工具卡重新打开，可能把已经指向实时 workspace 的 tab 重新覆盖成旧快照。

## 3. 目标与非目标

### 3.1 目标

1. Agent 修改当前打开的文件后，前端在一次文件事件 + 一次轻量 `stat` 内看到新内容。
2. 文件未变更时，内容请求走浏览器缓存，不重新下载 PDF / PPT / 图片。
3. 同一个相对路径只对应一个文件 tab；工具卡和左侧文件树收敛到同一份事实。
4. 文件事件只对受影响文件做 `stat`，不要每次都重读整棵 workspace 树。
5. PDF / PPTX / Word / 图片 / iframe 都使用同一套版本化 URL 语义。
6. 保留现有视觉语言和文件卡片结构，只改数据来源和缓存策略。

### 3.2 非目标

- 不新建数据库表。
- 不把文件内容写入 Execution Ledger 或会话投影表。
- 不做 Service Worker / IndexedDB 文件缓存。
- 不在每次打开时对大 PDF / PPT 做全文件哈希。
- 不实现远端沙箱的文件监听；`WorkspaceStore` 远端实现仍按同一 URL 契约接入。
- 不改变会话时间线的 `ConversationRow` 协议。
- 不自动处理文件重命名；重命名按“旧路径不存在 + 新路径出现”处理。

## 4. 设计

### 4.1 版本号定义

首版版本号由文件元数据生成，不读文件内容：

```text
version = modifiedAt + "-" + size
```

说明：

- `modifiedAt` 使用毫秒或更高精度的时间戳；
- `size` 使用字节数；
- 版本号只作为 URL 和 ETag 的不透明标识，前端不解析。

强一致增强（P2）：

- `WorkspaceStore` 能提供 `fileKey` / inode / 远端 etag 时，把 `fileKey` 一起纳入版本；
- 或者 Agent 写入路径递增一个 per-file revision；
- 不在列表阶段对每个文件做内容哈希。

### 4.2 内容 URL

后端生成：

```text
/api/agent/workspace/{sessionId}/content?path={relativePath}&v={version}
/api/agent/workspace/{sessionId}/content?path={relativePath}&v={version}&download=1
```

约定：

- `previewUrl` 和 `downloadUrl` 都必须带同一个 `v`。
- 前端不要自己拼接 URL；以后端返回为准。
- 旧工具卡里的无版本 URL 或旧版本 URL 不能被视为最新事实，只能作为兜底。

### 4.3 缓存头

`GET /api/agent/workspace/{sessionId}/content` 按请求中的 `v` 分三种情况：

1. `v` 存在且等于当前版本：

```http
Cache-Control: private, max-age=31536000, immutable
ETag: "<version>"
```

2. `v` 缺失，或 `v` 与当前版本不一致：

```http
Cache-Control: private, no-cache
ETag: "<version>"
X-Workspace-Version: <version>
```

并返回当前最新内容。旧 URL 不会被长期缓存，下一次打开会重新对账。

3. 请求带 `If-None-Match` 且与当前 ETag 一致：

```http
304 Not Modified
```

这样可以做到：

- 版本正确：零内容下载，直接命中浏览器缓存；
- 版本错误：返回最新内容，并告诉前端当前版本；
- 版本未知：每次都重新校验，不会出现 60 秒陈旧窗口。

> 不使用 `immutable` 缓存“无版本 URL”。只有 `v` 与当前版本一致时才允许 immutable。

### 4.4 文件身份

文件身份从“URL 优先”改成“相对路径优先”：

```text
workspaceFileKey(file) =
  normalizeRelativePath(file.relativePath)
  || file.resourceKey
  || file.url
  || file.downloadUrl
  || file.name
```

原因：

- 相对路径是 workspace 的稳定身份；
- artifact URL 是某一次上传/预览的快照，不是文件身份；
- 工具卡和 workspace 文件树只有共用路径身份，才能真正合并成一个 tab。

同时把 `getTaskFiles` 的去重键改成 `relativePath` 优先：

```text
relativePath || resourceKey || downloadUrl || url || name
```

### 4.5 Tab 的数据所有权

文件 tab 不再长期保存“唯一正确的 URL”，只保存：

- `relativePath`；
- `name` / `type` / `size` 等轻量元数据；
- `fallbackUrl`（仅当 workspace catalog 里没有这个文件时使用）。

渲染时从最新 workspace catalog 解析：

1. 命中 catalog：使用 catalog 的 `previewUrl / downloadUrl / version`；
2. 未命中 catalog：使用 tab 的 `fallbackUrl`；
3. 两者都没有：显示缺失态，不渲染可点击死卡。

`ActionView` 合并 `openTabs` 与 `catalog` 时，文件 tab 改成 catalog 优先：

```text
url / previewUrl / downloadUrl / version / size
  = catalogHit.* || tab.*
```

这与当前 `tab.url || catalogHit.url` 相反。当前顺序是旧 URL 复活的直接入口。

### 4.6 打开与刷新

打开文件：

1. 先按 `relativePath` 在 workspace catalog 查找；
2. 命中则直接使用 catalog 的最新 URL；
3. 未命中再查一次 workspace 树；
4. 仍未命中才退回工具卡/artifact URL。

刷新按钮：

1. 如果当前文件有 `relativePath`，调用
   `agentWorkspaceApi.statFile(sessionId, relativePath)`；
2. 版本未变：保留当前 URL，内容走缓存，提示“文件未变化”；
3. 版本变化：更新 tab/catalog 的 URL 和版本，组件自然重载；
4. 文件不存在：标记 missing，显示缺失态。

这样“刷新”语义从“盲目 remount”变成“对账后再决定是否重载”。

### 4.7 文件事件驱动

当前 `workspace_file` 事件已经携带 `files`：

- `ui/src/utils/chat/workspaceFileEvents.ts:57`
- `ui/src/components/ChatView/useConversationStream.ts:392`
- `ui/src/components/ChatView/useConversationStream.ts:481`

`onWorkspaceFilesChanged(sessionId, files)` 已经能把文件列表传给 `Home`。本计划把
`applyLiveWorkspaceFiles(sessionId, files)` 改成：

1. 从 `files` 提取 `relativePath`；
2. 对每个路径做一次 `statFile`；
3. 用 `stat` 结果更新会话文件缓存；
4. 如果事件没有路径、路径过多或 `stat` 失败，回退到整棵树重读；
5. 对同一路径 120ms 防抖，避免 Agent 连续写入时重复请求。

重连/快照场景仍然重读整棵树，作为漏帧补偿；这是低频路径，不需要优化。

### 4.8 打开中的预览如何自动更新

事件到达后：

```text
workspace_file 事件
  -> useSessionWorkspaceFiles 更新文件的 version/URL
  -> Home 的 sessionWorkspaceFiles 变化
  -> ChatView 重新生成 sessionFileTasks / manifest
  -> ActionView catalog 得到新 version/URL
  -> tab 合并时 catalog 优先，替换旧 URL
  -> FileList / FilePreviewSwitch 收到新 URL
  -> PDF/PPTX/Word/Image/iframe 重载新版本
```

不需要让 `ActionView` 再监听一条独立事件，也不需要前端自己解析事件载荷里的文件 URL。

## 5. 后端改动

### 5.1 `WorkspaceStore` 契约

`WorkspaceEntry` 和 `WorkspaceContent` 增加 `version` 字段：

```java
record WorkspaceEntry(
    String relativePath,
    String name,
    boolean directory,
    long size,
    long modifiedAt,
    String version,
    String contentType
) {}

record WorkspaceContent(
    String fileName,
    long size,
    String contentType,
    String version,
    Resource resource
) {}
```

本地实现 `LocalFsWorkspaceStore`：

- `list` 的 `visitFile` 已经拿到 `BasicFileAttributes`，复用它计算版本，避免额外 `stat`；
- `stat` 读一次 `BasicFileAttributes`；
- `open` 读一次 `BasicFileAttributes`；
- `versionOf(attrs)` 统一生成 `mtime-size[-fileKey]`；
- `version` 必须是 URL 安全字符。

远端实现只需提供远端版本（etag / mtime / revision），上层 URL 形状不变。

### 5.2 `WorkspaceFileApplicationService`

- `toEntry` 输出 `version`；
- `buildContentUrl` 增加 `v`；
- `openContent` 返回版本；
- `WorkspaceFileEntry` 增加 `version`；
- `WorkspaceFileContent` 增加 `version`。

### 5.3 `AgentWorkspaceController`

- `WorkspaceFileRespVO` 增加 `version`；
- `content` 方法接收 `v` 和 `If-None-Match`；
- 按 4.3 的三分支设置缓存头和 304；
- 返回 `X-Workspace-Version`，方便前端在版本不匹配时更新；
- 保留旧无 `v` 请求的兼容，但不再返回 60 秒 max-age。

### 5.4 可选：事件携带路径

如果前端做路径级 `stat` 时发现事件载荷不够稳定，可在
`SessionProjectionService.noticePayload()` 的 `workspace_file` 分支增加：

```json
{
  "kind": "workspace.changed",
  "rootSessionId": "...",
  "sessionId": "...",
  "paths": ["report.pdf", "assets/chart.png"]
}
```

路径从 `eventData.fileInfo[].relativePath` 或 `artifactRefs[].relativePath` 提取。
这是增量字段，不改变现有通知语义；首版前端已经有 `workspaceEvent.files`，可以先用
`files` 里的路径，不强制依赖这个字段。

## 6. 前端改动

### 6.1 类型

- `ui/src/types/chat.ts` 的 `CHAT.TFile` 增加：

```ts
version?: string;
modifiedAt?: number;
```

- `ui/src/services/agentWorkspace.ts` 的 `WorkspaceFileEntry` 增加 `version`；
- `toChatWorkspaceFile` 映射 `version` 和 `modifiedAt`。

### 6.2 文件身份

- `ui/src/components/ActionView/workspaceFiles.ts`
  - `workspaceFileKey` 改为 `relativePath` 优先；
  - 保留 `resourceKey` / URL / name 作为兜底；
  - 更新注释，说明 path 是 workspace 身份，URL 只是预览快照。
- `ui/src/utils/taskArtifacts.ts`
  - `getTaskFiles` 的去重键改为 `relativePath` 优先；
  - 避免同一文件同时以“路径 key”和“artifact URL key”存在。

### 6.3 `ActionView`

- `openFileInTab`：
  - 先按 path 查 `catalogMap`；
  - catalog 命中时使用 catalog 的 URL/version；
  - 工具卡 URL 只做 fallback。
- `files` 合并：
  - 文件 tab 改成 catalog 优先；
  - 只有 catalog 没有该文件时才保留 tab 的 fallback URL。
- 刷新按钮：
  - 新增 `refreshActiveFile()`；
  - `statFile` 后更新当前 tab/catalog；
  - 版本没变不重载内容，版本变化才更新 URL。
- 预览 key：
  - 建议从 `workspaceFileKey + refreshToken + viewMode`
    扩展为 `workspaceFileKey + version + refreshToken + viewMode`；
  - 即使 renderer 的 `refreshDeps` 已经能感知 URL，key 里带版本可以覆盖 iframe/img 这类
    不经过 `useRequest` 的组件。

### 6.4 `useSessionWorkspaceFiles`

- `applyLiveWorkspaceFiles(sessionId, files)`：
  - 有 `relativePath` 时逐文件 `statFile`；
  - 用一个短防抖合并连续事件；
  - `stat` 结果按路径写回缓存；
  - 文件不存在时从缓存删除；
  - 没有路径或超过阈值时回退 `loadSessionWorkspaceFiles(sessionId, true)`。
- `loadCachedSessionFiles` 保持现有“force 重新请求”的语义；
- 增加一个 `applyFileStat(sessionId, entry)` 小方法，避免 ActionView 和事件层各写一套合并逻辑。

### 6.5 渲染器

- `FileRenderer`、`PptxRenderer`、`WordRenderer`、`PdfRenderer`、图片/iframe 都只消费 URL；
  URL 带版本后，不需要每个渲染器自己加 cache-busting。
- 确认 `PdfRenderer` 的 `Document` / `PdfViewer` 在 URL 变化时会重新加载；
- 确认 PPTX / Word 的 `useRequest refreshDeps` 已经包含 URL（当前已包含，
  见 `ui/src/components/ActionPanel/PptxRenderer.tsx:776`、
  `ui/src/components/ActionPanel/WordRenderer.tsx:359`）。

## 7. P0 / P1 / P2 实施顺序

### P0：让“未变命中缓存、变了立即最新”成立

1. 后端 `WorkspaceStore` / `WorkspaceFileApplicationService` / Controller 增加 `version` 和 `v`。
2. 内容接口按版本设置 `immutable` / `no-cache` / `304`。
3. 前端 `TFile` 增加 `version`，`toChatWorkspaceFile` 映射。
4. `workspaceFileKey` 改为路径优先；`getTaskFiles` 去重键同步。
5. `ActionView` catalog 优先，刷新按钮改为 `stat` 对账。
6. 补单元测试和一条真实浏览器验收。

完成 P0 后，从左侧文件树打开/刷新已经不会出现 60 秒陈旧窗口；工具卡旧 URL 也不会
再覆盖新 URL。

### P1：让打开中的预览自动更新

1. `applyLiveWorkspaceFiles` 使用事件里的 `relativePath` 做逐文件 `stat`。
2. `stat` 结果更新 `sessionWorkspaceFiles`，catalog 版本变化驱动 tab URL 更新。
3. 对连续写入做 120ms 防抖；路径过多/缺失时回退整树重读。
4. 处理文件删除、缺失态和 `stat` 404。
5. 补 E2E：打开 PDF → Agent 修改 → 不手动刷新也能看到新版本。

### P2：强一致与体验增强

1. 版本号纳入 `fileKey` / 远端 etag / revision，降低 `mtime+size` 碰撞概率。
2. 事件通知增加 `paths`，路径级 `stat` 不再依赖 `files` 载荷是否完整。
3. 外部编辑器写入：窗口聚焦、tab 激活时补一次 `stat`；可选文件监听。
4. PDF/PPTX 自动换版本时保留页码/滚动位置。
5. 增加观测：`preview_version_hit`、`preview_version_miss`、`preview_stat_ms`、
   `preview_content_bytes_saved`。

## 8. 验证方式

### 8.1 后端测试

- `WorkspaceFileApplicationServiceTest`
  - `version` 随 `size / modifiedAt / fileKey` 变化；
  - `previewUrl` / `downloadUrl` 带 `v`；
  - `stat` 与 `tree` 返回同一版本的 URL。
- `AgentWorkspaceController` 测试或 `WorkspaceFileApplicationServiceTest`
  - `v` 匹配时返回 `immutable` 和 ETag；
  - `v` 缺失/不匹配时返回 `no-cache` 和最新内容；
  - `If-None-Match` 命中返回 304。
- `SessionProjectionServiceTest`（如果做 5.4）
  - `workspace_file` 通知包含 `paths`。

### 8.2 前端测试

- `ui/src/utils/taskArtifacts` / `workspaceFiles` 测试：
  - 同路径 artifact 与 workspace 文件合并成一个 key；
  - 版本变化时 URL 变化。
- `ActionView` 文件 tab 测试：
  - catalog 新版本覆盖 tab 旧 URL；
  - 工具卡旧 URL 不覆盖 catalog；
  - 刷新调用 `statFile`，版本不变不换 URL，版本变化换 URL。
- `useSessionWorkspaceFiles` 测试：
  - 事件带路径时只 `stat` 这些路径；
  - 事件无路径时回退整树重读；
  - `stat` 404 时移除/标记文件。
- 渲染器测试：
  - URL 变化触发重新加载；
  - URL 不变不重复请求。

### 8.3 真实浏览器验收

用 Orca 一键启动，Ego 操作真实浏览器：

1. 打开含 PDF / PPTX 的会话，右侧预览打开文件。
2. 让 Agent 修改该文件，观察预览是否在一次事件内更新。
3. 文件未修改时点刷新，确认没有重新下载整份文件（Network 里只有 `stat`，内容请求命中缓存或 304）。
4. 从左侧文件树打开同一文件，确认只有一份 tab。
5. 从主对话工具卡重新打开同一文件，确认仍指向最新 workspace URL。
6. 关闭工作区再打开，确认 tab 恢复后仍是最新版本。
7. 网络面板确认旧工具卡快照 URL 不会长期缓存；版本不匹配时返回最新内容。

### 8.4 性能验收

- 未修改文件：内容请求 0 字节或 304；不重新下载 PDF/PPTX。
- 修改文件：一次 `stat` + 一次内容请求。
- 1000 文件 workspace：一次文件事件只对受影响路径 `stat`，不遍历整棵树。
- 500 行会话首屏指标不退化（沿用现有长会话基准）。

### 8.5 命令

```powershell
cd ui
npx vitest run
npx tsc -b

cd ..
mvn -pl Cute-agent-case "-Dtest=WorkspaceFileApplicationServiceTest" "-Dskip.tests=false" "-Dsurefire.failIfNoSpecifiedTests=false" test
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

## 9. 风险与回退

### 9.1 风险

- **版本碰撞**：`mtime+size` 在极小概率下相同。P2 用 `fileKey` / revision 增强。
- **immutable 误用**：只有 `v` 与当前版本一致才允许 immutable；不匹配必须 `no-cache`。
- **旧工具卡 URL**：旧版本 URL 会触发一次最新内容请求并返回 `no-cache`，不会被长期缓存。
- **事件风暴**：逐路径 `stat` 必须防抖并设置上限，超过上限回退整树重读。
- **PDF 滚动位置**：自动换版本可能重置阅读位置，P2 再做位置保持。

### 9.2 回退

- 后端可临时关闭 `v` 生成，恢复无版本 URL；
- 无版本 URL 已改为 `no-cache`，不会回到“60 秒陈旧”；
- 前端 `version` 是可选字段，旧数据没有版本时走现有 fallback；
- 没有数据库迁移，回退不需要改表。

## 10. ZCode 对照

ZCode 的 `PreviewPane` 不依赖稳定的 HTTP 文件 URL，而是按路径直接调用文件服务：

- `D:\zcode\zcode\ZCode-main\packages\ui\src\PreviewPane.tsx:898`
  `readTextFile`
- `D:\zcode\zcode\ZCode-main\packages\ui\src\PreviewPane.tsx:1186`
  PDF 前先 `fileService.stat`
- `D:\zcode\zcode\ZCode-main\packages\ui\src\PreviewPane.tsx:1257`
  Office `readBinaryPreview`
- `D:\zcode\zcode\ZCode-main\packages\ui\src\PreviewPane.tsx:1348`
  PPTX 前先 `fileService.stat`

ZCode 的做法本质是“路径身份 + 文件服务实时读取”，没有浏览器 HTTP 缓存层。
本计划保留 Cute-agent 现有的 HTTP 内容接口，但用“版本化 URL + 条件校验”达到同样的
新鲜度，同时保留未变更文件的缓存性能。

## 11. 文档影响

- 新增/更新：
  - `docs/architecture/workspace-and-artifacts.md`：增加版本化 URL、`stat` 对账、
    文件身份和缓存策略。
  - `docs/reference/frontend-file-preview-contract.md`：增加 `version` 字段、
    catalog 优先、刷新语义和工具卡/文件树收敛规则。
  - `docs/reference/api-catalog.md`：补充 `version`、`v`、ETag、Cache-Control。
  - `docs/reference/event-catalog.md`：如果做 5.4，补充 `workspace.changed.paths`。
  - `docs/reference/test-suite-map.md`：登记新增测试。
  - `docs/architecture/known-drift.md`：如果当前 60 秒缓存与文件身份描述不一致，登记并同步。
- 是否需要更新能力地图：否，用户能力不变。
- 是否需要更新架构文档：是。
- 是否需要更新参考文档：是。
- 是否需要写决策记录：建议在实现后补一条“版本化文件 URL 与缓存策略”决策。
- 是否需要更新 known-drift：是，若现有文档仍写“固定 max-age=60”。
- 是否需要重跑 zread：否。
- 验证人 / 日期：wwz / 2026-12-13

## 12. 结论与遗留项

P0 完成后，文件预览从“刷新只重建组件”变成“先对账版本，再决定是否重载”：

- 未变更：命中缓存，打开快；
- 已变更：URL 变化，立即最新；
- 工具卡与文件树：同一路径同一身份，不再互相覆盖旧 URL；
- 不再需要 60 秒陈旧窗口。

P1 完成后，Agent 写入事件会驱动打开中的预览自动更新，不需要用户手动点刷新。

遗留项：

- 文件重命名不会自动迁移 tab，按旧路径缺失处理；
- 外部编辑器写入依赖 mtime 和聚焦/激活时的 `stat` 兜底；
- 版本碰撞的强一致方案留到 P2；
- 远端 workspace 的版本来源由 `WorkspaceStore` 实现提供，本计划只定义契约。

## 13. 实施记录

### 2026-12-13：P0 + P1 首轮落地

已完成：

- `WorkspaceStore.WorkspaceEntry` / `WorkspaceContent` 增加 `version`；
  `LocalFsWorkspaceStore` 用修改时间、大小和 fileKey 生成版本。
- `WorkspaceFileApplicationService` 的 `previewUrl` / `downloadUrl` 带 `v`，
  并透传 `version`。
- `AgentWorkspaceController` 内容端点接收 `v`：
  - 版本匹配：`immutable` + ETag；
  - 版本缺失/不匹配：`no-cache` + 最新内容 + `X-Workspace-Version`；
  - `If-None-Match` 命中：304。
- 前端 `CHAT.TFile` 增加 `version` / `modifiedAt`；
  `agentWorkspace.ts` 映射这两个字段。
- `workspaceFileKey` 改为 `relativePath` 优先；`getTaskFiles` 去重键同步。
- `ActionView` 文件 tab 改为 catalog 优先，工具卡旧快照 URL 不再覆盖当前 URL。
- 刷新按钮改为先 `statFile` 对账；版本不变保留缓存，版本变化更新 URL。
- `useSessionWorkspaceFiles.applyLiveWorkspaceFiles(sessionId, files, paths)` 对事件中的
  `relativePath` / `paths` 逐文件 `stat`，120ms 防抖；无路径/超阈值/失败时回退整树重读。
- `SessionProjectionService.noticePayload()` 的 `workspace_file` 分支增加
  `paths`：兼容扁平帧和 `eventData` 信封，兼容 `Map`、`File`、
  `CodeInterpreterResponse.FileInfo` 三种 `fileInfo` 形态。
- `useConversationStream` 与 `useSessionWorkspaceFiles` 消费
  `workspace.changed.paths`，只对受影响路径 `stat`；没有 `paths` 才重读整树。
- `collectWorkspaceFiles` 保护版本化条目：workspace 清单里的文件带 `version`，
  当前运行工具卡的同一路径快照没有版本，不能把清单 URL 覆盖回产物 URL。
- `stat` 失败不再当作“文件已删除”；先应用成功项，再回退整树重读，让真实删除和
  临时网络/鉴权失败都能收敛。
- 新增 `fileTabFreshness.ts`，把 catalog 优先的合并规则从组件中抽出并单测。

验证：

- `ui`：`npx tsc -b` 通过。
- `ui`：`npx vitest run` 定向测试通过（`fileTabFreshness`、`workspaceFiles`、
  `useSessionWorkspaceFiles`、`agentWorkspace`）。
- `Cute-agent-case`：`WorkspaceFileApplicationServiceTest` 3/3 通过。
- `Cute-agent-trigger`：`AgentWorkspaceControllerTest` 3/3 通过。
- `LocalFsWorkspaceStoreTest` 增加版本一致性、修改后版本变化用例。

尚未完成：

- P2 的 `fileKey` / 远端 etag 强版本、外部编辑器监听、PDF/PPTX 滚动位置保持。
- 真实浏览器 E2E 尚未在本轮执行；需要在真实会话里验证“打开 PDF → Agent 修改 →
  自动更新”和“未修改时只 stat、不重下内容”。
