## ADDED Requirements

### Requirement: Virtual-thread execution is disabled by default
The Agent virtual-thread execution mode SHALL be controlled by configuration and MUST default to disabled so existing platform-thread behavior remains the rollback path.

#### Scenario: Default configuration uses platform executors
- **WHEN** the application starts without enabling the virtual-thread execution flag
- **THEN** `dispatch`, `llm`, `task`, and `tool` use the existing bounded platform executor implementation and preserve configured rejection behavior

#### Scenario: Runtime configuration enables virtual executors
- **WHEN** an environment explicitly enables virtual-thread execution
- **THEN** only the executors covered by the migration configuration use virtual threads, and the application records the active mode at startup

### Requirement: Virtual-thread executors enforce explicit concurrency bounds
Each virtual-thread Agent executor SHALL enforce a configured maximum number of simultaneously running tasks and MUST reject work when its admission limit is exhausted.

#### Scenario: Admission limit is reached
- **WHEN** submissions exceed an executor's configured maximum in-flight task count
- **THEN** the excess submission is rejected without creating an unbounded queue or unbounded downstream call fan-out

#### Scenario: A task completes
- **WHEN** an admitted task completes, fails, or is cancelled
- **THEN** its concurrency permit is released exactly once and a later task can be admitted

#### Scenario: Agent submission is rejected
- **WHEN** a virtual executor rejects a task submitted through `AgentExecutorSupport`
- **THEN** the caller receives the existing Agent busy/error semantics instead of an uncaught executor-specific failure

### Requirement: Executor consumers depend on the Executor abstraction
Agent domain, case, and trigger code SHALL consume named Agent executors as `Executor` abstractions, while app-level configuration MAY select platform or virtual implementations.

#### Scenario: Implementation mode changes
- **WHEN** the same Agent request is run with platform and virtual executor modes
- **THEN** dispatch, LLM, tool result, timeout, cancellation, and SSE projection behavior remains contract-compatible

#### Scenario: Legacy concrete executor reference is encountered
- **WHEN** a production code path still requires `ThreadPoolTaskExecutor` or `ThreadPoolExecutor`
- **THEN** the migration keeps an explicit compatibility adapter or defers that executor's virtual-thread switch until the concrete dependency is removed

### Requirement: Work is assigned by blocking profile
The system SHALL use virtual threads for bounded blocking I/O work and SHALL keep CPU-intensive work and heartbeat scheduling on appropriate bounded platform executors.

#### Scenario: LLM and dispatch are migrated first
- **WHEN** the first migration stage is enabled
- **THEN** `llm` and `dispatch` can run on bounded virtual threads while sub-Agent, provider, and downstream concurrency limits remain enforced

#### Scenario: I/O tool and task work is migrated
- **WHEN** the second migration stage is enabled
- **THEN** blocking HTTP, MCP, file, and JDBC tool work can use bounded virtual threads without changing CPU executor assignments

#### Scenario: CPU-intensive work executes
- **WHEN** a PDF/OCR, compression, or other CPU-intensive operation runs
- **THEN** it uses a bounded platform executor and does not consume the I/O virtual-thread admission budget as its CPU scheduler

### Requirement: Execution context and cancellation survive executor boundaries
The system MUST preserve request identity, visitor identity, logging/observation context, Agent state, timeouts, and cancellation across platform-to-virtual and virtual-to-virtual task boundaries.

#### Scenario: Context crosses dispatch and LLM boundaries
- **WHEN** a request is dispatched to a virtual thread and performs an LLM call on another virtual thread
- **THEN** request ID, visitor ID, Agent run identity, and required observation fields remain associated with the same execution

#### Scenario: Timed-out tool batch is cancelled
- **WHEN** an Agent tool batch reaches its configured timeout
- **THEN** unfinished virtual tasks are cancelled, their permits are released, and the batch produces the existing failed/timeout outcome

#### Scenario: Application shuts down
- **WHEN** the Spring application context stops
- **THEN** virtual executors reject new work, stop accepting tasks, and release their resources without leaving non-daemon lifecycle blockers or orphaned permits
