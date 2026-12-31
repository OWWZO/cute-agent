---
title: 提示词装配契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-12
verified_commit: 86e17304
scope: prompt assembler + user-facing contract
source_zread:
supersedes:
superseded_by:
---

# 提示词装配契约

## 它解决什么问题

模型调用总览记录了请求和失败恢复，但没有写清 system prompt 如何按角色和能力装配。本文补齐 Agent 智能层的提示词装配面。数字员工动态生成链路已移除，相关段落只保留为历史说明。

## 适用范围

- `AgentPrompt` 的模块化提示词片段与旧版本清理。
- `PromptAssembler` 的主 Agent、Worker、Coordinator 装配。
- `ReActAgent` 的终答恢复路径。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/AgentPrompt.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/PromptAssembler.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/PromptBundle.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ReActAgent.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/AgentPromptContractStripTest.java`

## 模块化提示词

`AgentPrompt` 把 system prompt 拆成可组合片段：

- `AGENT_CORE_RULES`：先理解目标、只做当前任务、检查现状、验证结果、中文终答。
- `DEFAULT_AGENT_DIRECTIVE`：通用智能助手身份。
- `BACKGROUND_TASK_GUIDANCE`：后台 Worker 自动回传、不轮询、SendMessage / AgentList / TaskStop。
- `PARALLEL_TOOL_GUIDANCE`：独立工具在同一次回复中并行请求。
- `MEMORY_GUIDANCE`：只保存稳定事实，流程和可复用方法写成 skill。
- `WORKSPACE_GUIDANCE`：cwd 不一致契约（workspace_* 裸路径按会话 cwd、workspace_cd 只改该基准；exec_command/host_cli/code_execution 在 Home 根、裸文件名在 Home 根找）；所有会话共享同一 Home、无会话级隔离；新任务交付物先建 `workspace/<任务关键词-日期或短标识>/` 子目录再写，不裸写 `workspace/report.md` 等通用名（用户指定路径、改已有文件、延续同一任务、既定落点除外），跨步骤结果落文件。
- `AGENT_DISPATCH_GUIDANCE`：边界清晰才派发，结果由当前 Agent 综合。
- `USER_FACING_REPLY_CONTRACT`：终答契约，marker 为 `USER_FACING_REPLY_CONTRACT_V9`。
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

`ensureUserFacingReplyContract` 会先清理旧版 V1–V8 和旧的协调者终答契约，再用 V9 marker 判断是否已经注入，避免重复拼接。终答契约要求：

- 无工具调用的 assistant 文本就是用户最终回复。
- 先结论，禁止套话开场/收尾。
- 不重贴 tool observation、整表、日志或完整报告正文。
- 有文件交付时用单独一段 `$$$` + 工作区相对路径或唯一文件名，多个用顿号分隔。
- 正文引用文件一律用 Home 相对路径作链接/图片目标，禁止贴 previewUrl/downloadUrl/ticket 或任何签名 URL，前端按相对路径补预览前缀。
- 无文件不要 `$$$`；该规则不作用于 tool call 参数与代码。

OpenUI 常驻提示词来自生成的 `openui/prompt-resident.txt`；产物缺失时退化成纯 Markdown，不让链路挂掉。

## 数字员工提示词（已移除）

旧版 `ReActAgent` 会根据任务动态调用模型生成数字员工配置，再用 `{{task}}`、`{{ToolsDesc}}`、`{{query}}` 模板替换并更新工具池。该链路会产生一次与 ReAct 主循环无关的内部 `ask`，既污染缓存健康观测，也会让可用工具集在 run 内变化。现在已完全移除，不再配置、生成或动态绑定数字员工工具。流式协议中的展示标签字段仅为历史兼容保留，不再由该链路写入。

## 关键不变量

- 工具以 API `tools[]` 为准，system 不写死工具清单。
- Coordinator 不叠加 REACT 底座。
- 终答契约和 OpenUI 协议都靠 marker 幂等注入。
- 旧版终答契约必须先清掉再加新版。
- 不在 run 中动态生成或重新绑定数字员工工具。

## 修改检查清单

- 是否新增提示词片段？是否说明适用角色和开关？
- 是否改变版本号或 hash 口径？
- 是否改变终答 marker 或旧版清理范围？
- 是否同步两个提示词测试？

## 相关文档

- `docs/architecture/llm-invocation-and-prompt.md`
- `docs/architecture/runtime/re-act-loop.md`
- `docs/reference/agent-tool-reload-state-contract.md`
- `docs/reference/openui-intent-repair-contract.md`
