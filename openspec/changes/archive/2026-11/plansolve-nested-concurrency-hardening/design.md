## Context

当前 `PlanSolve` 在 [Step2PlanExecuteNode.java](/D:/Java%20Code/ai-agent/ai-agent-station-study/ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/planexecute/step/Step2PlanExecuteNode.java) 中把多个规划子任务直接提交到 `toolExecutor`，而子任务内部的工具并发又会在 [BaseAgent.java](/D:/Java%20Code/ai-agent/ai-agent-station-study/ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java) 里继续提交到同一个 `toolExecutor`。外层 task 线程还会在池内 `join()` 等待内层工具 futures，因此高并发下存在明显的线程饥饿风险。

同时，并发子任务当前直接共享父 `AgentContext` 和父 `ToolCollection` 的任务态写入。`task`、`taskProductFiles`、`ToolCollection.currentTask`、`ToolCollection.digitalEmployees` 以及运行态游标都可能被并发覆盖。虽然 `ToolArtifactRegistry` 已经把工具产物做成唯一事实源，但现有计划如果再让父节点手工合并 child 兼容视图，会直接绕过去重和视图同步语义。

这次设计是一个横切 `types / app / domain / test` 的后端硬化改动，但约束也很明确：

- 保留现有 PlanSolve 主循环、`ExecutorAgent`、tool ledger 和 artifact registry 主链路，不把本期放大成完整上下文体系重构。
- 不改前端协议，不新增数据库表，不改变现有工具调用和账本存储模型。
- 继续复用现有 `CompletableFuture + Executor` 模式，不引入新的并发框架。
- 本期接受并发子任务的打印顺序和文本结果顺序不稳定，但不能接受线程池饥饿、共享状态串扰和错误状态被最后写入覆盖。

## Goals / Non-Goals

**Goals:**

- 让外层多 Task 并发和内层多 Tool 并发分属不同线程池，消除同池嵌套提交加阻塞等待带来的线程饥饿风险。
- 把 `plannerMaxParallelTasks` 作为真实的 PlanSolve 业务并发上限接入执行路径，让 `Step2PlanExecuteNode` 按批次限流。
- 为每个并发子任务提供轻量 `AgentContext` 分叉和 child `ToolCollection` 重建，隔离任务态写入，同时保留 `generateDigitalEmployee()` 和现有 tool 执行链可复用。
- 保持 `ToolArtifactRegistry` 作为唯一文件事实源，不再通过父节点手工 `addAll` child 文件兼容视图。
- 为父 `ExecutorAgent` 定义确定性的 `AgentState` 归并规则，并为 `AgentRunState` 补齐最小必要的并发硬化。
- 用单测和集成测试锁定分池、限流、child context 隔离、artifact 语义和状态归并的行为。

**Non-Goals:**

- 不引入 `SharedRunContext / TaskExecutionContext` 这类完整并发上下文重构。
- 不重写 tool ledger、artifact registry、LLM 调用主链或前端消息协议。
- 不保证并发子任务的文本结果顺序稳定，也不保证并发打印事件顺序稳定。
- 不新增数据库持久化结构，不为这次并发硬化设计新的 run 级存储模型。

## Decisions

### Decision 1: 外层 Task 并发和内层 Tool 并发必须分池

采用方案：

- 新增独立的 `taskExecutor`。
- `Step2PlanExecuteNode` 的外层子任务并发统一走 `taskExecutor`。
- `BaseAgent.executeToolOutcomes(...)` 的内层工具并发继续走现有 `toolExecutor`。

原因：

- 当前风险的根源不是“线程池里再调线程池”，而是“外层 task 和内层 tool 复用同一线程池，并且外层线程在池内阻塞等待”。
- 拆池是工作量最小、收益最直接的稳定化方案，不需要重写现有工具并发逻辑。

备选方案：

- 方案 A：继续共用 `toolExecutor`，只扩大线程池。问题是根因仍在，高峰时依旧可能被打满。
- 方案 B：把 `join()` 全部改成完全异步链式编排。长期更优，但改动面已经接近重写执行模型，不适合这期最小硬化。

### Decision 2: `plannerMaxParallelTasks` 放在 `ReactorConfig`，并由 `Step2PlanExecuteNode` 真实消费

采用方案：

- 在 `ReactorConfig` 增加 `autobots.autoagent.planner.max_parallel_tasks`。
- `Step2PlanExecuteNode` 按该值把 `planningResults` 分批，每批创建 futures、等待完成、聚合，再进入下一批。

原因：

- 这个上限本质上是 PlanSolve 业务并发度，而不是线程池基础设施参数。
- 只有放在 `ReactorConfig` 并由 `Step2PlanExecuteNode` 显式消费，才不会变成“声明了但不接线”的死配置。

备选方案：

- 方案 A：放到 `AgentExecutorProperties`。问题是会把池容量和业务并发度耦在一起，后续维护者容易误解。
- 方案 B：不做批次限流，只依赖线程池排队。问题是业务层完全失去“一个规划轮次最多并发多少个 task”的控制能力。

### Decision 3: 用轻量 child context 和 child tool collection 隔离任务态，而不是完整重构

采用方案：

- `AgentContext.forkForParallelTask()` 复制任务态兼容视图，继续共享 run 级只读依赖、登记器与账本写入器。
- `AgentToolCollectionFactory.buildForParallelTask(...)` 为 child context 重建一套新的工具实例，并从父 `ToolCollection` 复制 `currentTask`、`digitalEmployees` 这类 task-scoped 状态。
- child `ExecutorAgent` 只复制父 memory 快照，执行完成后只回传 memory 增量和结果 DTO。

原因：

- 工具实例本身是绑定 `AgentContext` 的，单纯复制字段不够，必须重建实例并重新绑定 child context。
- 这种分叉方式能把共享上下文风险显著压下去，同时保留现有 `ExecutorAgent` / tool 主链复用。

备选方案：

- 方案 A：继续让并发子任务直接共享父 `AgentContext`。问题是任务态串扰仍然存在，只是换了线程池而已。
- 方案 B：完整设计 `SharedRunContext + TaskExecutionContext`。架构更干净，但本期工作量过大。

### Decision 4: 文件事实继续只认 `ToolArtifactRegistry`，父节点不手工合并 child 兼容视图

采用方案：

- child task 生成文件时，继续通过共享 `ToolArtifactRegistry` 登记。
- child 自己的 `productFiles/taskProductFiles` 只作为当前 task prompt 的兼容视图。
- 父节点只合并文本结果、memory 增量和状态，不执行 `addAll(childProductFiles/taskProductFiles)`。

原因：

- `ToolArtifactRegistry` 已经明确是唯一事实源，并且同时承担去重和兼容视图同步。
- 父节点再手工合并 child 列表会绕过既有契约，导致重复文件、双重来源和 prompt 污染。

备选方案：

- 方案 A：共享 registry，同时继续手工合并 child 文件列表。问题是语义自相矛盾，会制造重复视图。
- 方案 B：完全不共享 registry，为每个 child 建独立 registry 再汇总。隔离更强，但会放大改造范围。

### Decision 5: `AgentRunState` 做最小并发硬化，父状态显式归并

采用方案：

- `AgentRunState` 继续共享 `runId`、`runUid`、`nextLlmInvocationSeq`、`toolInvocationIdByToolCallId` 这类 run 级事实。
- `currentAgentName/currentStepNo/currentLlmInvocationId` 不再依赖共享 fallback 字段参与并发读，只保留线程内视图。
- `Step2PlanExecuteNode` 新增显式状态归并规则：任一 child `ERROR` 优先，其次 `IDLE`，全 `FINISHED` 才算 `FINISHED`。

原因：

- 当前 `AgentRunState` 同时写 ThreadLocal 和共享字段，并发 child task 下 fallback 字段会互相覆盖。
- 现有 `executor.setState(slaveExecutor.getState())` 是 last-writer-wins，会吞掉前面 child 的错误态。

备选方案：

- 方案 A：保持现状，仅靠“高并发下尽量别读这些字段”规避。问题是不稳定且难以测试。
- 方案 B：为 run state 设计完整的并发上下文对象。长期可取，但超出本期最小硬化范围。

## Risks / Trade-offs

- [child context 仍共享 `Printer`，并发事件会交错输出] → 本期显式接受该残余风险，并在测试中只验证事件存在和链路可完成，不验证顺序。
- [child context 复制 `productFiles` 作为兼容视图，会和共享 registry 并存两套读模型] → 明确兼容视图只服务当前 task prompt，最终展示和去重一律以 registry 为准。
- [`AgentRunState` 去掉共享 fallback 后，非运行线程读取“当前 agent / step / llm invocation”可能拿到 `null`] → 这是刻意收紧语义；并发态下禁止依赖非线程内读取这类游标。
- [批次限流会降低理论最大吞吐] → 这是有意的治理策略，用可控并发度换取稳定性和可观测性。
- [不做完整上下文重构意味着仍保留一些历史兼容字段] → 本期目标是最小可落地硬化，后续若并发语义继续扩展，再评估完整重构。

## Migration Plan

1. 先补测试，锁定 `taskExecutor` 装配、真实限流、child tool collection 隔离、artifact 语义和状态归并这些失败回归。
2. 再新增 `taskExecutor` 和 `plannerMaxParallelTasks` 接线，把业务并发上限和执行器拆池落到运行时装配。
3. 补 `AgentContext.forkForParallelTask()`、child `ToolCollection` 重建路径，以及 `AgentRunState` 的最小并发硬化。
4. 重构 `Step2PlanExecuteNode`，改成按批次并发执行 child task，并只聚合最小结果 DTO。
5. 运行单测和集成回归，确认 nested task + tool concurrency 在分池后能够稳定完成。

回滚策略：

- 代码回滚即可恢复旧的 PlanSolve 并发路径。
- 若 `taskExecutor` 和 `plannerMaxParallelTasks` 配置已上线，回滚后允许保留未使用配置项，不要求做额外清理。
- 旧 `toolExecutor` 单池方案仍可作为代码层回滚目标，但不建议继续长期保留。

## Open Questions

- 本期没有阻塞性开放问题。
- 后续若要进一步收敛并发语义，需要单独评估是否把 child 打印事件也改造成 task-scoped projector / printer。
