## ADDED Requirements

### Requirement: Cross-turn session context SHALL hydrate into working Memory messages
When a new request for the same `sessionId` enters the React or PlanSolve main path, the system MUST load recoverable cross-turn history as an ordered `List<Message>` and consume it through working `Memory`. The system MUST NOT inject the full history dialogue text into the system prompt as the default path.

#### Scenario: Hydrate prior-turn messages into Memory before LLM calls
- **WHEN** a request with a valid `sessionId` enters React or PlanSolve and recoverable history exists
- **THEN** the system MUST rebuild history into an ordered `Message` list
- **THEN** the system MUST preload those messages into this turn's `Memory` before the first LLM call
- **THEN** the system prompt MUST NOT carry the full history dialogue body as the default injection path

#### Scenario: Empty session produces empty hydration
- **WHEN** the request has no valid `sessionId`, or the session has no history
- **THEN** the system MUST return an empty hydration message list
- **THEN** this turn's `Memory` MUST contain only this turn's new messages
- **THEN** the system MUST NOT perform meaningless history loads

### Requirement: Hydrated messages SHALL follow chat-role semantics compatible with working Memory
Messages hydrated into `Memory` MUST use the same role semantics as working memory (`USER` / `ASSISTANT` / `TOOL`) so `ask` / `askTool` continue to use `getMemory().getMessages()` as dialogue context.

#### Scenario: Prior user query becomes USER message
- **WHEN** a historical run contains user `query_text`
- **THEN** the corresponding message MUST enter working memory with `RoleType.USER`

#### Scenario: Prior assistant thought and tool outcomes become ASSISTANT/TOOL messages
- **WHEN** a historical run contains LLM responses and tool outcomes
- **THEN** assistant thoughts/outputs MUST enter working memory as `ASSISTANT` (with `toolCalls` when safely reconstructable)
- **THEN** tool observations MUST enter as `TOOL` (with `toolCallId` linkage), OR when tool-call protocol cannot be safely reconstructed, the system MUST use a stable, explicit, testable ASSISTANT/USER summary fallback

### Requirement: Session working memory message rows SHALL be persisted for next-turn load
After a run finishes successfully, the system MUST persist a MySQL **row-oriented** projection of hydratable working-memory messages (turn header + message rows). When rows are missing or invalid, the system MUST fall back to rebuilding from the Execution Ledger.

#### Scenario: Persist self-contained message rows after successful run finish
- **WHEN** a dialogue run completes with success status
- **THEN** the system MUST write a working-memory turn for that request/run
- **THEN** the system MUST batch-insert ordered self-contained message rows (`seq_no`, `role`, `content`, optional tool fields, `visibility`) sufficient for next-turn hydration without joining ledger rows
- **THEN** message rows MUST NOT require per-row source foreign keys to llm/tool invocation tables for the hydration path

#### Scenario: Persist through last complete tool pair on failed or stopped run
- **WHEN** a dialogue run ends as FAILED or STOPPED and at least one complete tool pair exists
- **THEN** the system MUST persist a working-memory turn projected only through the last complete tool pair
- **THEN** the system MUST NOT persist half-open assistant/tool states beyond that complete pair

#### Scenario: Prefer message rows for hydration
- **WHEN** the next request needs working-memory hydration and ready working-memory rows exist for the `sessionId`
- **THEN** the system MUST load those rows and hydrate directly without joining ledger tables

#### Scenario: Empty window when no ready rows (phase-1)
- **WHEN** the next request needs working-memory hydration and the session has no usable READY working-memory rows
- **THEN** the system MUST return an empty hydration window
- **THEN** phase-1 MUST NOT perform ledger rebuild/backfill for that miss path

### Requirement: Hydration MUST exclude current request and respect token budget
Working-memory hydration MUST exclude the run for the current `requestId` and MUST truncate older history when the configured token/message budget is exceeded.

#### Scenario: Exclude current request run from hydration source
- **WHEN** the current request carries a `requestId` and a matching run already exists in the ledger
- **THEN** the hydration result MUST NOT include messages from that current run

#### Scenario: Truncate oldest turns when over budget
- **WHEN** recoverable history exceeds the configured working-memory budget
- **THEN** the system MUST drop older working-memory turns first to fit the budget
- **THEN** the system MUST keep the newest complete turns' hydratable messages until the budget is exhausted

### Requirement: React and PlanSolve strategies SHALL hydrate working memory before execution
React and PlanSolve execute strategies MUST complete working-memory hydration orchestration before entering later reasoning nodes. They MUST NOT rely on `historyDialogue` system-prompt injection as the default cross-turn context path.

#### Scenario: React strategy hydrates working memory
- **WHEN** a request enters `ReactAgentExecuteStrategy`
- **THEN** the strategy MUST first obtain a hydratable historical `Message` list (or equivalent hydration command)
- **THEN** subsequent Agent initialization MUST load those messages into `Memory`

#### Scenario: PlanSolve strategy hydrates working memory
- **WHEN** a request enters `PlanSolveAgentExecuteStrategy`
- **THEN** the strategy MUST first obtain a hydratable historical `Message` list (or equivalent hydration command)
- **THEN** subsequent Agent initialization MUST load those messages into `Memory`

#### Scenario: Planner and Executor share the same historical message prefix
- **WHEN** PlanSolve creates both PlanningAgent and ExecutorAgent for the same request
- **THEN** both agents MUST preload the same ordered historical `hydrationMessages` prefix
- **THEN** the system MUST NOT apply role-based deletion/slicing of historical TOOL/USER/ASSISTANT rows for phase-1
- **THEN** role differences MUST be expressed via stable system instructions (and current-turn task framing), not divergent history windows

### Requirement: Cross-turn LLM inputs SHALL be prompt-cache friendly
For the same `sessionId` and the same agent role view, consecutive requests MUST keep a stable request prefix so provider prompt caches can hit. Cross-turn history MUST be append-only messages; the system prompt MUST NOT carry full history text as the default path.

#### Scenario: Stable historical message prefix across consecutive turns
- **WHEN** two consecutive requests share the same `sessionId` and no oldest-turn truncation occurs between them
- **THEN** the historical messages hydrated into `Memory` for the later request MUST be an exact prefix-preserving continuation of the earlier request's historical messages
- **THEN** the system MUST only append new turn messages after that stable prefix

#### Scenario: System prompt excludes full history and avoids per-request query injection
- **WHEN** a React or PlanSolve request prepares LLM system instructions under default hydrate mode
- **THEN** the system prompt MUST NOT contain the full cross-turn history dialogue body
- **THEN** the current user `query` MUST be carried as a USER message (or equivalent non-system channel), not by rewriting the system prompt with the query on every request

#### Scenario: Persisted history content is not reformatted on reload
- **WHEN** working-memory message rows are loaded for hydration
- **THEN** message `content` and tool fields MUST be restored as stored without secondary pretty-print/reformat that would change bytes of prior turns
