---
title: 工具批次并发、取消与让出独占契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: domain agent runtime tool execution
source_zread:
supersedes:
superseded_by:
---

# 工具批次并发、取消与让出独占契约

## 结论

`ToolBatchRunner` 只负责“等一批工具结束”：选择线程池、按间隔检查取消、处理超时并取消同批 future；`ToolExecutionPipeline` 负责单工具结果语义，并要求让出类工具独占整轮。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolBatchRunner.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolBatchRunnerTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipelineYieldBatchTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipelineCancellationTest.java`
- 已知漂移：
  - `docs/architecture/runtime/re-act-loop.md` 只写工具管线总览，本文补齐批次调度细节。

## 线程池选择

- `AgentDispatchTool` 使用 `CuteRuntimeDependencies.requireTaskExecutor()`。
- 其他工具使用 `CuteRuntimeDependencies.requireToolExecutor()`。
- 没有 runtime dependencies 时回退到 `Runnable::run`，保证单元测试和早期装配仍可执行。

## 默认超时与长运行豁免

- 默认批次超时是 600 秒，实际值可由 `resolveToolBatchTimeoutSeconds()` 覆盖。
- 批次里只要包含 `AgentDispatchTool`，就把超时设为 0，也就是无限等待。子 Agent 可能运行数小时，不能套用父工具批次超时。
- `await()` 每 100 毫秒检查一次取消信号和截止时间。
- 取消、超时、中断、`all.get()` 抛异常时，都会 `cancelAll(executionFutures)`，终止同批未完成工具。

## 结果写入与让出信号

每个工具 future 的 `handle()` 负责写回单工具 outcome。`ToolBatchRunner` 不判断工具成功失败，只负责等待和取消。

如果任一工具抛出：

- `UserInputRequiredException`
- `DesktopControlRequiredException`
- `PlanApprovalRequiredException`

`ToolExecutionPipeline` 用 `AtomicReference` 保存第一个让出信号；批次等待完成后统一抛出，由节点层进入对应 yield service。

## 让出工具独占

让出类工具必须是一轮里的唯一 tool call：

- `AskUserQuestion`、`RequestDesktopControl`、Plan 审批相关工具不能和其他工具并行。
- 混批时直接返回拒绝结果，例如“RequestDesktopControl 必须是本轮唯一 tool call，不能与其他工具并行”。
- 原因是模型会把用户答复和其他工具结果混在一起，破坏 HITL 卡片与恢复语义。

## 取消终态

用户停止本轮时：

- 未执行的工具补齐 `running` 事件，再写 `cancelled` 终态，前端才能把后续终态挂到同一张卡片上。
- 取消异常通过 `ToolBatchRunner.isCancellation()` 识别，避免把用户停止误报为工具失败。

## 关键不变量

- 等待与结果判定分离。
- 子 Agent 派发批次豁免默认超时。
- 取消优先，且必须取消同批 future。
- join 失败也要终止兄弟工具，避免后台悬挂。
- 让出类工具混批必须拒绝，不进入执行。

## 变更记录

- 2026-11-29：根据第 31 轮只读审计新增。
