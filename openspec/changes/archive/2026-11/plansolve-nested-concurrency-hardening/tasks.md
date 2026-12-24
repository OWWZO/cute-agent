## 1. 执行器与配置接线

- [x] 1.1 在 `AgentExecutorNames` 和 `AgentExecutorProperties` 中新增独立的 `taskExecutor` 命名与线程池配置
- [x] 1.2 在 `AgentExecutorConfiguration` 与 `ReactorRuntimeAutoConfiguration` 中装配 `taskExecutor` 并注入 `ReactorRuntimeDependencies`
- [x] 1.3 在 `ReactorConfig` 中新增 `plannerMaxParallelTasks` 配置项，并补运行时与测试夹具接线
- [x] 1.4 补充 `AgentExecutorConfigurationTest` 和 `ReactorRuntimeTestSupport`，验证 `taskExecutor` 与 `plannerMaxParallelTasks` 装配生效

## 2. 任务态隔离与运行态硬化

- [x] 2.1 在 `AgentContext` 中实现 `forkForParallelTask()`，为并发子任务分叉 task-scoped 兼容视图并共享 run 级依赖
- [x] 2.2 在 `ToolCollection` 中增加 task-scoped 状态复制能力，在 `AgentToolCollectionFactory` 中实现 child `ToolCollection` 重建入口
- [x] 2.3 在 `AgentRunState` 中移除并发不安全的共享 fallback 游标依赖，保留线程内执行游标和 run 级账本映射
- [x] 2.4 补充 `AgentToolCollectionFactoryTest` 与相关单测，验证 child tool collection 的状态隔离和父状态不被回写

## 3. PlanSolve 并发执行链路重构

- [x] 3.1 新增 `SubTaskExecutionResult`，只承载 child task 的最小回传结果
- [x] 3.2 重构 `Step2PlanExecuteNode`，让多 Task 并发改走 `taskExecutor`，并按 `plannerMaxParallelTasks` 分批执行
- [x] 3.3 在 `Step2PlanExecuteNode` 中为每个子任务构建 child context、child tool collection 和 child `ExecutorAgent`，只合并 memory 增量与文本结果
- [x] 3.4 在 `Step2PlanExecuteNode` 中实现确定性的父 `AgentState` 归并规则，移除 last-writer-wins 行为
- [x] 3.5 保持 `ToolArtifactRegistry` 为唯一文件事实源，删除父节点手工合并 child `productFiles/taskProductFiles` 的路径

## 4. 回归测试与验收

- [x] 4.1 新增 `PlanSolveNestedConcurrencyHardeningTest`，覆盖分池、真实限流、child context 隔离、artifact 视图语义和状态归并
- [x] 4.2 补充 `PlanSolveExecutionLedgerIntegrationTest`，验证外层 task 并发与内层 tool 并发在分池后可共同完成且不破坏账本主链
- [x] 4.3 运行后端定向 Maven 回归，确认 `AgentExecutorConfigurationTest`、`AgentToolCollectionFactoryTest`、`PlanSolveNestedConcurrencyHardeningTest`、`PlanSolveExecutionLedgerIntegrationTest` 与 domain/app 测试通过
