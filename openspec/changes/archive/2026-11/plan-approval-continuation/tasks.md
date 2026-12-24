## 1. Persistence

- [x] 1.1 Add `ai_agent_plan_approval` to `schema.sql` and `migration_plan_approval.sql`
- [x] 1.2 Add PO / DAO / Mapper XML / `IPlanApprovalRepository` + infra impl with CAS decide/claim/cancel

## 2. Domain yield path

- [x] 2.1 Add `PlanApprovalRequiredException`, statuses, record, resume context, observation support
- [x] 2.2 Add `PlanApprovalYieldService` (mirror `UserQuestionYieldService`)
- [x] 2.3 Change `ExitPlanModeTool` to validate + throw yield (no Future await)
- [x] 2.4 Capture yield in `ToolExecutionPipeline` + both `RunReactLoopNode`s; enforce sole tool call
- [x] 2.5 Deprecate/bypass `PendingPlanApprovalRegistry` Future path; wire cancel via repository

## 3. Case / Trigger resume

- [x] 3.1 Rewrite `PlanApprovalApplicationService` for CAS decide + pending/cancel/hasOpen
- [x] 3.2 Add `PlanApprovalResumeApplicationService` (claim + Run B + observation append)
- [x] 3.3 Add `resumeApprovalId` on `AgentRequest`; hydrate in React/PlanSolve strategies
- [x] 3.4 Extend `AgentPlanApprovalController` with resume SSE; update approve/reject responses
- [x] 3.5 Gate new queries in `GptQueryApplicationService` when open plan approval exists

## 4. Frontend

- [x] 4.1 Update `planApproval.ts` with resume URL + dispatch event
- [x] 4.2 Wire `PlanApprovalCard` / `PlanComposerBar` to resume after decide
- [x] 4.3 Hook `useConversationStream` for plan-approval resume SSE
- [x] 4.4 Add restore helper and bootstrap pending/auto-resume

## 5. Verify

- [x] 5.1 Update/add domain tests for yield + observation; fix Future-based parity tests
- [x] 5.2 Compile domain/case/infra/trigger modules; run focused tests
