---
title: 代码型工具调用 intent 字段契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-20
verified_commit: working-tree
scope: exec_command + write_stdin + code_execution + code_mode + browser + agent_browser + host_cli
source_zread:
supersedes:
superseded_by:
---

# 代码型工具调用 intent 字段契约

## 它解决什么问题

说明为什么六个“代码 / 命令形态”工具统一要求 `intent`，以及它怎样跨越 schema、执行层、回放和前端工具卡展示。

## 适用范围

- `exec_command` / `write_stdin`
- `code_execution`
- `code_mode`
- `browser`
- `agent_browser`
- `host_cli`

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolCallIntentSchema.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/shell/ExecCommandTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/shell/WriteStdinTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/codemode/CodeModeTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/cli/HostCliTool.java`
  - `ui/src/components/Dialogue/tools/toolMeta.ts`
  - `ui/src/components/Dialogue/tools/TerminalToolCall.tsx`
  - `ui/src/components/Dialogue/tools/BrowserToolCall.tsx`
- 保护测试：
  - `ui/src/components/Dialogue/tools/toolMeta.test.ts`
  - `ui/src/components/Dialogue/tools/toolRegistry.test.ts`

## 字段 / 契约来源

`ToolCallIntentSchema.FIELD` 固定为 `intent`。schema 是 string，minLength=1，maxLength=160。描述要求用一句面向用户的话说明目的、对象和期望结果，不复述命令或源码，不写推理过程，不包含密钥、Cookie 或 Token。

后端工具描述通过 `descriptionSuffix()` 追加“必须提供 intent”。工具 schema 把 `intent` 放进 properties，并列入 required。前端 `ui/src/components/Dialogue/tools/toolMeta.ts` 的 `toolCallIntent()` 统一从入参提取 `intent`（参数尚未闭合的流式阶段也尽量提取），专用终端卡 `TerminalToolCall`（`exec_command` / `write_stdin` / `code_execution` / `code_mode` / `host_cli`）、浏览器卡 `BrowserToolCall`（`browser` / `agent_browser`）以及通用工具卡都优先展示它。**摘要主文本在折叠与展开态始终常驻**：有 `intent` 时显示同一句调用目的；没有 `intent` 或空白时回退到命令 / 源码摘要，展开详情后摘要不会收回，卡片内同时保留完整命令 / 源码与执行结果。

## 默认值与不变量

- intent 是展示与审计友好的调用意图，不是执行命令的一部分。
- 六个工具必须使用同一个字段名和同一段长度约束。
- 前端优先展示 intent，且折叠与展开都常驻；空白 intent 回退到字段摘要（同样常驻），不能显示空卡。
- 专用工具卡必须直接消费 `toolCallIntent()`，不能只靠通用卡的 `toolSummary()`。
- intent 不得替代安全校验，也不得包含敏感信息。
- 新增代码型工具时，如果会显示命令或源码摘要，应纳入这套字段契约。

## 修改检查清单

- 是否改变字段名、长度上限或必填性？
- 是否遗漏某个代码型工具？
- 是否同步前端回退逻辑？
- 是否把敏感信息写进 intent？
