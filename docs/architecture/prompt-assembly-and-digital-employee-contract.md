---
title: 提示词装配与数字员工提示词契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: prompt assembler + user-facing contract + digital employee tool summarization
source_zread:
supersedes:
superseded_by:
---

# 提示词装配与数字员工提示词契约

## 它解决什么问题

模型调用总览记录了请求和失败恢复，但没有写清 system prompt 如何按角色和能力装配，也没有写清数字员工模板如何把工具描述裁剪到可控长度。本文补齐 Agent 智能层的提示词装配面。

## 适用范围

- `AgentPrompt` 的模块化提示词片段与旧版本清理。
- `PromptAssembler` 的主 Agent、Worker、Coordinator 装配。
- `ReActAgent` 的数字员工模板占位符替换与工具摘要。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/AgentPrompt.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/PromptAssembler.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/PromptBundle.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ReActAgent.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/DigitalEmployeePromptFormattingTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/AgentPromptContractStripTest.java`

## 模块化提示词

`AgentPrompt` 把 system prompt 拆成可组合片段：

- `AGENT_CORE_RULES`：先理解目标、只做当前任务、检查现状、验证结果、中文终答。
- `DEFAULT_AGENT_DIRECTIVE`：通用智能助手身份。
- `BACKGROUND_TASK_GUIDANCE`：后台 Worker 自动回传、不轮询、SendMessage / AgentList / TaskStop。
- `PARALLEL_TOOL_GUIDANCE`：独立工具在同一次回复中并行请求。
- `MEMORY_GUIDANCE`：只保存稳定事实，流程和可复用方法写成 skill。
- `WORKSPACE_GUIDANCE`：跨步骤结果落文件。
- `AGENT_DISPATCH_GUIDANCE`：边界清晰才派发，结果由当前 Agent 综合。
- `USER_FACING_REPLY_CONTRACT`：终答契约，marker 为 `USER_FACING_REPLY_CONTRACT_V6`。
- `OPENUI_PROTOCOL_MARKER`：界面输出通道，marker 为 `OPENUI_PROTOCOL_V1`。

`REACT_SYSTEM_PROMPT` 是兼容底座；新链路应通过 `PromptAssembler` 按能力装配。

## PromptAssembler

角色分三类：`MAIN`、`WORKER`、`COORDINATOR`。

- Coordinator 使用 `PlanSolvePrompt.ORCHESTRATION` + worker 目录，不叠加 REACT 底座。
- Worker 使用 core + agent role，并包含 Agent 调度指引。
- 后台任务、并行工具、工作区指引按当前 ToolCollection 能力决定。
- memory / skill 细则由 BaseAgent 的运行时能力块追加，避免在这里重复。
- skill index、任务说明、benchmark contract 按上下文可选注入。
- 主 Agent 与 Coordinator 注入 OpenUI 协议；Worker 继续走普通文本终答。

`assemble` 返回 `PromptBundle(systemPrompt, version, hash, sections)`。版本号是 `prompt-v1:` + system prompt SHA-256 前 12 位；稳定前缀应只在会话首轮生成一次，后续由快照复用。

## 终答契约幂等清理

`ensureUserFacingReplyContract` 会先清理旧版 V1–V5 和旧的协调者终答契约，再用 V6 marker 判断是否已经注入，避免重复拼接。终答契约要求：

- 无工具调用的 assistant 文本就是用户最终回复。
- 先结论，禁止套话开场/收尾。
- 不重贴 tool observation、整表、日志或完整报告正文。
- 有文件交付时用单独一段 `$$$` + 工作区相对路径或唯一文件名，多个用顿号分隔。
- 无文件不要 `$$$`；该规则不作用于 tool call 参数与代码。

OpenUI 常驻提示词来自生成的 `openui/prompt-resident.txt`；产物缺失时退化成纯 Markdown，不让链路挂掉。

## 数字员工提示词

`ReActAgent.formatSystemPrompt(task)` 使用数字员工模板替换三类占位符：

- `{{task}}`：当前任务。
- `{{ToolsDesc}}`：裁剪后的工具摘要。
- `{{query}}`：用户原始查询。

模板未配置时抛 `IllegalStateException`，阻断无效 LLM 调用。

`buildDigitalEmployeeToolPrompt` 只保留每个工具描述的首行，归一化空白；单条超过 `DIGITAL_EMPLOYEE_TOOL_DESC_MAX_LEN` 后截断并加省略号。工具摘要总长度上限 `DIGITAL_EMPLOYEE_TOOL_PROMPT_MAX_LEN = 1200`，超限追加“工具描述已截断，保留核心工具摘要”并停止。测试明确要求不把“当前可用 skills”和实现细节带入数字员工提示词。

## 关键不变量

- 工具以 API `tools[]` 为准，system 不写死工具清单。
- Coordinator 不叠加 REACT 底座。
- 终答契约和 OpenUI 协议都靠 marker 幂等注入。
- 旧版终答契约必须先清掉再加新版。
- 数字员工工具描述必须短、只取首行且有总长度上限。

## 修改检查清单

- 是否新增提示词片段？是否说明适用角色和开关？
- 是否改变版本号或 hash 口径？
- 是否改变终答 marker 或旧版清理范围？
- 是否改变数字员工工具摘要长度或截断文案？
- 是否同步两个提示词测试？

## 相关文档

- `docs/architecture/llm-invocation-and-prompt.md`
- `docs/architecture/runtime/re-act-loop.md`
- `docs/reference/agent-tool-reload-state-contract.md`
- `docs/reference/openui-intent-repair-contract.md`
