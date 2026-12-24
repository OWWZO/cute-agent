## ADDED Requirements

### Requirement: Executor behavior is observable by mode and workload
The system SHALL expose or log executor mode, configured capacity, running tasks, admission rejections, permit wait time, task duration, and cancellation counts for each named Agent executor.

#### Scenario: Application starts with platform mode
- **WHEN** the application starts with virtual threads disabled
- **THEN** startup observability identifies each named executor as platform mode with its effective capacity and rejection policy

#### Scenario: Application starts with virtual mode
- **WHEN** the application starts with a virtual-thread executor enabled
- **THEN** startup observability identifies the virtual mode and its maximum in-flight limit for each enabled executor

#### Scenario: Executor reaches capacity
- **WHEN** an executor rejects or delays admission because its limit is reached
- **THEN** the event records executor name, workload scene, request ID when available, and the capacity-related outcome

### Requirement: Downstream capacity is part of throughput acceptance
Throughput validation SHALL observe Hikari pool active/idle/pending/timeout values and remote HTTP connection, running-call, queued-call, per-host, timeout, and rate-limit outcomes for the exercised downstreams.

#### Scenario: Database-bound load runs
- **WHEN** a JDBC or MyBatis workload is included in a throughput test
- **THEN** the result reports database pool saturation and demonstrates that virtual-thread concurrency does not create unbounded connection wait or timeout growth

#### Scenario: Remote model or tool load runs
- **WHEN** LLM, MCP, or remote HTTP workloads are included in a throughput test
- **THEN** the result reports connection reuse, in-flight calls, queueing, timeout, connection failure, and provider rate-limit outcomes

### Requirement: Java 17 and Java 21 modes have comparable acceptance evidence
The team SHALL run a repeatable baseline and candidate comparison using the same request mix, downstream limits, warm-up period, steady-state duration, and observation set.

#### Scenario: Baseline is captured
- **WHEN** the platform-thread Java 17 or Java 21 baseline is executed
- **THEN** the test records throughput, p50/p95/p99 latency, errors, rejections, CPU, heap/GC, thread counts, database saturation, and HTTP/downstream outcomes

#### Scenario: Virtual-thread candidate is evaluated
- **WHEN** the same workload is executed with bounded virtual-thread executors
- **THEN** the result is compared against the baseline and is accepted only when latency/error/resource and downstream limits remain within the agreed thresholds

#### Scenario: Virtual-thread pinning is investigated
- **WHEN** a candidate run is collected with Java Flight Recorder
- **THEN** the evidence includes virtual-thread pinning and blocking events sufficient to identify synchronized, native, or CPU-heavy causes before increasing concurrency

### Requirement: Virtual-thread rollout is reversible
The activation flag SHALL support staged enablement by environment and MUST provide a fast rollback to the platform executor fallback.

#### Scenario: Canary detects a regression
- **WHEN** a canary observes higher latency, downstream rate limiting, context loss, or excessive virtual-thread pinning
- **THEN** operators can disable virtual-thread mode and subsequent requests use the platform fallback without code rollback

#### Scenario: Rollout succeeds
- **WHEN** the candidate passes functional, load, and downstream-capacity acceptance
- **THEN** the enabled executor set and effective concurrency limits are documented for the deployment environment
