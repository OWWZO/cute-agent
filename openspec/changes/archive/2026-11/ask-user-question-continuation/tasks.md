## 1. Schema and ledger status

- [x] 1.1 Add `STATUS_WAITING_INPUT = 5` to `ExecutionLedgerConstants` and update `schema.sql` dialogue_run/tool_invocation status comments
- [x] 1.2 Add `ai_agent_user_question` table to `schema.sql` plus a migration SQL under `Reactor-agent-app/src/main/resources/db/`
- [x] 1.3 Add PO / DAO / Mapper (or MyBatis-Plus) for `ai_agent_user_question` with CAS update methods

## 2. Yield path (Run A)

- [x] 2.1 Introduce `UserInputRequiredException` carrying questions + toolCallId (+ normalized payload)
- [x] 2.2 Change `AskUserQuestionTool` to validate and throw yield exception; remove `Future.get` await and SSE-from-tool
- [x] 2.3 Make `ToolExecutionPipeline` reject Ask mixed with other tools; propagate yield exception (do not convert to tool failure)
- [x] 2.4 Implement `UserQuestionYieldService`: transactional write question PENDING, `persistTurn`, mark run/tool WAITING_INPUT, lean PlanMode resume_context; send ask card after commit
- [x] 2.5 Wire yield capture in ReAct (and PlanSolve if same loop) close path; do not use `closeSuccessfulTurn`

## 3. Answer + resume (Run B)

- [x] 3.1 Rewrite `AskUserQuestionApplicationService.answer/cancel/listPending` to use DB (CAS answer → RESUME_PENDING, return resumeRequestId)
- [x] 3.2 Add resume SSE endpoint + application service: claim RESUME_PENDING→RESUMING, build continuation request (no original query), hydrate WM, append tool observation, restore PlanMode, dispatch Run B
- [x] 3.3 Add session gate: reject ordinary new query when session has PENDING|RESUME_PENDING|RESUMING question
- [x] 3.4 Keep `PendingUserQuestionRegistry` only if still needed for cancel-by-request during RUNNING; otherwise deprecate in-memory await path

## 4. Frontend and status mapping

- [x] 4.1 Update `askUserApi` + `AskUserQuestionCard` to connect resume SSE after successful answer using `resumeRequestId`
- [x] 4.2 Map WAITING_INPUT in UI/history/session stats so it is not shown as failed/running incorrectly

## 5. Verification

- [x] 5.1 Unit/integration tests: yield persist, answer CAS idempotency, resume claim single-flight, session gate, tool observation on hydrate
- [x] 5.2 Compile/test affected Maven modules; smoke that Ask no longer blocks a worker thread
