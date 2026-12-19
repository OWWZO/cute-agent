---
title: 代码型工具调用 intent 字段契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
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
- 保护测试：
  - `ui/src/components/Dialogue/tools/toolMeta.test.ts`

## 字段 / 契约来源

`ToolCallIntentSchema.FIELD` 固定为 `intent`。schema 是 string，minLength=1，maxLength=160。描述要求用一句面向用户的话说明目的、对象和期望结果，不复述命令或源码，不写推理过程，不包含密钥、Cookie 或 Token。

后端工具描述通过 `descriptionSuffix()` 追加“必须提供 intent”。工具 schema 把 `intent` 放进 properties，并列入 required。前端 `ui/src/components/Dialogue/tools/toolMeta.ts` 对六类工具优先展示 intent，缺失或空白时回退到命令 / 源码摘要。

## 默认值与不变量

- intent 是展示与审计友好的调用意图，不是执行命令的一部分。
- 六个工具必须使用同一个字段名和同一段长度约束。
- 前端优先展示 intent；空白 intent 回退到字段摘要，不能显示空卡。
- intent 不得替代安全校验，也不得包含敏感信息。
- 新增代码型工具时，如果会显示命令或源码摘要，应纳入这套字段契约。

## 修改检查清单

- 是否改变字段名、长度上限或必填性？
- 是否遗漏某个代码型工具？
- 是否同步前端回退逻辑？
- 是否把敏感信息写进 intent？
