## 1. Persistence and list filter

- [x] 1.1 Add `session_kind` (default `conversation`) to `ai_agent_dialogue_session` in `schema.sql` and `db/migrations/`
- [x] 1.2 Add `ai_agent_delegation` (ids, mode, detached, cascade, status, summary, CAS columns) to `schema.sql` and migration
- [x] 1.3 Add PO / DAO / Mapper XML / domain port + infra impl with create/idempotent-by-parent-toolCallId / CAS settle / list-by-parent-session
- [x] 1.4 Filter conversation list queries to `session_kind='conversation'` so hidden children never appear in the sidebar

## 2. Child session and occupancy

- [x] 2.1 Extend session create/ownership to accept `session_kind` and bind child sessions to the parent visitor
- [x] 2.2 Change `SubAgentContextFactory` to new `sessionId` / `requestId` / `AgentRunState` / recorder; isolate working memory; do not share parent run state
- [x] 2.3 Call `ExecutionLedgerRunSupport.initializeRun` for the child so LLM/tool rows use the child `run_id`
- [x] 2.4 Change `ActiveAgentRunRegistry.begin` so child runs occupy only `bySessionId(child)` and never `byVisitorId`

## 3. Dispatch and parent envelopes

- [x] 3.1 Rewrite `AgentDispatchTool` / `SubAgentRunner` to create delegation + hidden session, emit parent `subagent_start`, then run child
- [x] 3.2 Foreground: wait for child terminal, CAS settle, emit `subagent_end`, return summary-only parent observation
- [x] 3.3 Background: return handle immediately (`detached=true`, `cascadeOnParentStop=false`); child continues after parent result
- [x] 3.4 Stop: parent stop cascades foreground only; add `POST /api/agent/delegation/{id}/stop` for explicit child stop

## 4. SSE isolation

- [x] 4.1 Give the child its own `AgentResponseProjectionStream` + `SessionEventClock` registered under `childSessionId`
- [x] 4.2 Stop `SubAgentPrinter` from forwarding frames to the parent printer; parent GET MUST NOT see child `tool_call` / nested `result` / `subagent_progress`
- [x] 4.3 Parent `stream_settle` after root result even if background delegations are running (remove `hasRunning` hold on parent SSE)
- [x] 4.4 Reuse `GET /api/agent/session/{childSessionId}/stream` for child observe (`lastEventSeq` / `Last-Event-ID`)

## 5. Delegation HTTP

- [x] 5.1 Add `GET /api/agent/session/{parentSessionId}/delegations` (visitor-owned; include childSessionId, requestId, mode, status, summary)
- [x] 5.2 Add `GET /api/agent/delegation/{id}` that authorizes via parent session visitor and can reuse child session history
- [x] 5.3 Deny other visitors on parent delegations and on child session GET/history

## 6. Frontend summary card, dock, detail

- [x] 6.1 Render parent `subagent_start` / `subagent_end` as one in-place summary card; do not nest child tools from the parent stream
- [x] 6.2 Switch `BackgroundTasksDock` to delegations API; dedupe by `delegationId`; exclude foreground
- [x] 6.3 Load `AgentDetailPanel` from child session history; if running, attach child GET stream
- [x] 6.4 Remove parent-stream `parentToolUseId` / `reqId` multiplexing that copies child frames onto a new turn

## 7. History replay

- [x] 7.1 Change `ReplayProjector` / parent history to restore summary cards only (no child LLM/tool rows in parent run)
- [x] 7.2 Serve child process via `GET /api/agent/conversation/sessions/{childSessionId}`
- [x] 7.3 After refresh, parent timeline shows the summary card; child tools appear only after opening detail

## 8. Verify

- [x] 8.1 Java: parent observer never receives child `tool_call`; parent settles while background child stream continues; visitor second POST accepted; list hides child sessions; stop cascade vs detached
- [x] 8.2 UI vitest: one summary card; dock one row across a second parent turn; detail does not need `tool.children`
- [x] 8.3 Rewrite obsolete `parentToolUseId` nested-frame tests to the new contract (no dual protocol)
- [x] 8.4 `mvn test -pl Reactor-agent-domain,Reactor-agent-app` focused classes + `npx vitest run` for ChatView/stream/dock tests
