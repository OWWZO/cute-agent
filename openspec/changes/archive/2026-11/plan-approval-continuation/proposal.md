## Why

ExitPlanMode 计划审批仍用进程内 `CompletableFuture` 阻塞同一 Run，刷新/重启会丢 pending，且与 AskUserQuestion 的 continuation HITL 不一致。AskUser 已验证「DB 断点 + WAITING_INPUT + resume SSE Run B」模式，应把计划审批对齐到同一交互与后台逻辑。

## What Changes

- ExitPlanMode 改为 throw yield 信号，结束 Run A，不再 `awaitDecision`
- 新增 `ai_agent_plan_approval` 表持久化 pending / decision / resume 上下文（affiliate HITL，非第二套 ledger）
- `approve` / `reject` 只 CAS 写决策并返回 `resumeRequestId`；新增 `/plan-approval/resume` SSE 派发 Run B
- 前端审批后 dispatch resume SSE；刷新可恢复 pending / 自动 resume
- 会话存在 open plan approval 时拒绝新 query（与 AskUser 同级）
- 废弃 `PendingPlanApprovalRegistry` Future 阻塞路径

## Capabilities

### New Capabilities
- `plan-approval-continuation`: ExitPlanMode 计划审批的 continuation HITL（yield、落库、决策、resume、前端续跑）

### Modified Capabilities
- （无独立既有 capability 需 delta；行为变更集中在新 capability）

## Impact

- Backend: `ExitPlanModeTool`、planmode 包、ToolExecutionPipeline / RunReactLoopNode、case `PlanApproval*`、trigger `AgentPlanApprovalController`、schema.sql / migration
- Frontend: `planApproval.ts`、`PlanApprovalCard`、`PlanComposerBar`、`useConversationStream`、restore 引导
- Persistence: 新增 `ai_agent_plan_approval`；ledger 仅复用 `WAITING_INPUT`
- 不改 `PlanningTool`、不问卷化审批、不引入第二套 transcript/ledger
