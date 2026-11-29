# PlanSolve Nested Concurrency Minimal Hardening Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 为 PlanSolve 多 Task 并发执行补齐“分池 + 轻量上下文分叉”能力，真实消除外层 Task 并发与内层 Tool 并发共用 `toolExecutor` 带来的线程饥饿风险，同时把并发子任务的任务态写入隔离到 child context / child tool collection 中，保留现有 `ExecutorAgent`、`generateDigitalEmployee()`、tool ledger、artifact registry 主链路可复用。

**Architecture:** 本次不做 `SharedRunContext / TaskExecutionContext` 的完整体系重构，也不重写账本、artifact registry、工具执行主逻辑；只在现有主链上补三类硬化。第一类是执行器分池：新增独立 `taskExecutor` 承接 `Step2PlanExecuteNode` 的外层 Task 并发，内层工具并发继续走 `toolExecutor`。第二类是业务并发度落地：把 `plannerMaxParallelTasks` 放到现有 `ReactorConfig`，由 `Step2PlanExecuteNode` 在真实执行路径中按批次消费，而不是只声明配置。第三类是轻量上下文分叉：为每个并发子任务创建 `AgentContext.forkForParallelTask()`，再通过新的 child `ToolCollection` 绑定子 `AgentContext`，把 `task`、子执行器 `Memory`、`taskProductFiles`、`streamMessageType`、`currentToolArtifactSourceHolder`、`ToolCollection.currentTask/digitalEmployees` 等任务态隔离；子执行器执行完只回传最小 `SubTaskExecutionResult`，父执行器只聚合文本结果、memory 增量和状态，不再手工 `addAll` 兼容文件视图，文件事实继续只由共享 `ToolArtifactRegistry` 维护。当前业务已确认并发子任务结果顺序无语义要求，因此本期不强制保证子结果顺序稳定。

**Tech Stack:** Java 17, Spring Boot 3.4.3, CompletableFuture, ThreadPoolTaskExecutor, JUnit 4, Mockito

---

## Design Decisions Locked Before Implementation

- 本次目标是“在现有主链上做可控增强”，不是完整并发模型重构。
- 外层 Task 并发与内层 Tool 并发必须拆池：`taskExecutor` 只给 `Step2PlanExecuteNode` 用，`toolExecutor` 继续只给 `BaseAgent.executeToolOutcomes(...)` 用。
- `plannerMaxParallelTasks` 属于 PlanSolve 策略配置，不进入 `AgentExecutorProperties`，而是新增到 `ReactorConfig`，由 `Step2PlanExecuteNode` 显式消费。
- `Step2PlanExecuteNode` 必须在真实执行路径中按批次限流，例如把 `planningResults` 按 `plannerMaxParallelTasks` 分批，每批创建 futures、`allOf(...).join()`、聚合后再进入下一批；不能只“声明上限值”而继续一次性提交全部 task。
- run 级共享事实仅保留这几类：`runtimeDependencies`、`executionRecorder`、`toolArtifactRegistry`、`requestId`、`sessionId`、`query`、`dateInfo`、`historyDialogue`、`basePrompt`、`sopPrompt` 等只读/登记型依赖。
- task 级可变状态必须分叉：`task`、子执行器 `Memory`、`taskProductFiles`、`streamMessageType`、`currentToolArtifactSourceHolder`、`ToolCollection.currentTask`、`ToolCollection.digitalEmployees` 必须进入 child context / child tool collection。
- 子任务继续正常执行 `generateDigitalEmployee()`、`context.setTask(...)`、工具调用与文件产物登记；本期不再通过“跳过 `generateDigitalEmployee()`”规避共享写。
- `ToolArtifactRegistry` 仍是文件来源的唯一事实源；child context 可以维护自己的兼容视图列表供当前 task prompt 使用，但父执行器禁止再手工 `addAll` child 的 `productFiles/taskProductFiles`，避免绕过去重与视图同步语义。
- `Memory` 不属于 `AgentContext`，计划中的“记忆分叉”指的是 child `ExecutorAgent` 的 `Memory` 快照和增量，而不是 `AgentContext` 字段复制。
- `AgentRunState` 不能被简单视为“并发下天然安全共享”。本期只共享 `runId`、`runUid`、全局递增 `nextLlmInvocationSeq`、`toolInvocationIdByToolCallId` 这类 run 级账本事实；同时补一个小硬化，把 `currentAgentName/currentStepNo/currentLlmInvocationId` 的 fallback 共享字段改成仅由对应 `ThreadLocal` 提供并发态读取，避免子任务互相覆盖“最后写入者胜出”。
- 父执行器状态归并必须显式定义，不允许最后写入覆盖：任一子任务 `ERROR` 则父执行器为 `ERROR`；否则任一子任务 `IDLE` 则父执行器为 `IDLE`；否则若所有子任务都 `FINISHED` 则父执行器为 `FINISHED`；其余情况保留父执行器原状态。
- 当前业务已确认并发子任务结果顺序无语义要求，因此本期不把“结果顺序稳定”作为必须改项，也不为此引入额外排序结构。
- child context 仍会共享同一个 `Printer`，因此并发子任务的 `tool_thought` / `task_summary` 事件可能交错输出；本期接受这一残余风险，但要在计划和测试里显式注明“不保证并发打印顺序”。

## File Map

- Modify: `ai-agent-station-study-types/src/main/java/org/wwz/ai/types/agent/config/AgentExecutorNames.java`
  责任：新增 `TASK_EXECUTOR` 常量，形成独立命名执行器。
- Modify: `ai-agent-station-study-types/src/main/java/org/wwz/ai/types/agent/config/AgentExecutorProperties.java`
  责任：只新增 `task` 线程池配置与默认值；不承载 `plannerMaxParallelTasks` 这种业务并发度。
- Modify: `ai-agent-station-study-app/src/main/java/org/wwz/ai/config/AgentExecutorConfiguration.java`
  责任：装配 `taskExecutor` Bean，沿用现有受控线程池与拒绝策略治理方式。
- Modify: `ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/reactor/config/ReactorConfig.java`
  责任：新增 `autobots.autoagent.planner.max_parallel_tasks` 配置读取，作为 PlanSolve 业务级并发上限。
- Modify: `ai-agent-station-study-app/src/main/java/org/wwz/ai/config/reactor/ReactorRuntimeAutoConfiguration.java`
  责任：把 `taskExecutor` 注入 `ReactorRuntimeDependencies`。
- Modify: `ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/runtime/ReactorRuntimeDependencies.java`
  责任：新增 `Executor taskExecutor` 字段与 `requireTaskExecutor()`。
- Modify: `ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/AgentRunState.java`
  责任：收紧并发态读取语义，去掉或失效化 `currentAgentName/currentStepNo/currentLlmInvocationId` 的共享 fallback 竞争面，保留 `ThreadLocal + run级映射`。
- Modify: `ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/AgentContext.java`
  责任：新增 `forkForParallelTask()`，只复制任务态兼容视图并共享 run 级依赖与登记器。
- Modify: `ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolCollection.java`
  责任：提供 task-scoped 状态复制能力，把 `currentTask` / `digitalEmployees` 迁移到 child collection，同时保持工具实例重新绑定 child `AgentContext`。
- Modify: `ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java`
  责任：新增并发子任务工具集合构建入口，为 child context 重建新的工具实例并绑定 child `AgentContext`，再迁移父 `ToolCollection` 的任务态。
- Create: `ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/planexecute/step/model/SubTaskExecutionResult.java`
  责任：承载单个并发子任务的最小回传结果：`task`、`resultText`、`newMessages`、`finalState`。
- Modify: `ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/planexecute/step/Step2PlanExecuteNode.java`
  责任：外层 Task 并发改走 `taskExecutor`；真实消费 `plannerMaxParallelTasks` 进行分批；为每个子任务构建 child context / child tool collection；按规则聚合 `SubTaskExecutionResult` 与 `AgentState`；不再手工合并 child 文件视图。
- Modify: `ai-agent-station-study-app/src/test/java/org/wwz/ai/test/domain/AgentExecutorConfigurationTest.java`
  责任：增加 `taskExecutor` 装配与命名执行器断言。
- Modify: `ai-agent-station-study-app/src/test/java/org/wwz/ai/test/domain/support/ReactorRuntimeTestSupport.java`
  责任：测试运行时依赖补齐 `taskExecutor`。
- Modify: `ai-agent-station-study-app/src/test/java/org/wwz/ai/test/spring/ai/AgentToolCollectionFactoryTest.java`
  责任：补 child tool collection 重建与 task-scoped 状态复制测试。
- Create: `ai-agent-station-study-app/src/test/java/org/wwz/ai/test/domain/PlanSolveNestedConcurrencyHardeningTest.java`
  责任：覆盖“分池 + 真实限流接线”“child context / child tool collection 不污染父任务态”“artifact 兼容视图不手工重复合并”“状态归并规则正确”。
- Modify: `ai-agent-station-study-app/src/test/java/org/wwz/ai/test/domain/PlanSolveExecutionLedgerIntegrationTest.java`
  责任：补“外层 Task 并发 + 内层工具并发”场景回归，锁定分池后不再依赖同池嵌套也能完成账本与 artifact 主链。

## Constraints

- 不修改前端 `ui/`，不调整协议层 SSE 行为。
- 不新增数据库表或持久化结构。
- 不引入新的三方并发框架，继续基于 `CompletableFuture + Executor`。
- 不做 `SharedRunContext / TaskExecutionContext` 完整重构，只做 `AgentContext.forkForParallelTask()` 这种轻量分叉和 `AgentRunState` 的最小必要硬化。
- 不重写 execution ledger、artifact registry、LLM 调用或工具调用主逻辑。
- 保持现有 `llmExecutor / toolExecutor / heartbeatScheduler` 语义不变，仅新增 `taskExecutor`。
- 本期不承诺并发子任务打印顺序稳定，也不承诺并发子任务文本结果顺序稳定。

## Verification Commands

- `mvn test -pl ai-agent-station-study-app -Dtest=AgentExecutorConfigurationTest,AgentToolCollectionFactoryTest,PlanSolveNestedConcurrencyHardeningTest -DskipTests=false`
- `mvn test -pl ai-agent-station-study-app -Dtest=PlanSolveExecutionLedgerIntegrationTest -DskipTests=false`
- `mvn test -pl ai-agent-station-study-domain -am -DskipTests=false`

## Task 1: Lock Failing Regressions Before Changing Executors and State Flow

**Files:**
- Create: `ai-agent-station-study-app/src/test/java/org/wwz/ai/test/domain/PlanSolveNestedConcurrencyHardeningTest.java`
- Modify: `ai-agent-station-study-app/src/test/java/org/wwz/ai/test/domain/AgentExecutorConfigurationTest.java`
- Modify: `ai-agent-station-study-app/src/test/java/org/wwz/ai/test/domain/support/ReactorRuntimeTestSupport.java`
- Modify: `ai-agent-station-study-app/src/test/java/org/wwz/ai/test/spring/ai/AgentToolCollectionFactoryTest.java`

- [ ] **Step 1: Add failing executor wiring assertions for `taskExecutor`**

```java
@Test
public void shouldExposeTaskExecutorAlongsideExistingManagedExecutors() {
    AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    context.register(AgentExecutorConfiguration.class);

    try {
        context.refresh();

        Executor taskExecutor = context.getBean(AgentExecutorNames.TASK_EXECUTOR, Executor.class);
        Executor toolExecutor = context.getBean(AgentExecutorNames.TOOL_EXECUTOR, Executor.class);
        Executor llmExecutor = context.getBean(AgentExecutorNames.LLM_EXECUTOR, Executor.class);

        Assert.assertNotNull(taskExecutor);
        Assert.assertNotNull(toolExecutor);
        Assert.assertNotNull(llmExecutor);
        Assert.assertNotSame(taskExecutor, toolExecutor);
    } finally {
        context.close();
    }
}
```

- [ ] **Step 2: Add failing child tool-collection isolation regression**

```java
@Test
public void shouldBuildParallelTaskToolCollectionWithIndependentTaskScopedState() {
    ToolCollection parent = factory.buildForPlanSolve(buildAgentContext(), buildAgentRequest("docs"));
    parent.setCurrentTask("父任务");
    parent.setDigitalEmployees(JSON.parseObject("{\"file_tool\":\"员工A\"}"));

    AgentContext childContext = buildAgentContext();
    ToolCollection child = factory.buildForParallelTask(childContext, buildAgentRequest("docs"), parent);

    Assert.assertNotSame(parent, child);
    Assert.assertNotSame(parent.getTool("file_tool"), child.getTool("file_tool"));
    Assert.assertEquals("父任务", child.getCurrentTask());
    child.setCurrentTask("子任务");
    Assert.assertEquals("父任务", parent.getCurrentTask());
}
```

- [ ] **Step 3: Add failing nested-concurrency execution-path regression**

```java
@Test
public void shouldApplyPlannerParallelLimitOnRealPlanSolveExecutionPath() throws Exception {
    RecordingExecutor taskExecutor = new RecordingExecutor("task");
    RecordingExecutor toolExecutor = new RecordingExecutor("tool");
    ReactorRuntimeDependencies runtime = runtimeWithExecutors(taskExecutor, toolExecutor);
    ReactorConfig reactorConfig = reactorConfigWithPlannerLimits(10, 2);

    Step2PlanExecuteNode node = new TestableStep2PlanExecuteNode(
            reactorConfig,
            planningReturning("任务A<sep>任务B<sep>任务C", "finish"),
            summaryReturning("done")
    );

    node.apply(buildRequest(), dynamicContextWithRuntime(runtime));

    Assert.assertEquals(3, taskExecutor.getSubmittedCount());
    Assert.assertTrue(taskExecutor.getMaxConcurrentRunning() <= 2);
}
```

- [ ] **Step 4: Add failing state reduction regression**

```java
@Test
public void shouldReduceParentStateBySeverityInsteadOfLastWriterWins() {
    Assert.assertEquals(AgentState.ERROR, Step2PlanExecuteNode.reduceState(
            AgentState.FINISHED,
            List.of(AgentState.FINISHED, AgentState.ERROR, AgentState.FINISHED)));
    Assert.assertEquals(AgentState.IDLE, Step2PlanExecuteNode.reduceState(
            AgentState.FINISHED,
            List.of(AgentState.FINISHED, AgentState.IDLE)));
}
```

- [ ] **Step 5: Add failing artifact-view regression**

```java
@Test
public void shouldNotRequireManualMergeOfChildProductFileViewsWhenRegistryIsShared() throws Exception {
    AgentContext parent = parentContext();
    AgentContext child = parent.forkForParallelTask("task-a");

    ToolArtifactSource source = ToolArtifactSource.builder()
            .requestId(parent.getRequestId())
            .sessionId(parent.getSessionId())
            .toolCallId("tool-call-1")
            .toolName("file_tool")
            .build();

    child.registerGeneratedArtifact(source, visibleFile("a.md"));

    Assert.assertEquals(1, parent.getVisibleArtifactFiles().size());
    Assert.assertTrue(parent.getProductFiles().isEmpty());
}
```

- [ ] **Step 6: Run the focused tests and confirm they fail**

Run:

```bash
mvn test -pl ai-agent-station-study-app -Dtest=AgentExecutorConfigurationTest,AgentToolCollectionFactoryTest,PlanSolveNestedConcurrencyHardeningTest -DskipTests=false
```

Expected:

- `TASK_EXECUTOR` bean not found
- `ReactorRuntimeDependencies` missing `taskExecutor`
- `ReactorConfig` missing `plannerMaxParallelTasks`
- `AgentContext` missing `forkForParallelTask`
- `AgentToolCollectionFactory` missing `buildForParallelTask`
- `Step2PlanExecuteNode` missing真实限流/状态归并辅助方法

- [ ] **Step 7: Commit**

```bash
git add ai-agent-station-study-app/src/test/java/org/wwz/ai/test/domain/AgentExecutorConfigurationTest.java ai-agent-station-study-app/src/test/java/org/wwz/ai/test/domain/PlanSolveNestedConcurrencyHardeningTest.java ai-agent-station-study-app/src/test/java/org/wwz/ai/test/domain/support/ReactorRuntimeTestSupport.java ai-agent-station-study-app/src/test/java/org/wwz/ai/test/spring/ai/AgentToolCollectionFactoryTest.java
git commit -m "test: lock plansolve nested concurrency regressions"
```

## Task 2: Introduce Dedicated Task Executor and Planner Parallelism Wiring

**Files:**
- Modify: `ai-agent-station-study-types/src/main/java/org/wwz/ai/types/agent/config/AgentExecutorNames.java`
- Modify: `ai-agent-station-study-types/src/main/java/org/wwz/ai/types/agent/config/AgentExecutorProperties.java`
- Modify: `ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/reactor/config/ReactorConfig.java`
- Modify: `ai-agent-station-study-app/src/main/java/org/wwz/ai/config/AgentExecutorConfiguration.java`
- Modify: `ai-agent-station-study-app/src/main/java/org/wwz/ai/config/reactor/ReactorRuntimeAutoConfiguration.java`
- Modify: `ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/runtime/ReactorRuntimeDependencies.java`
- Modify: `ai-agent-station-study-app/src/test/java/org/wwz/ai/test/domain/support/ReactorRuntimeTestSupport.java`
- Modify: `ai-agent-station-study-app/src/test/java/org/wwz/ai/test/domain/AgentExecutorConfigurationTest.java`

- [ ] **Step 1: Add `TASK_EXECUTOR` constant**

```java
public static final String TASK_EXECUTOR = "agentTaskExecutor";
```

- [ ] **Step 2: Extend executor properties with dedicated task pool only**

```java
private Pool task = Pool.taskDefault();

public static Pool taskDefault() {
    Pool pool = new Pool();
    pool.setCorePoolSize(4);
    pool.setMaxPoolSize(8);
    pool.setQueueCapacity(50);
    pool.setKeepAliveSeconds(60L);
    pool.setRejectPolicy("AbortPolicy");
    pool.setThreadNamePrefix("agent-task-");
    return pool;
}
```

- [ ] **Step 3: Add `plannerMaxParallelTasks` to `ReactorConfig`**

```java
@Value("${autobots.autoagent.planner.max_parallel_tasks:4}")
private Integer plannerMaxParallelTasks;
```

- [ ] **Step 4: Register `taskExecutor` bean in Spring configuration**

```java
@Bean(name = AgentExecutorNames.TASK_EXECUTOR)
public Executor agentTaskExecutor(AgentExecutorProperties properties) {
    return buildExecutor(properties.getTask());
}
```

- [ ] **Step 5: Wire `taskExecutor` into runtime dependencies**

```java
@Qualifier(AgentExecutorNames.TASK_EXECUTOR) Executor taskExecutor,
```

```java
.taskExecutor(taskExecutor)
```

```java
Executor taskExecutor;

public Executor requireTaskExecutor() {
    return Objects.requireNonNull(taskExecutor, "taskExecutor must not be null");
}
```

- [ ] **Step 6: Update test runtime support to provide same-thread `taskExecutor` and planner parallelism defaults**

```java
ReflectionTestUtils.setField(reactorConfig, "plannerMaxParallelTasks", 2);

return ReactorRuntimeDependencies.builder()
        .reactorConfig(reactorConfig)
        .llmExecutor(sameThreadExecutor)
        .taskExecutor(sameThreadExecutor)
        .toolExecutor(sameThreadExecutor)
        .heartbeatScheduler(new ConcurrentTaskScheduler())
        .build();
```

- [ ] **Step 7: Run focused tests and confirm executor/config wiring passes**

Run:

```bash
mvn test -pl ai-agent-station-study-app -Dtest=AgentExecutorConfigurationTest -DskipTests=false
```

Expected:

- PASS

- [ ] **Step 8: Commit**

```bash
git add ai-agent-station-study-types/src/main/java/org/wwz/ai/types/agent/config/AgentExecutorNames.java ai-agent-station-study-types/src/main/java/org/wwz/ai/types/agent/config/AgentExecutorProperties.java ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/reactor/config/ReactorConfig.java ai-agent-station-study-app/src/main/java/org/wwz/ai/config/AgentExecutorConfiguration.java ai-agent-station-study-app/src/main/java/org/wwz/ai/config/reactor/ReactorRuntimeAutoConfiguration.java ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/runtime/ReactorRuntimeDependencies.java ai-agent-station-study-app/src/test/java/org/wwz/ai/test/domain/support/ReactorRuntimeTestSupport.java ai-agent-station-study-app/src/test/java/org/wwz/ai/test/domain/AgentExecutorConfigurationTest.java
git commit -m "feat: add plansolve task executor and planner parallel config"
```

## Task 3: Add Lightweight Child Context, Child Tool Collection, and Minimal Run-State Hardening

**Files:**
- Modify: `ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/AgentContext.java`
- Modify: `ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolCollection.java`
- Modify: `ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java`
- Modify: `ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/AgentRunState.java`
- Modify: `ai-agent-station-study-app/src/test/java/org/wwz/ai/test/spring/ai/AgentToolCollectionFactoryTest.java`
- Modify: `ai-agent-station-study-app/src/test/java/org/wwz/ai/test/domain/PlanSolveNestedConcurrencyHardeningTest.java`

- [ ] **Step 1: Add `forkForParallelTask()` to `AgentContext`**

```java
public AgentContext forkForParallelTask(String task) {
    AgentContext child = AgentContext.builder()
            .requestId(requestId)
            .sessionId(sessionId)
            .query(query)
            .task(task)
            .printer(printer)
            .toolCollection(null)
            .runtimeDependencies(runtimeDependencies)
            .dateInfo(dateInfo)
            .productFiles(new ArrayList<>(productFiles == null ? List.of() : productFiles))
            .isStream(isStream)
            .streamMessageType(streamMessageType)
            .sopPrompt(sopPrompt)
            .basePrompt(basePrompt)
            .historyDialogue(historyDialogue)
            .agentType(agentType)
            .toolArtifactRegistry(toolArtifactRegistry)
            .executionRecorder(executionRecorder)
            .agentRunState(agentRunState)
            .taskProductFiles(new ArrayList<>())
            .templateType(templateType)
            .build();
    return child;
}
```

- [ ] **Step 2: Add task-scoped state copy to `ToolCollection`**

```java
public void copyTaskScopedStateTo(ToolCollection target) {
    target.setCurrentTask(this.currentTask);
    target.setDigitalEmployees(this.digitalEmployees == null
            ? null
            : JSON.parseObject(this.digitalEmployees.toJSONString()));
}
```

- [ ] **Step 3: Add child tool-collection build path in factory**

```java
public ToolCollection buildForParallelTask(AgentContext childContext,
                                           AgentRequest request,
                                           ToolCollection parentToolCollection) {
    ToolCollection child = buildForPlanSolve(childContext, request);
    if (parentToolCollection != null) {
        parentToolCollection.copyTaskScopedStateTo(child);
    }
    return child;
}
```

- [ ] **Step 4: Harden `AgentRunState` so concurrent child tasks do not rely on shared fallback fields**

```java
public void markExecutionPosition(String agentName, Integer stepNo) {
    currentAgentNameHolder.set(agentName);
    currentStepNoHolder.set(stepNo);
}

public void bindCurrentLlmInvocationId(Long llmInvocationId) {
    currentLlmInvocationIdHolder.set(llmInvocationId);
}

public void clearCurrentLlmInvocationId() {
    currentLlmInvocationIdHolder.remove();
}

public String getCurrentAgentName() {
    return currentAgentNameHolder.get();
}

public Integer getCurrentStepNo() {
    return currentStepNoHolder.get();
}

public Long getCurrentLlmInvocationId() {
    return currentLlmInvocationIdHolder.get();
}
```

说明：

- `runId`、`runUid`、`nextLlmInvocationSeq`、`toolInvocationIdByToolCallId` 仍是共享 run 级事实。
- 并发 child task 下不再依赖共享 fallback 字段读取“当前 agent / step / llm invocation”。

- [ ] **Step 5: Run focused child-context and run-state tests**

Run:

```bash
mvn test -pl ai-agent-station-study-app -Dtest=AgentToolCollectionFactoryTest,PlanSolveNestedConcurrencyHardeningTest -DskipTests=false
```

Expected:

- PASS

- [ ] **Step 6: Commit**

```bash
git add ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/AgentContext.java ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolCollection.java ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/AgentRunState.java ai-agent-station-study-app/src/test/java/org/wwz/ai/test/spring/ai/AgentToolCollectionFactoryTest.java ai-agent-station-study-app/src/test/java/org/wwz/ai/test/domain/PlanSolveNestedConcurrencyHardeningTest.java
git commit -m "feat: add child context and harden shared run state"
```

## Task 4: Rework `Step2PlanExecuteNode` to Use Real Limit, Child Results, and Deterministic State Reduction

**Files:**
- Create: `ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/planexecute/step/model/SubTaskExecutionResult.java`
- Modify: `ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/planexecute/step/Step2PlanExecuteNode.java`
- Modify: `ai-agent-station-study-app/src/test/java/org/wwz/ai/test/domain/PlanSolveNestedConcurrencyHardeningTest.java`

- [ ] **Step 1: Add minimal `SubTaskExecutionResult` record**

```java
public record SubTaskExecutionResult(
        String task,
        String resultText,
        List<Message> newMessages,
        AgentState finalState
) {
}
```

- [ ] **Step 2: Build child executor results from child executor memory delta only**

```java
private SubTaskExecutionResult buildSubTaskExecutionResult(String task,
                                                           ExecutorAgent slaveExecutor,
                                                           int childMemoryIndex,
                                                           String taskResult) {
    return new SubTaskExecutionResult(
            task,
            taskResult,
            new ArrayList<>(slaveExecutor.getMemory().getMessages()
                    .subList(childMemoryIndex, slaveExecutor.getMemory().size())),
            slaveExecutor.getState()
    );
}
```

- [ ] **Step 3: Add real batch-based parallel execution that consumes `plannerMaxParallelTasks`**

```java
private String executeParallelTasks(AgentContext agentContext,
                                    AgentRequest requestParameter,
                                    ExecutorAgent parentExecutor,
                                    List<String> planningResults) {
    int maxParallelTasks = Optional.ofNullable(reactorConfig.getPlannerMaxParallelTasks())
            .filter(limit -> limit > 0)
            .orElse(1);
    List<String> resultTexts = new ArrayList<>();
    List<AgentState> childStates = new ArrayList<>();
    Executor taskExecutor = resolveTaskExecutor(agentContext);

    for (int start = 0; start < planningResults.size(); start += maxParallelTasks) {
        int end = Math.min(start + maxParallelTasks, planningResults.size());
        List<String> batch = planningResults.subList(start, end);
        List<CompletableFuture<SubTaskExecutionResult>> futures = new ArrayList<>(batch.size());

        for (String task : batch) {
            AgentContext childContext = agentContext.forkForParallelTask(task);
            ToolCollection childTools = agentToolCollectionFactory.buildForParallelTask(
                    childContext, requestParameter, agentContext.getToolCollection());
            childContext.setToolCollection(childTools);

            ExecutorAgent slaveExecutor = new ExecutorAgent(childContext);
            slaveExecutor.setState(parentExecutor.getState());
            slaveExecutor.getMemory().clear();
            slaveExecutor.getMemory().addMessages(parentExecutor.getMemory().getMessages());

            futures.add(AgentExecutorSupport.supplyAsync(taskExecutor, "planSolveExecutorTask", () -> {
                int childMemoryIndex = slaveExecutor.getMemory().size();
                String taskResult = slaveExecutor.run(task);
                return buildSubTaskExecutionResult(task, slaveExecutor, childMemoryIndex, taskResult);
            }));
        }

        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
        for (CompletableFuture<SubTaskExecutionResult> future : futures) {
            SubTaskExecutionResult result = future.join();
            resultTexts.add(result.resultText());
            parentExecutor.getMemory().addMessages(result.newMessages());
            childStates.add(result.finalState());
        }
    }

    parentExecutor.setState(reduceState(parentExecutor.getState(), childStates));
    return String.join("\n", resultTexts);
}
```

- [ ] **Step 4: Add explicit parent state reduction helper**

```java
static AgentState reduceState(AgentState parentState, List<AgentState> childStates) {
    if (childStates == null || childStates.isEmpty()) {
        return parentState;
    }
    if (childStates.stream().anyMatch(state -> state == AgentState.ERROR)) {
        return AgentState.ERROR;
    }
    if (childStates.stream().anyMatch(state -> state == AgentState.IDLE)) {
        return AgentState.IDLE;
    }
    if (childStates.stream().allMatch(state -> state == AgentState.FINISHED)) {
        return AgentState.FINISHED;
    }
    return parentState;
}
```

- [ ] **Step 5: Replace old same-pool path with `taskExecutor` resolution**

```java
private Executor resolveTaskExecutor(AgentContext agentContext) {
    if (agentContext == null || agentContext.getRuntimeDependencies() == null) {
        return Runnable::run;
    }
    return agentContext.getRuntimeDependencies().requireTaskExecutor();
}
```

- [ ] **Step 6: Keep artifact aggregation semantic aligned with shared registry**

```java
// 不再执行：
// agentContext.getProductFiles().addAll(result.newProductFiles());
// agentContext.getTaskProductFiles().addAll(result.newTaskProductFiles());

// 文件来源仍由共享 registry 统一登记；父上下文最终展示读取 visible bindings。
```

- [ ] **Step 7: Run nested concurrency tests**

Run:

```bash
mvn test -pl ai-agent-station-study-app -Dtest=PlanSolveNestedConcurrencyHardeningTest -DskipTests=false
```

Expected:

- PASS

- [ ] **Step 8: Commit**

```bash
git add ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/planexecute/step/model/SubTaskExecutionResult.java ai-agent-station-study-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/planexecute/step/Step2PlanExecuteNode.java ai-agent-station-study-app/src/test/java/org/wwz/ai/test/domain/PlanSolveNestedConcurrencyHardeningTest.java
git commit -m "feat: harden plansolve nested concurrency execution path"
```

## Task 5: Add Real Regression Coverage for Nested Task + Tool Concurrency

**Files:**
- Modify: `ai-agent-station-study-app/src/test/java/org/wwz/ai/test/domain/PlanSolveExecutionLedgerIntegrationTest.java`
- Modify: `ai-agent-station-study-app/src/test/java/org/wwz/ai/test/domain/PlanSolveNestedConcurrencyHardeningTest.java`

- [ ] **Step 1: Add a ledger-oriented regression that exercises outer task executor and inner tool executor together**

```java
@Test
public void shouldCompleteNestedTaskAndToolConcurrencyWithSeparatedExecutors() throws Exception {
    RecordingExecutor taskExecutor = new RecordingExecutor("task");
    RecordingExecutor toolExecutor = new RecordingExecutor("tool");
    ReactorRuntimeDependencies runtime = runtimeWithExecutors(taskExecutor, toolExecutor);

    Step2PlanExecuteNode node = buildNodeForNestedConcurrencyScenario(runtime, 2);
    node.apply(buildRequest(), dynamicContextWithRuntime(runtime));

    Assert.assertEquals(2, taskExecutor.getMaxConcurrentRunning());
    Assert.assertTrue(toolExecutor.getSubmittedCount() > 0);
    Assert.assertEquals(0, duplicatedVisibleArtifactCount(runtime));
}
```

- [ ] **Step 2: Add a regression that child execution does not mutate parent task-scoped state**

```java
@Test
public void shouldNotLeakChildTaskScopedWritesBackToParentToolCollection() throws Exception {
    AgentContext parent = parentContext();
    parent.getToolCollection().setCurrentTask("父任务");

    AgentContext child = parent.forkForParallelTask("子任务");
    ToolCollection childTools = factory.buildForParallelTask(child, request(), parent.getToolCollection());
    child.setToolCollection(childTools);
    child.getToolCollection().setCurrentTask("子任务运行时写入");

    Assert.assertEquals("父任务", parent.getToolCollection().getCurrentTask());
}
```

- [ ] **Step 3: Run existing PlanSolve ledger regressions**

Run:

```bash
mvn test -pl ai-agent-station-study-app -Dtest=PlanSolveExecutionLedgerIntegrationTest -DskipTests=false
```

Expected:

- PASS

- [ ] **Step 4: Run the combined targeted suite**

Run:

```bash
mvn test -pl ai-agent-station-study-app -Dtest=AgentExecutorConfigurationTest,AgentToolCollectionFactoryTest,PlanSolveNestedConcurrencyHardeningTest,PlanSolveExecutionLedgerIntegrationTest -DskipTests=false
```

Expected:

- PASS

- [ ] **Step 5: Commit**

```bash
git add ai-agent-station-study-app/src/test/java/org/wwz/ai/test/domain/PlanSolveExecutionLedgerIntegrationTest.java ai-agent-station-study-app/src/test/java/org/wwz/ai/test/domain/PlanSolveNestedConcurrencyHardeningTest.java
git commit -m "test: cover plansolve nested task and tool concurrency hardening"
```

## Self-Review

- Spec coverage:
  - 分池：Task 2、Task 4 覆盖。
  - 真实执行路径限流：Task 2、Task 4 覆盖。
  - 轻量上下文分叉：Task 3 覆盖。
  - child tool collection 任务态隔离：Task 1、Task 3、Task 5 覆盖。
  - 子任务结果 DTO 汇总：Task 4 覆盖。
  - artifact registry 单一事实源与兼容视图不手工回灌：Task 1、Task 4、Task 5 覆盖。
  - `AgentRunState` 最小硬化：Task 3 覆盖。
  - 父状态归并规则：Task 1、Task 4 覆盖。
  - 子任务继续执行 `generateDigitalEmployee()`：Task 3、Task 4 间接保留，不再单独用“是否调用某个方法”做假回归。
  - 不强制结果顺序稳定：已在设计决策中显式确认。
  - 不保证并发打印顺序稳定：已在设计决策中显式确认。
- Placeholder scan:
  - 已移除 `Assert.assertTrue(true)` 这类假断言。
  - 已移除只靠反射调用 helper 的伪限流验证，改为真实执行路径批次回归。
  - 已移除绕过 `ToolArtifactRegistry` 的 `productFiles/taskProductFiles addAll` 聚合方案。
- Type consistency:
  - `TASK_EXECUTOR`、`taskExecutor`、`requireTaskExecutor()` 命名统一。
  - `plannerMaxParallelTasks` 明确属于 `ReactorConfig`。
  - `forkForParallelTask()`、`buildForParallelTask()`、`SubTaskExecutionResult` 命名统一。

## Execution Handoff

Plan complete and saved to `docs/superpowers/plans/2026-05-10-plan-solve-nested-concurrency-minimal-hardening.md`. Two execution options:

**1. Subagent-Driven (recommended)** - I dispatch a fresh subagent per task, review between tasks, fast iteration

**2. Inline Execution** - Execute tasks in this session using executing-plans, batch execution with checkpoints

**Which approach?**
