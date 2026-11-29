---
title: HITL 让出工具调用配对与提交后发卡契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: shared pending tool-call pairing and after-commit HITL card delivery
source_zread:
supersedes:
superseded_by:
---

# HITL 让出工具调用配对与提交后发卡契约

## 它解决什么问题

HITL 状态机文档讲状态，卡片字段文档讲字段，但 AskUserQuestion、RequestDesktopControl、PlanApproval 三条让出链路还共享两个容易漏掉的不变量：让出前必须补齐 tool_call / tool_result 配对，卡片必须等事务提交后再发。本文把这两个共享组件收口。

## 适用范围

- `PendingYieldToolCalls` 的 toolCallId 解析、缺失 ID 兼容、waiting 占位。
- `AfterCommitCardSender` 的事务同步发送。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/yield/PendingYieldToolCalls.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/yieldcard/AfterCommitCardSender.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/yield/PendingYieldToolCallsTest.java`

## tool_call 配对解析

`resolve(messages, preferredToolCallId, toolName, assignMissingId)` 按以下顺序：

1. 显式 `preferredToolCallId` 非空时直接采用并 trim。
2. 扫描 TOOL 消息，收集已有真实回答的 toolCallId；内容含 `waiting_user_input` 的占位消息不算回答。
3. 从后往前找目标工具名的 ASSISTANT tool call，跳过已经回答的 ID。
4. tool call 没有 ID 时：`assignMissingId=true` 会生成 UUID 并回写 assistant tool call；否则跳过。AskUserQuestion / RequestDesktopControl 走 false，PlanApproval 兼容路径可走 true。

这条规则只回答“哪个 tool_call 还没配对”，不接管三条链路各自的收口流程。

## waiting 占位

让出时 memory 里常只有 assistant.tool_calls、还没有 tool result。OpenAI-compatible 网关会因为 tool_call 未配对返回 400，因此三条链路在落库前都要补一条 tool message：

- `appendWaitingToolResult(messages, toolCallId, observation)` 在 messages、toolCallId 为空或已有 tool result 时跳过。
- 占位内容必须包含 `waiting_user_input`，这样后续 `resolve` 不会把它当真实回答。
- 已有 tool result 时不重复补。

测试覆盖：补占位、不重复、空 ID 跳过、null 列表跳过、hasToolResult 判定、显式 ID 优先、最新未回答调用、忽略 waiting 占位、缺失 ID 兼容、工具名过滤。

## 提交后发卡

`AfterCommitCardSender.send(agentContext, messageId, messageType, payloadSupplier)`：

- 无 agentContext 或 Printer 时直接返回。
- payload 用 Supplier 懒加载，避免无 Printer 时白拼一次。
- 没有活动事务时立即发送，保证后台执行和测试路径不丢卡片。
- 有活动事务时注册 `TransactionSynchronization.afterCommit`，事务提交后才推送。

原因是卡片关联的记录在事务里落库；如果先发卡再回滚，前端会对着一条不存在的记录发起续跑。

## 关键不变量

- waiting 占位不是真实回答。
- 同一 tool_call 只能有一个真实 tool result。
- 兼容网关丢失 tool_call_id 时必须回写一致 ID。
- 卡片不能早于事务提交。

## 修改检查清单

- 是否改变 waiting 标记文本？
- 是否改变缺失 ID 兼容策略？
- 是否改变哪条链路允许 assignMissingId？
- 是否改变 afterCommit / 无事务行为？
- 是否同步 `PendingYieldToolCallsTest`？

## 相关文档

- `docs/architecture/runtime/hitl-resume.md`
- `docs/reference/hitl-cards.md`
- `docs/reference/mcp-input-required-resume-contract.md`
