## MODIFIED Requirements

### Requirement: Session history dialogue SHALL be rebuilt from execution ledger facts
When a caller explicitly needs a compatibility/debug history text for a `sessionId`, the system MUST still be able to rebuild history text from the same session's Execution Ledger facts. That text MUST NOT be the default cross-turn injection path for React / PlanSolve main reasoning. The default cross-turn consumption form MUST be working-memory `Memory` messages (see `session-working-memory-hydration`).

#### Scenario: Build history dialogue from previous runs in the same session
- **WHEN** a caller explicitly requests building compatibility `historyDialogue` text and historical runs exist for the `sessionId`
- **THEN** the system MUST query historical `dialogue_run`, `llm_invocation`, `tool_invocation`, and `artifact` ledger rows for that `sessionId`
- **THEN** the system MUST be able to rebuild those facts into `historyDialogue` text

#### Scenario: Skip history rebuilding when session context is absent
- **WHEN** the request has no valid `sessionId`
- **THEN** the system MUST return empty `historyDialogue`
- **THEN** the system MUST NOT perform meaningless history ledger queries

### Requirement: React and PlanSolve strategies SHALL inject session history before execution
React and PlanSolve execute strategies MUST prepare same-session cross-turn context before entering later reasoning nodes. The default preparation path MUST be working-memory hydration (hydrate `Memory`), not writing `request.historyDialogue` for system-prompt injection.

#### Scenario: React strategy injects rebuilt session history
- **WHEN** a request enters `ReactAgentExecuteStrategy`
- **THEN** the strategy MUST first call the session memory service to prepare cross-turn context
- **THEN** the default path MUST provide the result as hydratable working-memory messages to later execution logic
- **THEN** the strategy MUST NOT default to writing the full history dialogue back to `request.historyDialogue` for system-prompt injection

#### Scenario: PlanSolve strategy injects rebuilt session history
- **WHEN** a request enters `PlanSolveAgentExecuteStrategy`
- **THEN** the strategy MUST first call the session memory service to prepare cross-turn context
- **THEN** the default path MUST provide the result as hydratable working-memory messages to later execution logic
- **THEN** the strategy MUST NOT default to writing the full history dialogue back to `request.historyDialogue` for system-prompt injection

## REMOVED Requirements

### Requirement: History memory SHALL be organized by LLM invocation cycles
**Reason**: Organization unit upgrades from "prompt text cycles" to "hydratable Message sequences"; cycle-anchor semantics move into `session-working-memory-hydration` projection rules.
**Migration**: Implementations may still use `llmInvocation` as rebuild anchors, but the output target MUST be `List<Message>` / working-memory snapshot rather than only `historyDialogue` text structure.

### Requirement: Current request run SHALL be excluded from session memory injection
**Reason**: Current-request exclusion is consolidated into `session-working-memory-hydration` budget/exclusion rules to avoid duplicate specs.
**Migration**: Use "Exclude current request run from hydration source" in the working-memory hydration capability as the single source of truth.
