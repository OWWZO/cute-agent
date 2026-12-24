## Why

当前 `PlanSolve` 的多 Task 并发执行仍然把外层子任务和内层工具调用都提交到同一个 `toolExecutor`，并且外层任务会在池内阻塞等待内层工具完成；并发量上来后，容易出现线程饥饿式卡住。同时，并发子任务直接共享父 `AgentContext` 与 `ToolCollection` 的任务态写入，存在 `task`、`currentTask`、`digitalEmployees`、`taskProductFiles`、运行态游标等互相覆盖的问题。

现在需要把这条链路收口，因为项目已经有较稳定的 PlanSolve、tool ledger 和 artifact registry 主链路，继续在共享状态上叠加并发只会让问题越来越隐蔽。这个 change 的目标不是重写整套 Agent 架构，而是在现有链路上补齐最小但真实生效的并发硬化能力。

## What Changes

- 为 `PlanSolve` 的多 Task 并发执行引入独立 `taskExecutor`，让外层 Task 并发和内层 Tool 并发分池运行，避免同池嵌套提交加 `join()` 等待带来的线程饥饿风险。
- 为 `PlanSolve` 新增业务级并发上限 `plannerMaxParallelTasks`，并要求 `Step2PlanExecuteNode` 在真实执行路径中按批次消费该上限，而不是仅声明配置。
- 为每个并发子任务引入轻量 `AgentContext` 分叉和 child `ToolCollection` 重建能力，隔离 `task`、子执行器 `Memory`、`taskProductFiles`、`ToolCollection.currentTask`、`ToolCollection.digitalEmployees` 等任务态写入。
- 调整并发子任务结果回流方式，子任务只回传最小执行结果 DTO，父执行器只聚合文本结果、memory 增量和状态，不再手工合并 child 文件兼容视图。
- 保持 `ToolArtifactRegistry` 作为文件来源唯一事实源，所有工具产物仍按现有链路登记，但父链路禁止再绕过去重语义直接 `addAll` child `productFiles/taskProductFiles`。
- 为 `AgentRunState` 补齐最小并发硬化，避免并发 child task 互相覆盖“当前 agent / step / llm invocation”这类线程上下文游标。
- 补齐围绕分池、限流、child context 隔离、artifact 语义和状态归并的单元测试与集成回归。

## Capabilities

### New Capabilities
- `plansolve-nested-concurrency`: `PlanSolve` 必须支持受控的多 Task 并发执行，包括任务级与工具级分池、真实并发上限消费、轻量上下文分叉、共享 artifact registry 语义和确定性的父状态归并。

### Modified Capabilities
- 无

## Impact

- 影响 `ai-agent-station-study-domain`：`Step2PlanExecuteNode`、`AgentContext`、`ToolCollection`、`AgentToolCollectionFactory`、`AgentRunState`、`ReactorRuntimeDependencies` 和并发子任务结果模型。
- 影响 `ai-agent-station-study-app`：`AgentExecutorConfiguration`、`ReactorRuntimeAutoConfiguration`、`ReactorConfig` 配置接线，以及相关测试夹具与回归测试。
- 影响 `ai-agent-station-study-types`：执行器命名常量和线程池配置项。
- 影响测试与运行治理：新增并发限流、分池接线、child context 隔离、artifact 去重和状态归并的测试覆盖。
- 本期不改前端协议、不新增数据库表、不重写 tool ledger / artifact registry 主链路，也不做完整 `SharedRunContext / TaskExecutionContext` 重构。
