---
title: PlanSolve 执行树与编排契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: case execute strategy + planexecute domain
source_zread:
supersedes:
superseded_by:
---

# PlanSolve 执行树与编排契约

## 结论

PlanSolve 是与 ReAct 并列的顶层执行路径。应用层统一生命周期在 `AgentExecuteStrategy`，领域层执行树是 `Prepare → Run → Close`，主 Agent 以“协调者”身份拆任务、派 Worker、验收并给出终答。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/execute/AgentExecuteStrategy.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/planexecute/step/factory/DefaultPlanSolveAgentExecuteStrategyFactory.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/planexecute/step/RunReactLoopNode.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/planexecute/step/PrepareAgentContextNode.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/PlanSolvePrompt.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/PlanSolveStep2ReactPathTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/PlanSolveExecutionLedgerIntegrationTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/PlanSolvePromptOrchestrationTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/execute/PrepareAgentContextAssemblyTest.java`
- 已知漂移：
  - 旧文档里的 `PlanSolveAgentExecuteStrategy`、`ReactAgentExecuteStrategy` 已不存在，当前统一入口是 `AgentExecuteStrategy`。

## 应用层统一生命周期

`AgentExecuteStrategy` 同时承接 ReAct 与 PlanSolve：

- 根据 `agentType` 选链路。`PLAN_SOLVE` 选 `DefaultPlanSolveAgentExecuteStrategyFactory`，其他类型回退 ReAct 工厂。
- PlanSolve 的失败码是 `PLAN_SOLVE_EXECUTE_ERROR`，ReAct 是 `REACT_EXECUTE_ERROR`。
- 先执行 `WorkingMemoryHydration.enrich()`，再注册活动 run 并绑定 stream。
- 用 `AtomicReference<Supplier<AgentContext>>` 保留执行树已装配的上下文，保证异常路径也能写 ledger 终态。
- 用户取消优先于系统失败：`isRunCancelled()` 为真时写 `STOPPED` + `USER_STOP`。
- 系统失败写 `FAILED`，并通过 `ChannelTerminalPushService.pushFailure()` 推送失败原因。

## PlanSolve 执行树

`DefaultPlanSolveAgentExecuteStrategyFactory` 暴露 `Prepare → Run → Close` 节点树：

- `PrepareAgentContextNode`：装配 `AgentContext` 与执行器。
- `RunReactLoopNode`：执行主 Agent 循环；捕获 `UserInputRequiredException`、`DesktopControlRequiredException`、`PlanApprovalRequiredException` 后走对应让出服务。
- `CloseTurnNode` / `ReactTurnCloseSupport`：成功收口、失败收口与状态保存。

`DynamicContext` 与 React 同构，但 wrench 要求节点绑定各自泛型，因此两条链路保留各自的 DynamicContext 类。

## 主 Agent 编排提示词

`PlanSolvePrompt` 定义协调者底座：

- 标记：`PLAN_SOLVE_ORCHESTRATION_V8`，执行阶段标记 `PLAN_SOLVE_EXECUTION_V2`。
- 不与 `AgentPrompt.REACT_SYSTEM_PROMPT` 叠用；Plan Mode 细节由 `PlanModePromptInjector` 注入。
- 自己做轻量工作：事实澄清、少量检索、少量文件读取、短答和进度汇报。
- 派 Worker：多个独立主题、长时间检索、复杂数据分析、隔离上下文的并行支线、正式文档或代码交付。
- 编排工具：`Agent` 启动新 Worker，`SendMessage` 指导或唤醒直接子 Agent，`AgentList` 只读查询直接子 Agent，`TaskStop` 停止指定子 Agent，显式 `recursive=true` 才递归。
- Worker 完成结果自动回传，不要轮询；禁止用 `workspace_list` 等 Worker 结束。
- Worker prompt 必须自包含目标、范围、已有路径、交付格式和完成定义。

## Plan Mode 与续跑

- 会话第一次 PlanExecute 请求可能自动进入 plan mode；写 `.cute/plan.md`，通过 `ExitPlanMode` 等用户批准。
- 用户可通过前端“计划”强制本轮进入 plan mode。
- 续跑场景已经完成批准时，`ensureApprovedExecution()` 注入执行阶段提示词，避免继续携带“等待批准”约束。
- 简单追问、小改动、查看已有结果不应进入 plan mode。

## 关键不变量

- ReAct 与 PlanSolve 共用应用层生命周期，只在选树和失败码上不同。
- 取消优先于失败；取消写 `STOPPED`，失败写 `FAILED`。
- HITL 异常是让出，不进入成功 Close。
- Worker 结果是内部信号，不是对话参与者；主 Agent 不能感谢或直接回复 Worker。
- 共享工作区是跨 Agent 记忆；下一棒 prompt 必须写真实路径。

## 变更记录

- 2026-11-29：根据第 31 轮只读审计新增。
