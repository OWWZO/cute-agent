## ADDED Requirements

### Requirement: AskUserQuestion yields without blocking a worker thread

The system SHALL treat AskUserQuestion as a cooperative yield: after validating arguments it MUST raise a dedicated yield signal, persist a checkpoint, mark the source run waiting for input, emit the question card, and release the worker thread. The system MUST NOT block on `Future.get` or equivalent while waiting for the user.

#### Scenario: Successful yield
- **WHEN** the model invokes AskUserQuestion as the sole tool call in a turn
- **THEN** the system persists the pending question and working-memory breakpoint, sets the dialogue run status to WAITING_INPUT, sends the ask_user_question card, and ends Run A without keeping an Agent worker thread blocked

#### Scenario: Ask mixed with other tools is rejected
- **WHEN** a tool batch contains AskUserQuestion together with any other tool call
- **THEN** the system MUST reject the batch before execution and MUST NOT enter WAITING_INPUT

### Requirement: Pending question is durable interaction state

The system SHALL store AskUserQuestion interaction state in `ai_agent_user_question` as an adjunct to the Execution Ledger, not as a second dialogue ledger. Resume context MUST include a lean PlanMode snapshot and agent identity needed to rebuild runtime, and MUST NOT serialize full AgentContext / tool collections / printers.

#### Scenario: Checkpoint fields
- **WHEN** a question is yielded
- **THEN** the stored row includes question payload, source run/request/tool call identifiers, PENDING status, expiry, and lean resume_context_json sufficient to restore PlanMode and re-armory the agent

### Requirement: Answer submission is idempotent via CAS

The system SHALL accept answers with a compare-and-swap update from PENDING to RESUME_PENDING that writes answers_json and resume_request_id. Duplicate submissions for an already transitioned question MUST return the existing resume_request_id and MUST NOT schedule a second run.

#### Scenario: First answer
- **WHEN** the owner visitor submits answers for a PENDING question
- **THEN** the row becomes RESUME_PENDING with answers and a resume_request_id, and no Run B is started by the answer API itself

#### Scenario: Duplicate answer
- **WHEN** the same question is answered again after RESUME_PENDING (or later)
- **THEN** the API returns the existing resume_request_id without creating another resume id or dispatching another run

### Requirement: Resume SSE claims and starts continuation run

The system SHALL start Run B only after a dedicated resume stream connects and successfully claims RESUME_PENDING → RESUMING. Run B MUST hydrate working memory, append a tool observation for the original toolCallId using the existing AskUserQuestion result serialization, restore lean PlanMode state, and continue from the next LLM call without re-sending the original user query. The system MUST NOT use `/run/follow` against the finished Run A, and MUST NOT rely on a scheduled compensation scanner to start Run B.

#### Scenario: Happy-path resume
- **WHEN** the client connects the resume SSE with a valid resume_request_id for a RESUME_PENDING question
- **THEN** the system claims RESUMING, dispatches Run B, and streams Run B events on that connection

#### Scenario: Tool protocol on resume
- **WHEN** Run B starts after answers are stored
- **THEN** the model-visible memory contains the prior assistant tool_call and a matching tool result observation for that toolCallId

### Requirement: Session gate while a question is open

While a session has any question in PENDING, RESUME_PENDING, or RESUMING, the system MUST reject ordinary new user queries for that session and MUST only allow answer, cancel, or resume operations.

#### Scenario: New query blocked
- **WHEN** a session has a PENDING AskUserQuestion and the user sends a normal chat query
- **THEN** the system rejects the query without starting a new run that would hydrate an unclosed tool call

### Requirement: Waiting-input is a first-class ledger status

The system SHALL define dialogue run status value 5 as WAITING_INPUT meaning “execution segment finished, awaiting external input”. WAITING_INPUT MUST NOT be counted as RUNNING or as a failed run in session statistics and history mapping.

#### Scenario: Status mapping
- **WHEN** a run yields for AskUserQuestion
- **THEN** its ledger status is WAITING_INPUT (5) and UI/history treat it as waiting for user input rather than failure
