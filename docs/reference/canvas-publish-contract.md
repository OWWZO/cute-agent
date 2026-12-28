---
title: Canvas 画布发布契约
type: reference
status: retired-replay-only
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: canvas publish + argument salvage + preview link verification
source_zread:
supersedes:
superseded_by:
---

# Canvas 画布发布契约

> 2026-12-28 起 `canvas_publish` 已从模型工具表摘除、不再注册，模型看不到该工具；本文保留为历史回放契约（结构化输出表、投影器与前端 html 事件合并仍兼容旧会话）。

## 它解决什么问题

`canvas_publish` 不上传新 HTML，也不接受 inline HTML；它只把当前会话工作区里已经写好的 HTML 文件发布成可预览、可下载的稳定链接。本文说明路径抢救、工作区边界、链接探活、结构化输出和前端卡片合并的完整契约。

## 适用范围

- `canvas_publish` 工具参数与执行结果。
- 模型生成截断 JSON 时的 html_path 抢救。
- 预览 / 下载 URL 的现场探活与结构化输出。
- 前端工具卡与 html 预览事件的合并。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/canvas/CanvasPublishTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/canvas/CanvasPublishArgSalvage.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java`
  - `ui/src/conversation/render/toolCardModel.ts`
  - `ui/src/components/Dialogue/tools/GenericToolCall.tsx`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/canvas/CanvasPublishToolTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/canvas/CanvasPublishArgSalvageTest.java`
  - `ui/src/conversation/render/toolCardModel.test.ts`
  - `ui/src/components/Dialogue/tools/toolRegistry.test.ts`

## 参数与语义

- `html_path` 必填；必须指向当前会话工作区中已存在的 HTML 文件。
- `title` 可选，默认 `Canvas`。
- `open_in_panel` 默认 true；只有明确为 false 时不通知前端打开预览面板。
- 不接受 inline HTML；先由 `workspace_write` / `workspace_edit` 写文件，再发布。
- 工具描述不写死某个界面通道工具名，避免能力未装配时产生幻觉调用。

## 参数抢救

`CanvasPublishArgSalvage` 在工具执行前处理被截断或格式损坏的参数：

1. 先正常解析 JSON。
2. 解析失败时只抢救 `html_path` 和可选 `title`。
3. 抢救成功时写入 `__salvaged = true`，执行结果也携带 `salvaged`。
4. 没有完整 `html_path` 时直接失败，不尝试从 inline HTML 恢复。

`ToolExecutionPipeline` 只对该工具调用这套抢救逻辑，并记录“args salvaged”告警。

## 路径与链接安全

路径校验先做词法 normalize，再做真实路径校验：

- 绝对路径和相对路径都必须在当前 session 的 workspace root 下。
- 文件必须是普通文件。
- `candidate.toRealPath()` 必须仍在 session root 的 real path 下，防止工作区内符号链接指向外部。
- URL 路径按 `/` 分段逐段 URL 编码，sessionId 也单独编码。

发布前从 `CuteConfig.codeInterpreterUrl` 构造 preview / download URL，并通过 `FileArtifactPort.readBytes(url, 10)` 现场读回一次。链接不可读时工具失败，不允许“生成了链接但 404”被当作成功。

## 输出与前端合并

结构化输出 `CanvasPublishToolOutput` 包含：

- `title`、`mode=html`、`primaryFileName`
- `previewUrl`、`downloadUrl`
- `openInPanel`、`salvaged`
- `fileRefs`

当 `openInPanel=true` 时，工具通过 printer 发送 `isFinal=true` 的 html 事件，供右侧预览打开。实时链路是 `tool_call`，历史回放可能是 `html`；前端 `toolCalls.ts` 把 html 预览事件合并回原 `canvas_publish` 工具卡，避免卡片被替换成不可点击的任务。

## 关键不变量

- canvas_publish 只发布已存在工作区文件，不上传、不 inline。
- 参数抢救只恢复路径字段，不能恢复任意 HTML。
- 工作区边界同时检查 normalize 路径和 real path。
- 发布链接必须现场探活。
- 成功与失败都返回稳定的结构化输出。
- 前端保留原工具卡身份，仅合并预览信息。

## 修改检查清单

- 是否改变 html_path 必填语义或允许 inline HTML？
- 是否改变 URL 分段编码规则？
- 是否绕过符号链接 real path 检查？
- 是否跳过 preview / download 链接探活？
- 是否让前端卡片替换掉原 tool_call？
- 是否同步 `CanvasPublishToolTest`、`CanvasPublishArgSalvageTest` 和前端测试？

## 相关文档

- `docs/architecture/workspace-and-artifacts.md`
- `docs/reference/artifact-card-contract.md`
- `docs/reference/tool-catalog.md`
