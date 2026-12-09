---
title: 工作区、产物与预览体系
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-08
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
4. 前端常驻控制流（`GET /api/agent/session/{id}/stream?keepAlive=true`）消费该帧，按 `relativePath/resourceKey` 幂等 upsert 左侧文件列表；
5. 断线重连、切会话或刷新时，控制流重新建连后强制拉一次 `GET /files` 对齐。
   控制流只在 session 行已落库后建立：新建会话的首条消息要等 POST 接受后才建流，
   否则建连回调会比落库更早发出 `/files`，拿到「当前会话不存在」。

父 run 流不再是文件事件的跨会话中继：后台子 Agent 的父 run 已经收尾，嵌套子 Agent 的父流也不是根会话流。`/files` 聚合 SQL 使用 `root_session_id = 根会话` 等值查询覆盖整棵树（复用 `idx_dialogue_session_root`），兜底清单与实时事件作用域一致。

## 模块边界

- `domain/.../runtime/tool/workspace/`：路径、读写、搜索、编辑。
- `domain/.../runtime/artifact/`：产物登记与上传。
- `trigger/.../AgentFileController.java`、`AgentWorkspaceController.java`：文件接口。
- `ui/src/components/ActionPanel/`、`ui/src/components/ActionView/`：预览渲染与标签模型。
- `ui/src/lib/filePreview/`、`office/`、`pdf/`、`pptx/`：具体文件预览实现。

## 主调用链

1. Agent 工具写入 workspace 文件。
2. 文件变更进入 workspace read state / registration。
3. 产物工具或上传器登记 artifact。
4. 事件携带 artifact 元信息进入前端工具卡。
5. 前端根据文件类型打开对应工作区标签。
6. 刷新后从 session / replay 数据恢复 artifact 引用和预览状态。

## 关键不变量

- 所有路径必须落在授权 workspace root。
- 子 Agent 文件产物要保留根 session 归属，不能丢失 lineage。
- 子 Agent 文件事件不能只写父 run 流；必须同时按根会话作用域发布。
- `workspace_file` 控制帧不带 eventSeq，不能进入时间线回放；漏帧靠 `/files` 对齐补偿。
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
  - `ui/src/components/ActionView/workspaceTabsModel.ts`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/WorkspacePathsTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/WorkspaceRootLineageTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceSessionFileMaterializerTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/workspace/SessionFileContextFormatterTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/agent/BaseAgentTurnFileContextTest.java`
  - `ui/src/utils/chat.test.ts`
  - `ui/src/conversation/render/conversationToolTask.test.ts`
- 修改检查清单：
  - 是否改变 workspace root 或路径守卫？
  - 是否影响 artifact lineage？
  - 是否影响刷新后的预览恢复？
  - 是否保留无产物工具不打开工作区的规则？
  - 是否仍把附件清单限制为模型可见，且不改变用户 query / system prompt？
