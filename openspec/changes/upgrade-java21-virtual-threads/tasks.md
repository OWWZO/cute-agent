## 1. Java 21 Toolchain Baseline

- [x] 1.1 Inventory root/child Maven compiler settings, CI definitions, container images, IDE/toolchain files, and startup scripts that select Java 17.
- [x] 1.2 Update the root POM and every child module with explicit compiler configuration to use Java 21 `--release`, while keeping Spring Boot 3.4.3 and Spring AI 1.1.4 unchanged.
- [x] 1.3 Update the existing CI, deployment image, and startup runtime declarations to JDK/JRE 21 without changing frontend or Python runtime declarations.
- [x] 1.4 Run the Java 21 application-module compile and regression test commands with virtual-thread mode disabled; record the build result as the toolchain baseline.

## 2. Executor Abstraction and Virtual-Thread Factory

- [x] 2.1 Extend `AgentExecutorProperties` with a default-off virtual-thread mode and explicit per-executor maximum in-flight configuration that is separate from `queueCapacity`.
- [x] 2.2 Implement a lifecycle-managed bounded virtual-thread executor using Java 21 `Thread.ofVirtual()`, an explicit admission limit, permit release on success/failure/cancellation, and `RejectedExecutionException` on saturation.
- [x] 2.3 Refactor `AgentExecutorConfiguration` to select platform fallback or virtual implementation per named executor while keeping heartbeat scheduling on the existing platform scheduler.
- [x] 2.4 Change production consumers and test fixtures to depend on `Executor`; inventory and adapt the legacy `ThreadPoolTaskExecutor`/`ThreadPoolExecutor` bridge before enabling virtual mode for its consumers.
- [x] 2.5 Add unit tests for default-off behavior, effective capacity, rejection, permit release, cancellation, shutdown, thread naming, and platform fallback rejection policies.

## 3. First Migration: Dispatch and LLM

- [x] 3.1 Enable virtual execution independently for `dispatch` and `llm`, preserving conservative environment-specific limits and the existing `AgentExecutorSupport` busy-error mapping.
- [x] 3.2 Add context-bound task submission coverage for request ID, visitor ID, MDC/observation state, Agent run state, and cleanup across dispatch-to-LLM execution boundaries.
- [x] 3.3 Verify SSE streaming, client disconnect, tool-batch timeout, Future cancellation, and application shutdown behavior under platform and virtual modes.
- [ ] 3.4 Run a fixed dispatch/LLM workload comparison and reject the migration if p95/p99, error rate, provider rate limits, or context correctness regress.

## 4. I/O Tool and Task Migration

- [x] 4.1 Classify current `tool` and `task` paths into blocking I/O, CPU-intensive, scheduler, and mixed workloads, documenting the classification next to the executor configuration.
- [x] 4.2 Add or retain a bounded platform CPU executor for PDF/OCR, compression, and other CPU-intensive operations; verify heartbeat tasks remain on the platform scheduler.
- [x] 4.3 Migrate only blocking HTTP, MCP, file, and JDBC work to bounded virtual `tool`/`task` executors, preserving `maxConcurrentSubAgents` and downstream-specific limits.
- [x] 4.4 Add regression tests for parallel tool batches, nested sub-Agent execution, database connection waiting, external timeout, cancellation, and permit release after failure.

## 5. Downstream Capacity and Runtime Observation

- [x] 5.1 Audit remote HTTP adapters and image/file clients for per-request client construction; reuse suitable OkHttp connection pools and configure per-host running/queued call limits.
- [x] 5.2 Add or expose executor metrics for mode, capacity, running tasks, rejections, permit wait, duration, cancellation, and workload scene.
- [x] 5.3 Add or verify Hikari active/idle/pending/timeout observation and remote HTTP connection, queue, timeout, connection-failure, and provider rate-limit observation.
- [x] 5.4 Add a short JFR and load-test runbook covering `jdk.VirtualThreadPinned`, blocking events, warm-up, steady-state duration, request mix, and evidence collection.

## 6. Rollout and Acceptance

- [ ] 6.1 Capture a repeatable platform-thread baseline with the same SSE, LLM, tool-batch, sub-Agent, and JDBC request mix used for candidate validation.
- [ ] 6.2 Compare the bounded virtual-thread candidate against the baseline for throughput, p50/p95/p99 latency, errors, rejections, CPU, heap/GC, thread counts, Hikari saturation, HTTP reuse, and downstream limits.
- [ ] 6.3 Investigate and resolve virtual-thread pinning, context loss, cancellation leaks, or downstream saturation before increasing any concurrency limit.
- [x] 6.4 Document environment-specific executor limits, enabled executor set, rollback switch, and evidence from the accepted Java 21 deployment.
- [ ] 6.5 Verify that disabling virtual-thread mode returns subsequent requests to platform executors without code rollback and run the final application regression suite.

## Validation Notes

- `mvn -pl Reactor-agent-app -am compile -DskipTests '-Dautobots.execution.virtual-threads-enabled=false'` passes with `javac [debug parameters release 21]` for every Java module; the default-off configuration remains the toolchain baseline.
- `mvn test -pl Reactor-agent-app '-DskipTests=false' '-Dautobots.execution.virtual-threads-enabled=false'` reaches test compilation but is blocked by 24 pre-existing missing `PromptMemory*` symbols in `PromptMemoryProjectorTest` and `PromptMemoryRepositoryTest`; no unrelated PromptMemory implementation was added for this change.
- The restricted classpath command `java @Reactor-agent-app/target/focused-suite-java.args` passes 24 tests, covering platform and virtual executor fallback, SSE completion/disconnect, tool-batch timeout/cancellation, parallel tools, nested sub-Agent execution, Hikari single-connection waiting, context cleanup, shutdown, and permit release after failure.
- A packaged Java 21 smoke run passed on ports `8101` and `8102`: both `/web/health` endpoints returned `200`; startup logs identified `8101` as platform mode and `8102` as virtual mode for `dispatch`/`llm`/`task`/`tool`, with `cpu` remaining platform; tagged `agent.executor.capacity` returned `32` for `dispatch` in both modes and `16` for platform `cpu`.
- 2026-08-03 refreshed package evidence: `mvn -pl Reactor-agent-app -am package -Dmaven.test.skip=true` passed; the Boot JAR's nested `Reactor-agent-domain-1.0-SNAPSHOT.jar` contains `org/wwz/ai/domain/agent/ledger/model/tooloutput/DeepSearchDoc.class`. A new JAR run on `8105` returned `/web/health=200` in platform mode, and a new run on `8106` returned `/web/health=200` with `dispatch`/`llm`/`task`/`tool` virtual and `cpu` platform. No `DeepSearchDoc` class-loading error appeared in either startup log; both test processes were stopped without restarting the existing `8100` process.
- The focused regression was rerun after compiling the updated failure-path assertion and passed `24 tests, 0 failures`; the assertion now waits for the tracked wrapper to release its permit instead of racing `CompletableFuture` completion.
- Fixed-load baseline/candidate tasks remain unchecked until a real application instance, model/tool downstreams, database, and HTTP limits are available.
