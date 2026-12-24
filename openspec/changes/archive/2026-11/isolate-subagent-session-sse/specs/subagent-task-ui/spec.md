## ADDED Requirements

### Requirement: Parent timeline shows only a sub-agent summary card

The parent conversation UI MUST render a single summary card per delegation from `subagent_start` / `subagent_end` (name, mode, status, duration, summary). The parent timeline MUST NOT insert child tools, child tokens, or child progress as top-level or nested timeline items from the parent stream.

#### Scenario: Foreground card updates in place
- **WHEN** the parent stream emits `subagent_start` then `subagent_end`
- **THEN** the same parent turn shows one card that moves from running to terminal with the summary, without adding child tool rows

#### Scenario: Second user message does not duplicate the card
- **WHEN** the user sends a new message while a background delegation is running
- **THEN** the original turn keeps one summary card and the new turn MUST NOT grow a copy of that child

### Requirement: Background dock is control-plane backed

The background dock MUST list running/terminal background delegations from `GET /api/agent/session/{parentSessionId}/delegations`, not by scanning parent chat facts for `run_in_background`. The dock MUST globally dedupe by `delegationId`.

#### Scenario: Dock survives a new parent turn
- **WHEN** a background child is running and the user starts a new parent run
- **THEN** the dock still shows one row for that `delegationId` and the row remains clickable

#### Scenario: Dock ignores foreground children
- **WHEN** only a foreground child is running
- **THEN** the dock does not list it

### Requirement: Detail view loads the child session, not parent nested children

Opening a sub-agent card or dock row MUST load child history from `GET /api/agent/conversation/sessions/{childSessionId}`. If the delegation is running, the UI MAY attach `GET /api/agent/session/{childSessionId}/stream`. The detail view MUST NOT require `tool.children` on the parent chat item.

#### Scenario: Open running background task
- **WHEN** the user opens a running dock row
- **THEN** the panel shows child history plus live child frames from the child session stream

#### Scenario: Open completed task after refresh
- **WHEN** the user refreshes and opens a completed summary card
- **THEN** the panel reconstructs the child transcript from child session ledger replay without parent nested frames

### Requirement: Parent history replay restores summary cards only

Parent conversation history MUST replay `subagent_start` / `subagent_end` (or equivalent ledger-derived summary facts) and MUST NOT embed child LLM/tool invocations into the parent run replay. Child process recovery MUST use the child session history API.

#### Scenario: Refresh parent conversation
- **WHEN** the user reloads a parent session that had a sub-agent
- **THEN** the timeline shows the summary card with terminal status/summary, and child tools appear only after opening detail

### Requirement: Delegation APIs are visitor-owned

List, detail, and stop endpoints MUST authorize against the parent session's visitor. Hidden child sessions MUST be readable by that visitor through delegation/detail APIs and child session GET, but MUST remain absent from the sidebar session list.

#### Scenario: Owner can list children
- **WHEN** the owning visitor lists delegations for the parent session
- **THEN** the response includes childSessionId, childRequestId, mode, status, and summary for each delegation

#### Scenario: Other visitor is denied
- **WHEN** a different visitor requests the parent delegations or the child stream
- **THEN** the system denies access
