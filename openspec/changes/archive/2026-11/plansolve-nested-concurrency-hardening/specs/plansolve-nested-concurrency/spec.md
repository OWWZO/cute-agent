## ADDED Requirements

### Requirement: PlanSolve SHALL separate task-level and tool-level concurrency
当 `PlanSolve` 进入多 Task 并发执行路径时，系统 MUST 将外层子任务提交到独立的任务执行器，而子任务内部的工具并发 MUST 继续使用现有工具执行器。系统 MUST NOT 让外层 Task 并发和内层 Tool 并发复用同一个受控线程池。

#### Scenario: Outer tasks use dedicated task executor
- **WHEN** `Step2PlanExecuteNode` 收到包含多个子任务的规划结果
- **THEN** 系统 MUST 通过独立的 `taskExecutor` 提交这些子任务
- **THEN** 子任务内部的工具并发 MUST 继续通过 `toolExecutor` 执行

#### Scenario: Nested concurrency does not rely on same-pool blocking
- **WHEN** 两个及以上并发子任务都在执行过程中触发多个工具调用
- **THEN** 系统 MUST 允许外层 task 和内层 tool 同时推进
- **THEN** 系统 MUST NOT 依赖“外层和内层共用同一线程池仍能凑巧跑通”的行为正确性

### Requirement: PlanSolve SHALL enforce planner parallelism limit on the real execution path
系统 MUST 支持 `plannerMaxParallelTasks` 作为 PlanSolve 的业务级并发上限，并由真实的多 Task 执行路径显式消费。系统 MUST 按批次限制单轮并发子任务数量，不能只声明配置而继续一次性提交所有 task。

#### Scenario: Planning results are executed in capped batches
- **WHEN** 一轮 `planning.run(...)` 产出 5 个子任务，且 `plannerMaxParallelTasks=2`
- **THEN** 系统 MUST 最多同时并发执行 2 个子任务
- **THEN** 系统 MUST 在前一批完成并完成结果聚合后，再开始下一批子任务

#### Scenario: Invalid or missing planner limit falls back safely
- **WHEN** `plannerMaxParallelTasks` 未配置、为空或小于等于 0
- **THEN** 系统 MUST 使用受控的安全默认值执行多 Task 并发
- **THEN** 系统 MUST NOT 因无效配置而无限制并发提交全部子任务

### Requirement: Parallel child tasks SHALL use isolated task-scoped context
每个并发子任务 MUST 使用独立的 child `AgentContext` 和 child `ToolCollection` 执行。系统 MUST 隔离 `task`、child executor `Memory`、`taskProductFiles`、`currentToolArtifactSourceHolder`、`ToolCollection.currentTask`、`ToolCollection.digitalEmployees` 等任务态写入，同时保留 `generateDigitalEmployee()` 和现有工具调用主链可复用。

#### Scenario: Child task writes do not mutate parent task-scoped state
- **WHEN** 某个并发子任务更新自己的 `task`、`currentTask` 或 `digitalEmployees`
- **THEN** 父 `AgentContext` 和父 `ToolCollection` 中对应的任务态 MUST 保持不变
- **THEN** 其他并发子任务 MUST NOT 观察到该写入

#### Scenario: Child executor starts from parent memory snapshot
- **WHEN** 父执行器进入某一轮并发子任务执行
- **THEN** 每个 child `ExecutorAgent` MUST 从父执行器当前 `Memory` 快照开始执行
- **THEN** child 执行完成后，父执行器 MUST 只合并该 child 新增的 memory 增量

#### Scenario: Child tasks still execute digital employee flow
- **WHEN** 并发子任务调用 `ExecutorAgent.run(task)`
- **THEN** 系统 MUST 继续执行 `generateDigitalEmployee()` 等既有任务态初始化逻辑
- **THEN** 系统 MUST NOT 通过跳过这些逻辑规避共享写问题

### Requirement: Artifact registration SHALL keep ToolArtifactRegistry as the single source of truth
并发子任务生成的文件产物 MUST 继续通过共享 `ToolArtifactRegistry` 登记。父执行器 MUST NOT 再手工合并 child `productFiles` 或 `taskProductFiles` 兼容视图。最终展示和去重 MUST 以 registry 中的绑定关系为准。

#### Scenario: Child artifact becomes visible through shared registry
- **WHEN** 某个并发子任务生成一个对外可见文件
- **THEN** 该文件 MUST 通过共享 `ToolArtifactRegistry` 注册
- **THEN** 父上下文读取 visible artifact files 时 MUST 能看到该文件

#### Scenario: Parent does not duplicate child compatibility views
- **WHEN** 多个并发子任务执行完成并回流结果
- **THEN** 父执行器 MUST NOT 通过 `addAll` 方式手工合并 child `productFiles` 或 `taskProductFiles`
- **THEN** 系统 MUST 避免由于兼容视图重复合并导致的重复文件和 prompt 污染

### Requirement: Parent executor state SHALL be reduced deterministically
父 `ExecutorAgent` 的最终状态 MUST 按明确规则由所有 child 状态归并，而不是由最后一个完成的 child 覆盖。至少需要满足：任一 child `ERROR` 优先；否则任一 child `IDLE` 次之；否则全 `FINISHED` 才为 `FINISHED`。

#### Scenario: Error child dominates final parent state
- **WHEN** 一个 child 最终状态为 `ERROR`，其他 child 为 `FINISHED`
- **THEN** 父执行器最终状态 MUST 为 `ERROR`

#### Scenario: Idle child dominates non-error final parent state
- **WHEN** 没有 child 为 `ERROR`，但至少一个 child 为 `IDLE`
- **THEN** 父执行器最终状态 MUST 为 `IDLE`

#### Scenario: All finished yields finished parent state
- **WHEN** 所有 child 最终状态均为 `FINISHED`
- **THEN** 父执行器最终状态 MUST 为 `FINISHED`

### Requirement: Concurrent run-state cursors SHALL remain thread-safe
并发子任务共享的 `AgentRunState` MUST 只共享 run 级账本事实，例如 `runId`、`runUid`、递增 LLM 序号和 `toolCallId -> invocationId` 映射。系统 MUST NOT 依赖可被并发覆盖的共享 fallback 字段来读取“当前 agent / step / llm invocation”游标。

#### Scenario: Child tasks can bind tool invocation ids without overwriting each other
- **WHEN** 多个并发子任务都在同一 run 内创建工具调用账本记录
- **THEN** 系统 MUST 能正确维护各自的 `toolCallId -> invocationId` 映射
- **THEN** 这些映射 MUST 对同一 run 内后续工具完成与 artifact 记录保持可解析

#### Scenario: Current execution cursor is thread-scoped during child execution
- **WHEN** 两个并发子任务同时推进到不同的 agent step 或不同的 LLM invocation
- **THEN** 每个子任务线程读取自己的当前 agent、step 和 llm invocation 时 MUST 得到本线程视图
- **THEN** 系统 MUST NOT 将另一子任务线程最后写入的游标误读为当前线程游标
