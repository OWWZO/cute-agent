---
title: 工作区、产物与预览体系
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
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
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspacePaths.java`
  - `ui/src/components/ActionView/workspaceTabsModel.ts`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/WorkspacePathsTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/WorkspaceRootLineageTest.java`
  - `ui/src/utils/chat.test.ts`
  - `ui/src/utils/conversationHistory.test.ts`
- 修改检查清单：
  - 是否改变 workspace root 或路径守卫？
  - 是否影响 artifact lineage？
  - 是否影响刷新后的预览恢复？
  - 是否保留无产物工具不打开工作区的规则？
