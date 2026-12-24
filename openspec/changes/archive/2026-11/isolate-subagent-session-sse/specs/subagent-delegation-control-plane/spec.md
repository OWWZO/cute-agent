## ADDED Requirements

### Requirement: Child agent runs in a hidden independent session

The system SHALL create a distinct `ai_agent_dialogue_session` for every dispatched sub-agent. The child session MUST use a new `sessionId`, MUST bind the same `visitor_id` as the parent, and MUST set `session_kind` to `subagent` (foreground) or `background` (run_in_background). The child session MUST NOT appear in the visitor conversation list.

#### Scenario: Foreground dispatch creates a hidden session
- **WHEN** the parent model invokes Agent without `run_in_background`
- **THEN** the system creates a `session_kind=subagent` session, a new child `requestId`, and a new ledger run, and the conversation list API still returns only `session_kind=conversation` rows

#### Scenario: Background dispatch creates a hidden session
- **WHEN** the parent model invokes Agent with `run_in_background=true`
- **THEN** the system creates a `session_kind=background` session and independent child run, and the parent visitor conversation list does not include that session

### Requirement: Delegation is the parent-child control plane

The system SHALL persist parent/child lineage in `ai_agent_delegation` as a control-plane adjunct to the Execution Ledger, not as a second dialogue transcript. Each row MUST record `delegationId`, parent session/run/toolCallId, child session/request/run ids, mode, detached, cascade-on-parent-stop, status, and summary fields. Working memory and context assembly MUST NOT hydrate the child from the parent conversation via `parent_session_id`.

#### Scenario: Lineage stored only on the control plane
- **WHEN** a child session is created
- **THEN** `ai_agent_delegation` contains the parent and child identifiers, and the child working-memory scope is isolated so parent turns are not injected as child history

#### Scenario: Duplicate dispatch is idempotent
- **WHEN** the same parent toolCallId is dispatched again
- **THEN** the system MUST reuse the existing delegation row and MUST NOT create a second child session

### Requirement: Foreground waits for summary; background returns a handle

Foreground delegation MUST block the parent tool until the child reaches a terminal status, then return only a compact summary to the parent model. Background delegation MUST return a handle (`delegationId`, `childSessionId`, `taskId`) as soon as the child run is accepted, without waiting for the child result.

#### Scenario: Foreground tool observation is a summary
- **WHEN** a foreground child finishes successfully
- **THEN** the parent tool observation contains the child summary and identifiers, and MUST NOT contain the child's raw token/tool transcript

#### Scenario: Background tool returns immediately
- **WHEN** a background child is accepted
- **THEN** the parent tool result is a running handle and the parent run MAY continue and finish while the child is still running

### Requirement: Child occupancy does not consume the visitor parent slot

The system SHALL enforce at most one active interactive parent run per visitor conversation session. A child run MUST occupy only its own child session slot and MUST NOT be registered in the visitor-level parent occupancy map.

#### Scenario: Second user message while background child runs
- **WHEN** the parent has emitted a root result and a background child is still running
- **THEN** a new parent POST for the same visitor MUST be accepted as a new conversation run

#### Scenario: Foreground child keeps the parent run occupied
- **WHEN** a foreground child is still running
- **THEN** the parent run remains the visitor's active occupancy and a new ordinary query for that conversation session is rejected or queued per existing parent-loop rules

### Requirement: Stop policy matches foreground vs detached background

Stopping the parent run MUST cascade to foreground children. Detached background children MUST continue unless the user stops that delegation explicitly. Child HITL tools MUST NOT be exposed on child agents.

#### Scenario: Parent stop cancels foreground child
- **WHEN** the user stops the parent request while a foreground child is running
- **THEN** the child run is cancelled and the delegation reaches a terminal stopped status

#### Scenario: Parent stop leaves detached background running
- **WHEN** the user stops the parent request while a detached background child is running
- **THEN** the child session/run continues and the delegation remains running

#### Scenario: Explicit delegation stop
- **WHEN** the owner visitor posts stop for a running delegation id
- **THEN** the child run is cancelled and the delegation CAS-settles to stopped
