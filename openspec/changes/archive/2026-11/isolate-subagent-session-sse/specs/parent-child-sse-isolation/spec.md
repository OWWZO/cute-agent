## ADDED Requirements

### Requirement: Parent session stream carries only sub-agent lifecycle envelopes

The parent session GET stream MUST NOT emit child token, tool, progress, or nested result frames. For each delegation the parent stream MUST emit `subagent_start` when the child session/run is accepted, and MUST emit `subagent_end` only when the delegation terminal CAS succeeds. Both events MUST be self-contained (delegation id, child session/request ids, mode, status, and on end: summary, duration, error).

#### Scenario: Parent observer never sees child tool frames
- **WHEN** a child agent calls tools and streams tokens
- **THEN** a parent-session stream observer MUST receive `subagent_start` and later `subagent_end`, and MUST NOT receive child `tool_call`, child `result`, or `subagent_progress`

#### Scenario: Only the CAS winner writes subagent_end
- **WHEN** child completion and an explicit stop race
- **THEN** exactly one `subagent_end` is published on the parent stream for that `delegationId`

### Requirement: Child frames publish only on the child session stream

Child printer output MUST go to a projection registered under the child `sessionId`. Clients MUST observe child live frames via `GET /api/agent/session/{childSessionId}/stream` using the existing lastEventSeq / Last-Event-ID contract. Child `event_seq` MUST be monotonic per child session and MUST NOT share the parent session clock.

#### Scenario: Child observe is a separate GET
- **WHEN** a client opens the child session stream after `subagent_start`
- **THEN** it receives the child's own sequenced frames and can resume from `lastEventSeq` without posting a new child run

#### Scenario: Child result does not finish the parent stream
- **WHEN** the child emits its final result
- **THEN** the child stream may settle, and the parent stream finished flag MUST remain independent of that child result

### Requirement: Parent stream settles without waiting on background children

After the parent root result, the parent projection MUST emit `stream_settle` even if background delegations are still running. The system MUST NOT keep the parent SSE open solely because `SessionBackgroundTaskHub` has running tasks.

#### Scenario: Parent settle while background child continues
- **WHEN** the parent has produced a root result and a background child is still running
- **THEN** the parent session stream settles, parent occupancy is released, and the child session stream continues

### Requirement: SubAgentPrinter must not forward to the parent printer

Child events MUST NOT be wrapped onto the parent `AgentSessionPrinter`. Nesting metadata (`parentToolUseId`, `subAgentId`) MAY exist on the delegation record and on `subagent_start`, but MUST NOT be used to multiplex child execution frames onto the parent GET stream.

#### Scenario: No nested parentToolUseId child frames on parent GET
- **WHEN** a foreground or background child runs
- **THEN** parent GET frames with `packageType` of child execution (`tool_call`, `tool_result`, `llm_reasoning`, `subagent_progress`, nested `result`) are absent
