---
title: MCP InputRequired 隐藏续跑快照与 fail-closed 恢复契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-20
verified_commit: 86e17304
scope: MCP input-required HITL resume + hidden McpInput snapshot
source_zread:
supersedes:
superseded_by:
---

# MCP InputRequired 隐藏续跑快照与 fail-closed 恢复契约

## 它解决什么问题

MCP 总览记录了 InputRequired 复用 HITL、`requestState` 不进入公开历史。本文补齐真正的安全边界：隐藏 `McpInput` 保存哪些字段、用户回答如何回填、恢复时怎样验证指纹和 toolCallId、失败时为什么绝不调用 MCP。

## 适用范围

- `McpInput` 隐藏续跑凭据。
- `UserQuestionResumeContext` 瘦快照中的 `mcpInput`。
- `AskUserResumeApplicationService.appendMcpResumeObservation` 的恢复与替换逻辑。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/askuser/McpInput.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/askuser/UserQuestionResumeContext.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/askuser/AskUserResumeApplicationService.java`
- 保护测试：
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/askuser/AskUserResumeApplicationServiceTest.java`

## 隐藏快照字段

`McpInput` 只在 HITL resume context 中存在，不能进入 SSE、问题正文或公开 API。字段包括：

- `mcpId`、`toolName`、`toolCallId`：定位原始工具调用。
- `argumentsJson`：首次触发 InputRequired 时的规范化参数快照。
- `requestState`：MCP 返回的不透明续跑状态。
- `requestFingerprint`：由 mcpId、toolName、argumentsJson 计算出的请求指纹。

`UserQuestionResumeContext` 是瘦快照，只保存重建 Agent 所需字段；普通 AskUserQuestion 的 `mcpInput` 为 null。字段回退按 `request` 优先、`AgentContext` 兜底，避免续跑时意外切换 agentType、model、thinking 或 thinkingEffort。

## 用户回答回填

`buildMcpInputResponses` 遍历问题的 `mcpInputKey`，从用户答案中按问题文本取值，组装 `Map<String, Object>`。只有非空答案会进入 responses；没有 `mcpInputKey` 的问题被忽略。

恢复调用 `McpToolExecutor.resumeTool(mcpInput, inputResponses, NOOP)`，返回 `ToolResultPayload`。续跑结果按 `ModelContent` 写回 tool message（保留文本与图片等内容块）；仅当既无纯文本又无媒体内容时才替换为兜底文案“MCP tool returned no result.”。

## Fail-closed 校验顺序

恢复前必须全部通过：

1. 存在 `UserQuestionRecord` 与 `McpInput`；否则原样返回工作消息。
2. 存在 `McpToolExecutor`；否则抛“缺少 McpToolExecutor”。
3. record 与 mcpInput 的 `toolCallId` 都非空且完全一致；否则抛“toolCallId 不匹配”。
4. mcpId、toolName、argumentsJson、requestState、requestFingerprint 都非空；否则抛“续跑上下文不完整”。
5. 重新计算 `McpRequestFingerprint.of(mcpId, toolName, argumentsJson)`，必须等于快照；否则抛“fingerprint 不匹配”。
6. `argumentsJson` 必须能被 JSON 解析；否则抛“参数快照损坏”。

任何一步失败都不会调用 MCP 执行器。测试明确验证 fingerprint 不匹配和 toolCallId 不匹配时 `verifyNoInteractions(executor)`。

## Observation 替换

成功后，从 working messages 中删除同一 `toolCallId` 的旧 TOOL 消息，再追加一条承载续跑 `ModelContent` 内容块的新 tool message。这样模型看到的是“用户补充输入后，MCP 工具真正返回的结果”，不会同时保留 InputRequired 的旧占位 observation。

## 关键不变量

- `requestState` 和原始参数只在隐藏续跑链路中流转。
- 续跑前后工具身份和参数必须完全一致。
- 校验失败必须 fail closed，不能带部分上下文调用 MCP。
- 成功后只保留替换后的 tool observation。

## 修改检查清单

- 是否改变 `McpInput` 字段或序列化方式？
- 是否改变 fingerprint 组成？
- 是否改变 toolCallId 匹配规则？
- 是否改变回答回填键？
- 是否同步 `AskUserResumeApplicationServiceTest`？

## 相关文档

- `docs/architecture/runtime/hitl-resume.md`
- `docs/reference/mcp-prompt-and-completion-contract.md`
- `docs/reference/hitl-cards.md`
