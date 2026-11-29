---
title: 执行账本作为事实源
type: decision
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: domain + infrastructure + ui + evals
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 执行账本作为事实源

- ADR 编号：`0001`
- 决策状态：`accepted`
- 复审日期：`2026-11-29`

## 背景

系统同时存在实时 SSE、前端 state、working_memory 投影、历史回放和评测 trace。如果它们都被当作事实源，刷新、回放和终态判定会互相冲突。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ConversationHistoryReplayService.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/repository/ExecutionLedgerWriteRepository.java`
- 关键数据表 / 事件字段：`ai_agent_dialogue_run`、`ai_agent_llm_invocation`、`ai_agent_tool_invocation`、`ai_agent_artifact`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ExecutionLedgerBoundaryTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ReplayProjectorHiddenStateTest.java`
- 已知漂移：live terminal 与账本终态冲突时，以账本为准。

## 决策

以 Execution Ledger 作为执行事实真相源。SSE 是观察通道，working_memory 是 prompt 投影，前端 Timeline 是消费视图，评测 trace 是 Ledger 的导出事实。

## 备选方案

1. 以 SSE 回放缓冲作为事实源。
2. 以 working_memory 表作为事实源。
3. 以前端 TimelineStore 作为事实源。

## 为什么选它

Ledger 同时覆盖 Session、Run、LLM、Tool、Artifact 和 Timeline，具备持久化、可查询、可审计和跨端点一致的特点。

## 否决了什么，为什么

- SSE 缓冲会被按落库边界压缩，不能完整代表历史。
- working_memory 会被压缩替换，只服务下一轮 prompt。
- 前端 state 刷新即丢失，且多标签页不可共享。

## 后果与代价

- 写入链路必须谨慎维护事务和幂等。
- live terminal 不能直接关闭流，必须回查账本终态。
- 前端需要接受“先 live、后 committed”的双阶段模型。

## 验证证据

- `docs/architecture/README.md`
- `docs/architecture/timeline-render-contract.md`
- `docs/architecture/runtime/README.md`

## 关联代码路径

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/`
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/repository/`
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/`

## 关联计划

- `docs/plans/active/2026-11-29-documentation-depth-and-evidence-plan.md`
