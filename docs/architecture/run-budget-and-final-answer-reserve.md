---
title: 共享 RunBudget 与最终答案预留契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: run-level shared budget across main agent, subagents and parallel forks
source_zread:
supersedes:
superseded_by:
---

# 共享 RunBudget 与最终答案预留契约

## 它解决什么问题

评测预算不是只给单个 Agent 的计数器。`RunBudget` 在同一 run 的主 Agent、子 Agent 和并发 fork 之间共享，控制工具调用前置门禁、软阈值收尾、硬超限，以及必须给最终答案留出的额度。没有挂载该对象的普通运行保持旧行为。

## 适用范围

- `RunBudget` 的 token、wall time、tool call、step 约束。
- `ToolExecutionPipeline` 的工具前置门禁。
- `BaseAgent` 的收尾权领取与 `finalizeAfterBudget`。
- 并行 fork 的预算继承。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/budget/RunBudget.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/RunBudgetFinalizationTest.java`

## 预算维度与软阈值

`RunBudget.create(maxTotalTokens, maxWallMs, maxToolCalls, maxSteps)` 的缺省软阈值比例是 `0.8`；非正数上限会被视为未设置。软阈值按向上取整计算：

- `softTokenLimit = ceil(maxTotalTokens * softRatio)`
- `softToolLimit = max(1, ceil(maxToolCalls * softRatio))`
- `softWallLimit = ceil(maxWallMs * softRatio)`
- step 预留是 `currentStep >= max(0, maxSteps - 1)`，即最后一步留给最终答案。

`recordTokens` 记录真实用量。已经发生的 LLM 调用不能回滚，即使 token 超过硬上限也会记账，并设置 `total_tokens` 硬超限或 `token_reserve` 软停止原因。

## 工具前置门禁

`ToolExecutionPipeline.executeInternal` 在解析参数、执行工具之前调用 `tryAcquireTool()`：

- 硬超限（`total_tokens` 或 `tool_calls`）：返回错误码 `EVAL_BUDGET_EXCEEDED`，文案要求停止探索、基于已有证据输出最终答案。工具没有产生外部副作用。
- 软阈值（`token_reserve`、`wall_time_reserve`、`tool_reserve`）：返回错误码 `EVAL_BUDGET_RESERVE`，文案要求进入最后收尾阶段。
- 允许执行时原子占用一次调用额度，返回递增后的 attempt。

用户停止的优先级高于预算门禁；PlanMode deny 在预算占用之后检查。

## 收尾权

`claimFinalization(owner, currentStep)` 让每个 Agent 最多领取一次收尾权：

- 没有触发原因时返回 null。
- 原因可能是 `hard_*`、`token_reserve`、`tool_reserve`、`wall_time_reserve` 或 `step_reserve`。
- owner 用 identity 语义保存，避免对象相等性误判；null owner 退化为预算实例本身。
- 首次领取时记录 `tokensAtFinalization`。
- `completeFinalization(owner, succeeded)` 收口结果；只有所有领取者都成功，`isFinalizationSucceeded()` 才为 true。

`BaseAgent` 预留最后一步调用 `finalizeAfterBudget(reason)`。测试验证 `maxSteps=3` 时只跑 2 个普通 step，第三步用于最终答案；没有覆写 finalization 的 Agent 也会正常结束，不会伪造失败答案。

## 共享与继承

`AgentContext.forkForParallelTask` 继承同一个 `RunBudget` 实例和 tool access policy。测试断言 parent 与 child 的 budget 是同一对象，因此并发 fork 不会各自获得一份独立预算。

## 快照字段

`snapshot()` 暴露 softLimitPercent、softTokenLimit、softToolCallLimit、softWallMs、totalTokens、toolCalls、wallMs、finalizationTriggered、finalizationCount、finalizationReason、finalizationSucceeded、tokensAtFinalization 和 exceeded，便于评测 trace 与排障。

## 关键不变量

- 工具额度在执行前占用，硬超限不能产生副作用。
- 主 Agent、子 Agent、并发 fork 共享同一预算。
- 最后一步 / 软阈值必须留给最终答案。
- 每个 Agent 只领取一次收尾权。
- 没有挂载预算时行为不变。

## 修改检查清单

- 是否改变软阈值比例或计算方式？
- 是否改变错误码和用户文案？
- 是否改变收尾权的 identity 语义？
- 是否改变并行 fork 的继承？
- 是否同步 `RunBudgetFinalizationTest`？

## 相关文档

- `docs/architecture/runtime/re-act-loop.md`
- `docs/architecture/evaluation-gates-and-benchmarks.md`
- `docs/reference/ab-experiment-cell-contract.md`
