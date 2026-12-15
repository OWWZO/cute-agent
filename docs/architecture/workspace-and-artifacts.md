---
title: 工作区、产物与预览体系
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-15
verified_commit: 86e17304
scope: workspace + artifacts + file preview + action view
source_zread:
supersedes:
superseded_by:
---

# 工作区、产物与预览体系

## 工作区标签页状态与滚动恢复

工作区标签页模型由 `ui/src/components/ActionView/workspaceTabsModel.ts` 等文件承担：搜索排序按标题完全匹配、词首、包含、副标题/路径、类型词五档打分；空查询保持打开顺序，同分稳定排序。

`ui/src/components/ActionView/workspaceTabStateCache.ts` 以 20 个会话为上限做 LRU 缓存，只保存 tabs、selectedKey 和 viewMode 的轻量快照；关闭工作区再展开时恢复。`workspaceTabScrollRestore.ts` 优先按 `data-scroll-anchor-id` 恢复锚点偏移，找不到锚点时回退到比例滚动；接近底部 32px 时记为 atBottom。`workspaceTabHistory.ts` 只记录前台主动切换，关闭 tab 的落点不污染返回栈。

## Office 预览链接安全

`ui/src/lib/office/documentLinkSafety.ts` 是 docx / xlsx / pptx 预览共用的唯一链接净化实现。它只允许 http(s) 外链和文档内锚点，拒绝控制字符与非 http(s) 协议；renderer 写入 DOM 后再通过 MutationObserver 收口，外链点击统一交给受控浏览器入口，不在预览容器内直接导航。

## 它解决什么问题

本文说明 Agent 生成的文件如何进入会话工作区、如何被登记为 artifact、如何出现在前端右侧预览，以及刷新后如何恢复。

## 当前系统怎么做

工作区路径由 `WorkspacePaths` / `WorkspacePathGuard` 约束，默认 root 是 `cute-tool/skilloutput/{sessionId}`。工具读写都经过 workspace 层，不能绕出授权根目录。

产物由 `FileArtifactUploader` 登记，和 request/session/task 建立归属关系。前端 `ActionView` / 工作区标签模型负责把 artifact 映射成 HTML、PDF、PPTX、Word、Excel、代码等预览。

## 上传附件物化与模型可见清单

用户本轮随消息上传的 `sessionFiles` 先由 `PrepareAgentContextAssembly.materializeSessionFiles` 交给
`WorkspaceSessionFileMaterializer` 做 best-effort 物化。物化器对每个非空上传条目返回一条
`MaterializedSessionFile` 报告，覆盖成功、无下载地址、下载失败、空内容、超限、非法路径、
路径重复、写入失败和工作区不可用；失败只记稳定原因码，不阻断主请求。

`SessionFileContextFormatter` 只根据报告生成事实清单，写入 `AgentContext.turnFileContext`。
`BaseAgent.run` 在 working memory / `session_env` 初始化之后、用户 query 之前插入一条
`role=USER`、`modelOnly=true`、`modelOnlyKind=file_context` 的消息。working memory 对应保存为
`visibility=MODEL_ONLY`、`message_kind=file_context`，下一轮和刷新后续跑可继续 hydrate。

清单只包含文件数量、展示名、工作区相对路径、MIME、大小和是否可读取；不包含文件内容、
签名 URL、绝对路径、工具选择建议或“不要猜测”等行为指导。用户可见聊天记录只显示原始 query
和附件 chip；LTM 与 session_search 不采集该消息。

## 会话树产物实时同步

文件产物按根会话作用域登记（`AgentContext.fileScopeId()`）。会话树内任一 Agent（主 Agent、前台/后台子 Agent、任意深度嵌套子 Agent）写出 workspace 文件时：

1. `WorkspaceFileRegistration` / CLI 产物物化 / 代码执行工具照常发送 `file` 事件；
2. `WorkspaceFileEventPrinter` 把 `file` 事件留给子会话投影流（或透传回退的父流），保持原有时间线行为；
3. 同一事件同时发布到**根会话**事件总线，`packageType=workspace_file`；
4. 前端常驻控制流消费该帧，只把它当作“workspace 变了”的失效信号，并通过
   `sessionNoticeBus` 发布 `workspace.changed` 会话通知；
5. 已打开的工作区目录浏览器只更新受影响的已加载目录：事件带 `relativePath` 时
   对路径调用 `GET /api/agent/workspace/files/stat`，命中已有条目就原地更新，
   目录或 stat 失败时只重读该父目录这一层；未打开工作区时只记脏标记，不发请求。
   完整清单 `useSessionWorkspaceFiles` 只在调用方显式加载过时才按原规则刷新缓存；
   结论卡有 `$$$` 文件段但清单尚未加载且匹配不全时，`useSessionFileTasks` 会显式
   补拉一次清单，保证首屏摘要不展开轨迹也能匹配出文件卡。

文件事实不再来自会话产物索引。读取面通过 `WorkspaceStore` 端口取数：本地实现
`LocalFsWorkspaceStore` 直接遍历 `WorkspaceService.resolveSessionWorkspaceRoot`
返回的根目录；接远端沙箱或对象存储时替换实现即可，URL 契约不变。子会话沿
`parent_session_id` 上溯，因此主 Agent、子 Agent、后台 Agent 写出的文件进入同一棵树。
`workspace_file` 事件只负责低延迟提示，漏帧由用户打开目录层时重新读取该层补偿。

内容预览走 `GET /api/agent/workspace/{sessionId}/content?path=...&v=...`，不带 token：
拿到 `sessionId + 精确相对路径` 即可读取，刚写完的文件第一次点击就能打开，
不依赖 artifact 登记或文件服务索引是否已追上。路径仍受 workspace 根约束，
读取侧不创建目录，未知 sessionId 只返回 404。

`version` 由 `WorkspaceStore` 按文件元数据生成（本地实现是修改时间、大小和文件身份），
不读取文件内容。带 `v` 且与当前版本一致的请求返回
`Cache-Control: private, max-age=31536000, immutable` 和 `ETag`；`v` 缺失或与当前
版本不一致时返回 `private, no-cache` 和最新内容；`If-None-Match` 命中时返回 304。
这样文件未变时走浏览器缓存，文件变更时 URL 变化、立即读取最新版本。

### 工作区目录按层懒加载（2026-12-15）

切换会话、恢复会话时不再自动扫描整棵工作区；`sessionWorkspaceFiles` 只保留为显式的
完整清单能力，聊天任务与 artifact 仍通过 `collectWorkspaceFiles(taskList)` /
`sessionArtifactFiles` 解析，不再反向触发全树扫描。

- 右侧工作区真正展开并显示“工作区首页”时，`useWorkspaceDirectoryBrowser` 才请求根层：
  `GET /api/agent/workspace/files/tree?sessionId=...&maxDepth=1&includeDirectories=true&limit=500`。
  背景保活实例和已收起的工作区不请求文件目录。
- 用户展开某个文件夹时才请求该文件夹这一层（带 `path=<relativePath>`），命中缓存后
  折叠再展也不重复请求；切换会话清空该会话的目录缓存。
- 后端 `WorkspaceStore.list(..., includeDirectories)` / `LocalFsWorkspaceStore` 在
  `includeDirectories=true` 时返回当前遍历层的目录和文件：目录条目 `directory=true`、
  `size=0`、`contentType=null`，`relativePath` 相对工作区根；继续跳过 `IGNORED_DIRS`
  与 symlink。默认 `includeDirectories=false` 保持只返回文件的旧语义。
- `WorkspaceFileTree` 复用原有行样式、图标和本地“显示更多”分页，增加目录加载态、
  错误重试、空文件夹和 `truncated` 提示；`WorkspaceHomePanel` 与 `TaskFileSidebar`
  接入同一个目录浏览器，任务产物清单仍作为独立兜底来源，不互相覆盖。
- 工具卡/文件卡路径解析改为 `resolveWorkspaceFileByPathWithStat`：先查内存命中，未命中
  按精确路径调用 `files/stat`，有界重试后仍失败由调用方走缺失提示，不再刷新整树。

## 模块边界

- `domain/.../runtime/tool/workspace/`：路径、读写、搜索、编辑。
- `domain/.../runtime/artifact/`：产物登记与上传。
- `domain/.../tool/workspace/WorkspaceStore.java`：工作区文件存储端口
  （list / stat / open）。
- `infrastructure/.../workspace/LocalFsWorkspaceStore.java`：本地磁盘实现。
- `case/.../agent/file/WorkspaceFileApplicationService.java`：会话授权 + 把存储事实
  映射成带内容 URL 的响应。
- `trigger/.../AgentFileController.java`、`AgentWorkspaceController.java`：文件接口。
- `ui/src/components/ActionPanel/`、`ui/src/components/ActionView/`：预览渲染与标签模型。
- `ui/src/lib/filePreview/`、`office/`、`pdf/`、`pptx/`：具体文件预览实现。

## 主调用链

1. Agent 工具写入 workspace 文件。
2. 文件变更进入 workspace read state / registration。
3. 产物工具或上传器登记 artifact。
4. `workspace_file` 事件携带路径时，前端只 `stat` 已加载目录里的文件；目录或
   stat 失败时重读该父目录层，未打开工作区时只记脏标记，不触发整树扫描。
5. 文件标签以 `relativePath` 为身份；workspace catalog 的版本化 URL 优先，工具卡快照 URL 只做兜底。
6. 刷新后从 session / replay 数据恢复 artifact 引用；打开文件时先对账版本，再决定命中缓存还是重载。

## 关键不变量

- 所有路径必须落在授权 workspace root。
- 子 Agent 文件产物要保留根 session 归属，不能丢失 lineage。
- 子 Agent 文件事件不能只写父 run 流；必须同时按根会话作用域发布。
- `workspace_file` 控制帧不带 eventSeq，不能进入时间线回放；漏帧靠打开/刷新对应目录层补偿。
- 文件身份是 `relativePath`，不是某一次 artifact 的 URL；同路径的工具卡和文件树必须收敛到同一个 tab。
- 有 `v` 且版本匹配的内容 URL 才允许 immutable；无版本或旧版本 URL 必须 no-cache。
- `/files` 是后台对齐读取，失败不弹全局 toast；草稿会话（只有前端 sessionId）不建控制流。
- `$$$` 文件卡要能映射到真实 workspace 文件。
- HTML 产物不能因截断被误判为损坏。
- 工作区标签不能因普通 `tool_call` 无产物而空打开。
- PDF/PPTX/Office 预览失败要保留文件入口，而不是整体消失。

## 已知偏差

- `ui/dist-doc/` 是构建产物，不应作为预览源码入口。
- 大量相关缺陷修复散在 `docs/plans/active/`，当前稳定行为要按代码和测试核对。

## 相关决策

- workspace 工具统一做路径守卫。
- artifact 与事件分离，事件只携带引用和元信息。
- 前端按文件类型选择预览器，不在后端渲染业务 UI。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/artifact/FileArtifactUploader.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceSessionFileMaterializer.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/SessionFileContextFormatter.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspacePaths.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceStore.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/workspace/LocalFsWorkspaceStore.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentWorkspaceController.java`
  - `ui/src/components/ActionView/useWorkspaceDirectoryBrowser.ts`
  - `ui/src/components/ActionView/WorkspaceFileTree.tsx`
  - `ui/src/components/ActionView/workspaceFiles.ts`
  - `ui/src/components/ActionView/workspaceTabsModel.ts`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/WorkspacePathsTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/WorkspaceRootLineageTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceSessionFileMaterializerTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/workspace/SessionFileContextFormatterTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/agent/BaseAgentTurnFileContextTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/infrastructure/LocalFsWorkspaceStoreTest.java`
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/file/WorkspaceFileApplicationServiceTest.java`
  - `ui/src/components/ActionView/useWorkspaceDirectoryBrowser.test.tsx`
  - `ui/src/components/ActionView/WorkspaceFileTree.test.tsx`
  - `ui/src/components/ActionView/workspaceFiles.test.ts`
  - `ui/src/pages/Home/useSessionWorkspaceFiles.test.tsx`
  - `ui/src/utils/chat.test.ts`
  - `ui/src/conversation/render/conversationToolTask.test.ts`
- 修改检查清单：
  - 是否改变 workspace root 或路径守卫？
  - 是否影响 artifact lineage？
  - 是否影响刷新后的预览恢复？
  - 是否保留无产物工具不打开工作区的规则？
  - 是否仍把附件清单限制为模型可见，且不改变用户 query / system prompt？
