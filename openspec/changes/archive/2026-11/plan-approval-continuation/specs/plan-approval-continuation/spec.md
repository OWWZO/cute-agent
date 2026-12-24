## ADDED Requirements

### Requirement: ExitPlanMode yields instead of blocking
The system SHALL end Run A when ExitPlanMode is invoked with a non-empty plan, by throwing a plan-approval yield signal, persisting pending approval state, marking the tool invocation and dialogue run as `WAITING_INPUT`, and emitting an SSE `plan_approval` card after commit. The tool thread MUST NOT block on an in-process Future.

#### Scenario: Successful yield
- **WHEN** the main agent calls ExitPlanMode as the sole tool call with a valid plan body
- **THEN** the system persists a PENDING plan approval, finishes the run as WAITING_INPUT, sends `plan_approval` after commit, and the original SSE stream ends without holding a worker thread

#### Scenario: Empty plan rejected without yield
- **WHEN** ExitPlanMode is called with no plan content available from args, disk, or state
- **THEN** the tool returns a failure ToolResultPayload and does not create a pending approval

### Requirement: Decision API does not start Run B
The system SHALL accept approve/reject via HTTP, CAS-transition PENDING to RESUME_PENDING, store the decision (including optional edited plan and feedback), mint a `resumeRequestId`, and MUST NOT dispatch the continuation run from the decision endpoint.

#### Scenario: Approve returns resumeRequestId
- **WHEN** a visitor with ownership approves a PENDING approval
- **THEN** the response includes `accepted=true` and a non-blank `resumeRequestId` with status RESUME_PENDING

#### Scenario: Idempotent re-approve
- **WHEN** the same approval is already RESUME_PENDING/RESUMING/ANSWERED
- **THEN** the API returns accepted with the existing `resumeRequestId` and `idempotent=true`

### Requirement: Resume SSE continues as Run B
The system SHALL claim a RESUME_PENDING approval via resume SSE, hydrate working memory and plan-mode context, append an ExitPlanMode tool observation reflecting approve/reject, and dispatch a continuation AgentRequest with empty query.

#### Scenario: Approved continuation exits plan mode
- **WHEN** resume is claimed for an approved decision
- **THEN** Run B appends an approved ExitPlanMode observation and continues execution after exiting plan mode (as encoded in the observation / restored state)

#### Scenario: Rejected continuation stays in plan mode
- **WHEN** resume is claimed for a rejected decision
- **THEN** Run B appends a rejected observation and plan mode remains active for further revision

### Requirement: Pending survives refresh
The system SHALL expose pending/open plan approvals for a session so the UI can restore cards after refresh, and SHALL auto-allow resume when a decision already exists with `resumeRequestId`.

#### Scenario: List pending after refresh
- **WHEN** the client calls pending for a session that has an open plan approval
- **THEN** the response includes the approval payload with plan content and status suitable for rendering the approval card

### Requirement: Session gate while approval open
The system SHALL reject a new normal GPT query for a session that has an open plan approval (PENDING or RESUME_PENDING), analogous to open AskUserQuestion.

#### Scenario: Block new query
- **WHEN** a session has a PENDING plan approval and the user sends a new query
- **THEN** the system refuses the new query until the approval is decided and resumed, cancelled, or timed out

### Requirement: Frontend resume wiring
The frontend SHALL, after a successful approve/reject, dispatch a resume event and open the plan-approval resume SSE using the returned `resumeRequestId`, matching AskUserQuestion interaction semantics.

#### Scenario: Approve then continue streaming
- **WHEN** the user approves a plan in the UI
- **THEN** the client submits the decision API, receives `resumeRequestId`, opens resume SSE, and continues receiving agent stream events on that connection
