# Tasks: 无状态工具契约收口与 RunControl 生命周期拆分

**Input**: Design documents from `/specs/026-stateless-tool-contract-convergence/`
**Prerequisites**: [plan.md](./plan.md), [spec.md](./spec.md)

**Tests**: 本特性在 [spec.md](./spec.md) 的 SC-001–SC-004 与 [plan.md](./plan.md) 的 Verification Plan 中明确要求「回归测试先行 + 精确 grep 计数验收」，因此 P0 全部为验证任务，P1 起再进实现；整体不采用严格 TDD，但 P0 必须在 P1 之前完成并跑红。

**Organization**: 任务按「先锁行为 → 再修回归 → 再纯清理」组织。P0–P1 是一个可独立发布的原子单元（含回归修复），P2–P6 是纯清理，可分批提交。

## Format: `[ID] [P?] [US?] Description`

- **[P]**: 可以并行执行（不同文件、无未完成前置依赖）
- **[US]**: 归属用户故事（US1–US5）
- 每个任务都显式列出真实文件路径与验证方式

---

## Phase 0: 回归测试先行（Blocking，必须先完成）

**Purpose**: 用测试锁住 `HEAD` 的正确行为，让 P1 的拆分「先红后绿」
**⚠️ CRITICAL**: 本阶段测试未跑红前，不开始 Phase 1

### Verification for US1

- [ ] T001 [US1] 新建 `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentControlIsolationTest.java`（放 app 模块：断言要调 `AgentDispatchTool.shouldSettleParentStream`，会触发 `@Slf4j` 静态初始化，只有 app 模块 classpath 能初始化，与同目录 `AgentToolPoolNestingHardeningTest` 的既有约束一致），用 JUnit 4，包含以下断言：
  - `childFinishRunMustNotCloseParentTurn`：经 `SubAgentContextFactory.create(parent, ...)` 建 child，对 child 调 `ExecutionLedgerRunSupport.finishRun(childContext, STATUS_SUCCESS, ...)`，断言 `parent.isTurnClosed() == false`
  - `parentFinishRunMustNotCloseChildTurn`：反向断言 `child.isTurnClosed() == false`
  - `childFinishRunMustNotSettleParentStream`：上述 child finish 后断言 `AgentDispatchTool.shouldSettleParentStream(parent) == false`
  - `sessionScopedStateMustStayShared`：断言 `parent.requireSessionTaskList() == child.requireSessionTaskList()` 且 `parent.requireBackgroundTasks() == child.requireBackgroundTasks()`
  - `spawnMustMaterializeParentSessionScopeEagerly`：**先**让 child 调 `requireSessionTaskList()` / `requireBackgroundTasks()`，再断言父的 `requireSessionTaskList().getListId()` 等于**父** sessionId（而非 `sub_<agentId>`），且父的 `requireBackgroundTasks()` 能命中自己注册的后台任务
  - `childInjectQueueMustNotReplaceParentQueue`：对 child 调 `bindPendingInjectQueue(SessionAgentMailboxHub.queue(sessionKey, agentId))`，断言 `parent.requirePendingInjects()` 仍是原实例（`assertNotSame`）
  - `parentInjectionMustRemainReachableAfterChildBind`：上述 bind 后向父队列 `offerInject(...)`，断言 `parent.drainPendingInjects()` 能取到
  - `backgroundTaskCancelMustNotKillParent`：child 经 `control().withCancellation(taskCancel)` 覆盖自己的令牌后，断言 `parent.isRunCancelled() == false`
  - `parentUserStopMustCancelChild`：父 `control().bindParentCancellation(userToken)` 后 `userToken.cancel("user_stop")`，断言 `child.isRunCancelled() == true`（`/stop` 杀得到嵌套子 Agent）
  - `taskStopAndUserStopMustBeIndependent`：同时覆盖 child 令牌 + 取消父令牌，断言两者互不影响（child 的 `isRunCancelled()` 只因父令牌为 true；取消 taskCancel 不影响父）
- [ ] T002 [US1] 在 `SubAgentControlIsolationTest` 中补 1 条 sibling 隔离断言：
  - `siblingSubAgentsMustNotShareInjectQueue`：连续 spawn 两个 child，各自 `bindPendingInjectQueue` 不同 mailbox，断言两个 child 的 `requirePendingInjects()` 是不同实例，且互不 drain 对方消息
- [ ] T003 [US1] 执行 `mvn -pl Cute-agent-app test -Dtest=SubAgentControlIsolationTest -DskipTests=false`，记录失败集合（预期至少 `childFinishRunMustNotCloseParentTurn`、`childFinishRunMustNotSettleParentStream`、`childInjectQueueMustNotReplaceParentQueue`、`spawnMustMaterializeParentSessionScopeEagerly`、`backgroundTaskCancelMustNotKillParent` 红）—— 证明测试真的抓到了回归
- [ ] T004 [US1] 执行 `mvn -pl Cute-agent-app test -Dtest=BackgroundStreamSettleTest,SendMessageResumeTest,AgentRunInjectDegradeTest -DskipTests=false`，确认基线全绿（这些测试在改动后必须仍绿）

**Checkpoint**: T003 已跑红且 T004 基线绿，P1 可以开始

---

## Phase 1: US1 — RunControl 拆分与回归修复（P1 🎯 MVP）

**Goal**: 按生命周期把控制面拆成 `SessionControl`（父子共享、eager 物化）+ `RunControl`（run 级独占、取消令牌链），修复 `turnClosed` / `pendingInjects` / `runCancellation` 三类跨 run 泄漏
**Independent Test**: `SubAgentControlIsolationTest` 全部断言绿 + `BackgroundStreamSettleTest` 等仍绿

### Implementation for US1

- [ ] T005 [US1] 新建 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/cancel/SessionControl.java`，只含两类会话级共享状态与其绑定/读取：
  - `SessionTaskListStore sessionTaskList`（`volatile` + `bindSessionTaskList` / `getSessionTaskList`）
  - `RuntimeBackgroundTaskRegistry backgroundTasks`（`volatile` + `bindBackgroundTasks` / `getBackgroundTasks`）
  - 保留 `withBackgroundTasks` / `withSessionTaskList` 流式写法（测试 builder 链在用，见 `BackgroundAgentLedgerStatusTest:187`、`SubAgentDispatchTest:182`、`SendMessageResumeTest:161`、`SubAgentParentToolUseIdTest:155`、`TaskOutputToolTest:45,66,98`）
  - 类注释写清不变量：「本类实例被父 Agent 与子 Agent 共享；**必须由 spawn 方用父 sessionKey eager 物化**，因为子 Agent 的 sessionId 是 `sub_<agentId>`，惰性补建会把子 key 绑进共享面」
  - **并发约束**：`bindSessionTaskList` / `bindBackgroundTasks` 与对应的「读-判-建」必须以 **`SessionControl` 实例自身**为 monitor（`synchronized (this)` 包住 check-then-act），不能依赖 `AgentContext.requireXxx()` 上的 `synchronized` —— 父与子是两个不同的 `AgentContext` 对象，各自的 monitor 互不覆盖，双检锁会失效（评审 finding：父线程与后台子线程同时看到 null，各建一个 store，后写覆盖前写，两个 Todo 表静默分叉）。`requirePendingInjects` 已有的 `synchronized (this)` 双检锁是正确写法，照它对齐
- [ ] T006 [US1] 改写 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/cancel/RunControl.java`：
  - 删除 `sessionTaskList` / `backgroundTasks` 字段、`bindSessionTaskList` / `bindBackgroundTasks` / `getSessionTaskList` / `getBackgroundTasks` / `withSessionTaskList` / `withBackgroundTasks`
  - `runCancellation` 改为**令牌链**：新增 `volatile RunCancellation parentCancellation`（只读引用）+ 保留 `volatile RunCancellation ownCancellation`
    - `isCancelled()` → `ownCancellation != null && ownCancellation.isCancelled()` **或** `parentCancellation != null && parentCancellation.isCancelled()`
    - `getCancelReason()` → 取先满足的那个的 reason
    - `registerAbort(hook)` → 同时注册到 own 与 parent 两个令牌（保证任一侧 cancel 都能中止在途工作），返回的注销句柄同时从两者移除
    - `bindCancellation(cancellation)` 语义改为「覆盖 own」；新增 `bindParentCancellation(cancellation)` 只写 parent 字段
    - `withCancellation(cancellation)` 保留（覆盖 own），新增 `withParentCancellation(cancellation)`
    - `getCancellation()` 返回 own（无则返回 parent），保持既有调用方行为
  - 保留 `turnClosed`（run 级独占）、`pendingInjects`（run 级独占，含 `requirePendingInjects` / `offerInject` / `drainPendingInjects` / `bindPendingInjectQueue`）
  - 更新类注释：明确「本类是 run 级独占，父子各一份；会话级共享状态在 `SessionControl`；取消语义由令牌链表达，父 stop 透传到子，子任务令牌不误伤父」
- [ ] T007 [US1] 改写 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/AgentContext.java`：
  - 新增字段 `@Builder.Default SessionControl sessionControl = new SessionControl()` + `public synchronized SessionControl sessionControl()`（含 null 补建）
  - `control` 字段改为 `@Builder.Default RunControl control = new RunControl()`，`control()` 保持签名不变
  - `requireSessionTaskList()` / `requireBackgroundTasks()` 内部改调 `sessionControl()`（保留 `synchronized`，`resolveTasklistPersistence()` 位置不变）
  - `isRunCancelled` / `getRunCancelReason` / `getRunCancellation` / `registerRunAbort` / `isTurnClosed` / `markTurnClosed` / `bindPendingInjectQueue` / `requirePendingInjects` / `offerInject` / `drainPendingInjects` 全部保持公开签名不变，内部改调 `control()`
  - `forkForParallelTask()` 的 `.control(control())` 改为 `.control(control()).sessionControl(sessionControl())`
  - 删除第 35 行已孤立的 `import java.util.concurrent.atomic.AtomicBoolean;`
- [ ] T008 [US1] 改写 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentContextFactory.java:106`：
  - 保留 HEAD 的 **eager 物化**（这两行不能改成惰性）：`.sessionTaskList(parent.requireSessionTaskList())`、`.backgroundTasks(parent.requireBackgroundTasks())`，在 builder 前先取，再经 `.sessionControl(...)` 传入
  - `.control(parent.control())` → `.control(new RunControl().withParentCancellation(parent.getRunCancellation()))`
  - 更新注释：说明「会话级 eager 物化防子 key 污染；run 级的 turnClosed/injects 必须独立；父令牌经 parentCancellation 透传，/stop 仍杀得到子 Agent」
- [ ] T009 [US1] 改写 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRunner.java`：
  - `:240` `childContext.control().bindCancellation(cancellationOverride)` 保持调用形态，但语义已变为「覆盖 own」（后台任务级令牌不再顶掉父令牌）
  - `:252` `childContext.bindPendingInjectQueue(SessionAgentMailboxHub.queue(...))` 保持不变（子 Agent 用自己的 mailbox，现在安全了）
  - `:651` `parent.control().getBackgroundTasks()` → `parent.sessionControl().getBackgroundTasks()`
- [ ] T010 [US1] 改写 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/cancel/ActiveAgentRunRegistry.java:166`：`agentContext.control().bindCancellation(run.getCancellation())` → `agentContext.control().bindParentCancellation(run.getCancellation())`（用户 stop 令牌是「外部注入的父令牌」语义；保留 `bindPendingInjectQueue` 调用不变）
- [ ] T011 [US1] 检索并修正所有 `.control(new RunControl()...)` 的测试构造点（15 处已知），凡是用 `withBackgroundTasks` 的改为 `new SessionControl().withBackgroundTasks(registry)`；凡是用 `withCancellation` 的保持 `RunControl`：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SendMessageResumeTest.java:161`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SubAgentParentToolUseIdTest.java:155`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/TaskOutputToolTest.java:45,66,98`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/BackgroundAgentLedgerStatusTest.java:187`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentDispatchTest.java:182`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/llm/LlmInvocationLedgerTest.java:210`（withCancellation，不改）
  - `Cute-agent-app/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ReActCancellationBoundaryTest.java:21,36`（不改）
  - `Cute-agent-app/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipelineCancellationTest.java:26,81`（不改）
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/GraalJsCodeModeExecutorTest.java:334`（不改）
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/StreamResponseHandlerTest.java:352,382`（不改）
- [ ] T012 [US1] 执行 `mvn -pl Cute-agent-domain -am compile -DskipTests`，修掉所有编译错误
- [ ] T013 [US1] 执行 `mvn -pl Cute-agent-app test -Dtest=SubAgentControlIsolationTest -DskipTests=false`，确认全部断言绿
- [ ] T014 [US1] 执行 `mvn -pl Cute-agent-domain -am test -DskipTests=false` + `mvn -pl Cute-agent-app test -Dtest=*BoundaryTest,BackgroundStreamSettleTest,SendMessageResumeTest,AgentRunInjectDegradeTest -DskipTests=false`，确认 domain 全量回归 + 三个流式基线测试绿

**Checkpoint**: US1 完成 —— 三类回归修复，`sessionTaskList` / `backgroundTasks` 共享语义不退化，`/stop` 与 `TaskStop` 双向语义由令牌链保证。这是一个可独立提交的原子单元。

---

## Phase 2: US2 — 删除 44 份旧签名 stub 与 null-context 失败路径

**Goal**: `BaseTool` 不再保留无 context 的 `execute(Object)`；`context == null` 检查从 37 个工具的活跃路径上消失
**Independent Test**: `grep -rc "return execute(input, null);" Cute-agent-domain/src/main/java` == 0；domain + app 全量回归绿

### Verification for US2

- [ ] T015 [US2] 在 `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/subagent/StatelessToolSharingTest.java` 扩充 1 条目录级断言：扫描 `org.wwz.ai.domain.agent.runtime.tool` 下所有 `BaseTool` 实现，断言没有任何类声明 `public Object execute(Object)` 单参方法（与既有 `noToolShouldHoldAnAgentContextField` 同风格，用 `getDeclaredMethod` + `NoSuchMethodException`）
- [ ] T015b [US2] 加固既有 `noToolShouldHoldAnAgentContextField` 扫描的三个盲区（评审 finding：现扫描只看 `getDeclaredFields()` 的私有字段，看不见其他形态的 context 缓存）：
  1. 沿 `getSuperclass()` 链上溯，基类字段也要扫
  2. 命中 `ThreadLocal<AgentContext>` / `AtomicReference<AgentContext>` 等包装类型同样算违规（不能只匹配字段类型恰好是 `AgentContext.class`）
  3. static 字段显式列为违规而不是跳过（工具是单例共享，static 缓存 context 比实例字段更隐蔽）
  - `ToolCollection` 仍显式豁免并在注释里写明豁免理由（它是容器不是工具）
- [ ] T016 [US2] 修正 24 处测试中的 1-arg 调用，改为显式传 `AgentContext`：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/common/docgen/DocToolRemoteProtocolTest.java`（13 处 `tool.execute(ToolArgs.map(...))`）：复用文件内已有的 context 构造样板；若某用例原本就断言「无 context 时报错」，改为断言新的明确错误文案
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/WebSearchToolQueryValidationTest.java`（3 处）：该测试的语义是「query 校验必须先于依赖解析」，改为构造带 `runtimeDependencies` 的 context，仍断言 `query 至少 2 个字符`（校验仍在依赖解析前，语义不变）
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/openui/GetUiComponentsToolTest.java:30`：`new GetUiComponentsTool().execute(Map.of())` → 传 context
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SessionSearchToolTest.java`：已传 context，确认无需改
- [ ] T017 [US2] 修正 `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/DeferredLocalToolCallTest.java:53` 与 `ToolSearchBridgeTest.java:70` 的 1-arg `executeResolved` 调用（这两处同时是 P5 的死 overload 调用方，一并处理）

### Implementation for US2

- [ ] T018 [US2] 改写 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/BaseTool.java`：
  - 删除 `Object execute(Object input);` 抽象方法
  - `getDescription(AgentContext)` / `toParams(AgentContext)` 的 no-context 重载：**删除** `getDescription()` / `toParams()` 不再是接口方法。改为接口只保留 `getName()`、`getDescription(AgentContext)`、`toParams(AgentContext)`、`execute(Object, AgentContext)`
  - 更新类注释，写清「工具必须无状态；所有运行时信息从 context 参数取」
- [ ] T019 [US2] 删除 44 个工具文件中的 1-arg `execute(Object)` 覆写（每个文件删约 6 行：方法签名 + 注释 + `return execute(input, null);`）：
  - `browser/AgentBrowserTool.java`、`browser/BrowserTool.java`、`cli/HostCliTool.java`、`codemode/CodeModeTool.java`
  - `common/AgentDispatchTool.java`、`common/canvas/CanvasPublishTool.java`、`common/CodeExecutionTool.java`、`common/CodeInterpreterTool.java`、`common/DataAnalysisTool.java`、`common/DeepSearchTool.java`、`common/doc/AbstractDocRemoteTool.java`、`common/ImageGenerationTool.java`、`common/MemoryTool.java`、`common/MultiModalAgent.java`、`common/SessionSearchTool.java`、`common/WebFetchTool.java`、`common/WebSearchTool.java`
  - `common/mcp/`：`ListMcpResourcesTool.java`、`ReadMcpResourceTool.java`、`ToolCallTool.java`、`ToolDescribeTool.java`、`ToolSearchTool.java`
  - `common/openui/GetUiComponentsTool.java`
  - `common/planmode/`：`AskUserQuestionTool.java`、`EnterPlanModeTool.java`、`ExitPlanModeTool.java`、`RequestDesktopControlTool.java`、`SendMessageTool.java`、`TaskCreateTool.java`、`TaskGetTool.java`、`TaskListTool.java`、`TaskOutputTool.java`、`TaskStopTool.java`、`TaskUpdateTool.java`、`TodoWriteTool.java`
  - `common/shell/BashTool.java`、`common/skill/SkillsSearchTool.java`、`common/skill/SkillViewTool.java`
  - `workspace/`：`WorkspaceEditTool.java`、`WorkspaceGlobTool.java`、`WorkspaceGrepTool.java`、`WorkspaceListTool.java`、`WorkspaceReadTool.java`、`WorkspaceWriteTool.java`
- [ ] T020 [US2] 删除上述工具中 `if (context == null) return failure("... 无 AgentContext", ..., "no context")` 及其 `@SuppressWarnings` 调整；保留必要的 `requireCuteConfig(context)` 风格 null 检查（它抛 `IllegalStateException`，语义是「装配错误」而非「调用方用错签名」，且有 catch 兜底）
- [ ] T020b [US2] 修正 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/ImageGenerationTool.java:101` 的 NPE：catch 块里 `context.getRequestId()` 无 null 保护，而 `requireKernel(context)` 在 context 为 null 时抛 `IllegalStateException`，于是 catch 内二次抛 NPE，`buildFailurePayload` 永远返回不到。改为 `context == null ? "unknown" : context.getRequestId()`（与 `CodeExecutionTool:158` 的既有写法对齐）
- [ ] T021 [US2] 删除 `BaseTool.getDescription()` / `toParams()` 的 no-context 默认实现后，修正所有调用点改为传 context：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ReActAgent.java:252`（已传）
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java:451`（已传）
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmRequestAssembler.java`（已传）
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmPromptShapeFactory.java:77,79`（已传）
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/TokenCounter.java:263,275,278,387,390`（已传）
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/deferred/DeferredToolCatalog.java:59` 与 `DeferredToolEntry.java:66` —— 这两处是 P4 的改造点，本期先传 `null` 占位并加 `TODO` 注释指向 T030，避免编译断裂
- [ ] T022 [US2] 执行 `mvn -pl Cute-agent-domain -am compile -DskipTests`，修掉连锁编译错误
- [ ] T023 [US2] 执行 `mvn -pl Cute-agent-domain -am test -DskipTests=false`，确认 domain 全绿
- [ ] T024 [US2] 执行 `mvn -pl Cute-agent-app test -Dtest='*BoundaryTest' -DskipTests=false`，确认边界守卫全绿
- [ ] T025 [US2] 分两个模块执行 app 层工具测试（注意 `BrowserToolBskBackendTest` / `BrowserToolBskSurfaceTest` 在 domain 模块）：
  - `mvn -pl Cute-agent-app test -Dtest=AgentToolPoolNestingHardeningTest,StatelessToolSharingTest,MultiModalAgentToolTest,TaskOutputToolTest,SendMessageResumeTest -DskipTests=false`
  - `mvn -pl Cute-agent-domain test -Dtest=BrowserToolBskBackendTest,BrowserToolBskSurfaceTest -DskipTests=false`
  - 确认全绿

**Checkpoint**: US2 完成 —— `grep -rc "return execute(input, null);"` 归零，`grep -rn "无 AgentContext"` 归零

---

## Phase 3: US3 — 收敛 8 处依赖解析样板

**Goal**: 工具不再各自复制「从 runtimeDependencies 取可选依赖」的 null 检查
**Independent Test**: `grep -rn "resolveSubAgentRunner|resolveActiveAgentRunRegistry|resolveSubAgentRegistry|resolvePlanArtifactStore" Cute-agent-domain/src/main/java` 归零

### Implementation for US3

- [ ] T026 [P] [US3] 在 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/AgentContext.java` 新增 3 个语义化 getter（放在 `control()` / `sessionControl()` 附近，与既有 facade 同区）：
  - `public SubAgentRunner subAgentRunner()` —— `runtimeDependencies == null ? null : getRuntimeDependencies().getOptionalSubAgentRunner()`
  - `public ActiveAgentRunRegistry activeAgentRunRegistry()` —— 同上取 `getOptionalActiveAgentRunRegistry()`
  - `public PlanArtifactStore planArtifactStore()` —— 同上取 `getOptionalPlanArtifactStore()`
  - 每个写清注释：「与 context 同源：装配期已挂到运行时依赖上；工具不再需要自己写 null 检查」
- [ ] T027 [P] [US3] 改写 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/AgentDispatchTool.java`：删除私有 `resolveSubAgentRunner` / `resolveSubAgentRegistry` / `resolveActiveAgentRunRegistry`（3 个），`buildDescription` / `buildParams` / `execute` 内改调 `context.subAgentRunner()` 与 `context.getRuntimeDependencies().getOptionalSubAgentRegistry()`
- [ ] T028 [P] [US3] 改写 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/SendMessageTool.java`：删除私有 `resolveSubAgentRunner` / `resolveActiveAgentRunRegistry`（2 个），改调 `agentContext.subAgentRunner()` / `agentContext.activeAgentRunRegistry()`
- [ ] T029 [P] [US3] 改写 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/EnterPlanModeTool.java` 与 `ExitPlanModeTool.java`：删除私有 `resolvePlanArtifactStore`（各 1 个），改调 `agentContext.planArtifactStore()`
- [ ] T030 [US3] 执行 `mvn -pl Cute-agent-domain -am compile -DskipTests` + `mvn -pl Cute-agent-domain -am test -DskipTests=false`

**Checkpoint**: US3 完成 —— 8 处样板归零。`SubAgentRegistry` 仍直接从 `runtimeDependencies` 取（只被 `AgentDispatchTool` 用一次，不值得单开 getter）

---

## Phase 4: US4 — deferred 工具目录 schema 执行期求值

**Goal**: deferred 目录不再缓存空 context 的参数 schema 快照
**Independent Test**: 新增测试断言 context-aware 工具在 deferred 路径下返回正确 schema

### Verification for US4

- [ ] T031 [US4] 在 `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/DeferredToolCatalogTest.java`（domain 模块）新增 1 条断言：构造一个覆写 `toParams(AgentContext)` 的桩工具（`context == null` 返回 `Map.of("stale", true)`，否则返回 `Map.of("fresh", true)`），经 `DeferredToolCatalog.localEntry(tool, "cute")` 入目录后，用带 context 的路径读取 schema，断言得到 `fresh` 而非 `stale`

### Implementation for US4

- [ ] T032 [US4] 改写 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/deferred/DeferredToolEntry.java`：
  - `parameters` 字段语义改为「惰性解析」：新增 `transient Function<AgentContext, Map<String, Object>> schemaResolver`，LOCAL 源时由 `local()` 工厂从 `tool` 构造
  - 新增 `getParameters(AgentContext context)` 重载：LOCAL 源且有 resolver 时按 context 求值并 `immutableCopy`；MCP 源或无 resolver 时回落既有 `parameters` 字段
  - `getParameters()` 无参重载保留（内部传 `null`），避免破坏既有调用方，但标注「仅用于无 context 的调试路径」
  - `description` 同理：LOCAL 源加 `getDescription(AgentContext)` 重载，执行期从 `tool.getDescription(context)` 取
- [ ] T032b [US4] 改写 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolCollection.java:244` 的 `denyIfNotWhitelisted(String name)`：增加 `AgentContext` 参数，改读传入的 context 而非实例字段 `agentContext`（当前 whitelist 判定用的 context 与实际执行的 context 可能不同：LTM fork / PlanSolve main pool / 子 Agent 三条路径都会重新绑定 collection），`executeResolved` 与 `execute` 内的调用点同步穿 `context` / `effective`
- [ ] T033 [US4] 改写 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/deferred/DeferredToolCatalog.java`：
  - `localEntry(tool, sourceName)` 不再调 `tool.toParams()` 拍快照，改传 resolver
  - `formatListingForToolSearchDescription()` 增加 `AgentContext` 参数重载（无参版传 `null` 保留），内部用 context 求值
  - `buildSearchText(entry)` 同步改吃 context-aware 描述
- [ ] T034 [US4] 改写调用方，全部改传 context：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/mcp/ToolDescribeTool.java`（`getParameters(context)` / `getDescription(context)`）
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/mcp/ToolSearchTool.java`（`catalog.formatListingForToolSearchDescription(context)`）
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java:459`（`moveLocalDeferredTools` 需接收 context）
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentToolFilter.java:133`（`copyCustomView` 需接收 context）
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/deferred/DeferredToolEntry.java:66`（`local()` 工厂自身）
  - 移除 T021 埋的 `TODO` 占位注释
- [ ] T035 [US4] 分两个模块执行（`DeferredToolCatalogTest` 在 domain，其余 4 个在 app）：
  - `mvn -pl Cute-agent-domain test -Dtest=DeferredToolCatalogTest -DskipTests=false`
  - `mvn -pl Cute-agent-app test -Dtest=DeferredLocalToolCallTest,ToolSearchBridgeTest,McpToolSearchAndNamePolicyTest,SubAgentDeferredToolPolicyTest -DskipTests=false`

**Checkpoint**: US4 完成 —— browser / Agent 未来进 deferred 名单也不会双 schema

---

## Phase 5: US5 — 纯删除（死 overload / identity wrapper / 死参数 / 死导入 / UI 未接线 API）

**Goal**: 删除所有零调用或零消费方的新增 API，还原无关注释噪音
**Independent Test**: 编译 0 错误 + `check:tokens` 0 违规 + UI 维持 2 失败基线

### Implementation for US5

- [ ] T036 [US5] 删除 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmRequestAssembler.java:96` 的 `buildToolDefinitions(ToolCollection)` 1-arg overload（唯一调用是自己转手传 null）
- [ ] T037 [US5] 删除 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolCollection.java` 的 `execute(String, Object)`（:167）与 `executeResolved(String, Object)`（:198）两个 1-arg overload；确认 `execute(name, input, context)` / `executeResolved(name, input, context)` 的 null-context 回落逻辑（`AgentContext effective = context != null ? context : agentContext`）保留
- [ ] T038 [US5] 修正 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/mcp/ToolCallTool.java:71`：`collection.executeResolved(result.name(), result.arguments())` 改为传 `context`（这是本 Phase 唯一的行为修正：deferred 工具此前静默拿 null）
- [ ] T039 [US5] 删除 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java` 的 `addStatelessTool` identity wrapper（:704，实体就是 `toolCollection.addTool(tool)`），67 处调用直接改为 `toolCollection.addTool(tool)`；用 IDE 级批量替换，不要手改
- [ ] T040 [US5] 删除 `AgentToolCollectionFactory.java` 五个方法的死参数 `AgentContext agentContext`：`registerPlanModeTools`(:479)、`registerWorkspaceTools`(:534)、`registerDocReadTools`(:556)、`registerDataPrepTools`(:588)、`registerSkillTools`(:737)，同步修正 6 处调用点（:213、:257、:261、:298、:316 及内部）
- [ ] T041 [US5] 删除 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/cancel/RunControl.java:175` 的 `withSessionTaskList`（零调用）；删除 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/AgentContext.java:512` 的 `getRunCancellation()` —— **先**把 `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/llm/LlmInvocationLedgerTest.java:258` 改用 `control().getCancellation()` 再删
- [ ] T042 [US5] 处理 `ui/src/lib/shikiTokens.ts` 的两个零消费方 API（二选一，推荐前者）：
  - **推荐**：把 `shouldUseSyntaxHighlighting` 接进 `KimiCodeFence.tsx:148` 与 `EditInlineDiffContent.tsx` 的 `shouldTokenizeCode` 判断前，让纯文本短路真正生效；`fg` / `bg` 在 `KimiCodeFence` 渲染 `<pre>` 时用作内联样式
  - **备选**：若不想改渲染，删除 `fg` / `bg` 字段与 `shouldUseSyntaxHighlighting` 导出，只保留 token 缓存
- [ ] T043 [US5] 还原 `ui/src/components/Dialogue/Timeline.tsx:660` 的 `TimelineTaskBlock` 无关注缩进重排（约 40 行），只保留 `DEEP_SEARCH_PREVIEW_ENTER` 常量替换这一处实质改动；用 `git diff` 核对 diff 行数从 82 降到 ≤ 45

### 前端回归修复（评审新增，深色模式可用性）

- [ ] T043a [US5] 修正 `ui/src/pages/WorkspaceImageGeneration/index.tsx:568–655` 的涂抹编辑器 overlay：该遮罩是 `bg-black/40` + `backdrop-blur-sm`（不随主题变化），但文字被改成 `text-[var(--color-text-on-accent)]` —— 该 token 在深色模式下是 `#0d1117`（近黑，见 `global.css:281`），导致工具条整体不可读。**改回字面白色系**（`text-white/90`、`text-white/50`、`text-white/80`），并在 `scripts/check-design-tokens.mjs` 的 `ALLOW` 中按「文件 + 行片段」登记理由：「遮罩底色固定为黑，不随主题翻转，on-accent token 在此处语义相反」。注意 `:373` / `:388` 两处在 `--color-danger` 填充按钮上，token 用法**正确，不要动**
- [ ] T043b [US5] 修正 `ui/src/components/ActionPanel/DeepSearchChapterPanel.tsx:39` 与 `ui/src/components/ActionPanel/SearchListRenderer.tsx:62,149`：外层卡片是硬编码 `bg-white`，内层块却用了 `--chat-surface-muted` / `--chat-surface-soft`（深色模式下是 `oklch(0.25/0.2 …)`，近黑），深色主题下近黑矩形叠在白卡上。把外层 `bg-white` 改为 `bg-[var(--chat-surface)]`，让两侧一起翻转
- [ ] T043c [US5] 修正 `motion-reduce` 守卫失效：`ui/src/components/ChatView/index.tsx:1850` 的 composer dock 用了 `motion-reduce:transform-none`，但 Tailwind v4 把 `y` / `hover:-translate-y-0.5` 编译成独立的 `translate` 属性，`transform: none` 挡不住。全部改为 `motion-reduce:translate-none`，涉及 5 个文件：
  - `ui/src/components/ChatView/index.tsx:1850`
  - `ui/src/components/FeaturedConversationCard.tsx:87,141`
  - `ui/src/pages/Home/WelcomeView.tsx:240`
  - `ui/src/pages/ToolCatalog/ToolCatalogList.tsx:134`
  - `ui/src/pages/ToolCatalog/ToolDetail.tsx:54`
- [ ] T043d [US5] 复核 `ui/src/global.css:2198` 给 `.kimi-diff-row` 加的 `content-visibility: auto; contain-intrinsic-size: auto 20px`：该规则会让行成为包含块，捕获内部 `position: sticky; left: 0` 的 `.kimi-diff-gutter`，横向滚动时行号不再跟随。二选一：把 `content-visibility` 移到外层 `.kimi-diff-scroll` 的**子行组**上并确认 gutter 仍是 sticky 目标的子元素，或直接撤掉这条优化（`auto 20px` 对换行长行的高度预估也不准，会致滚动条跳动）
- [ ] T043e [US5] 删除无状态化迁移遗留的死导入：`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java:4`、`cli/HostCliTool.java:3`、`codemode/CodeModeTool.java:3` 的 `import lombok.Setter;`（`@Setter` 已删，import 成了孤立项）；评估 `common/doc/AbstractDocRemoteTool.java:36` 的 `@Data`（已无任何非静态字段，注解失去意义）
- [ ] T043f [US5] 修复 `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/GraalJsCodeModeExecutorTest.java:439` 的常跳问题：本 diff 给 `reportsHeapExhaustionAsMemoryLimit` 加了 `Assume.assumeTrue(heapMb <= 512L)`，默认 JVM（maxMemory 通常远大于 512MB）下假设恒假，OOM → `CODE_MODE_MEMORY_LIMIT` 的分类断言从此不在默认回归里跑，回归时套件仍绿。二选一：
  - **推荐**：在 `Cute-agent-app/pom.xml` 的 surefire 里为该测试单开一个 `<execution>`，`<argLine>-Xmx384m</argLine>`，让假设恒真
  - **备选**：删掉 Assume，改为在小对象上构造可复现的内存分类路径（不真 OOM，只验证分类分支），并重命名测试以反映它不再验证真实堆耗尽

### Verification for US5

- [ ] T044 [US5] 执行 `mvn clean compile -DskipTests`，确认 0 错误
- [ ] T045 [US5] 执行 `mvn -pl Cute-agent-domain -am test -DskipTests=false` + `mvn -pl Cute-agent-app test -Dtest=*BoundaryTest -DskipTests=false`
- [ ] T046 [US5] 在 `ui/` 执行 `pnpm check:tokens`（确认 0 违规，含 T043a 新增的 ALLOW 条目）、`pnpm test`（确认维持 2 失败基线）、`pnpm lint`（确认无新增告警）
- [ ] T046a [US5] 前端深色模式目视验收（T043a/T043b/T043c 的必过项）：
  1. 深色主题打开 `WorkspaceImageGeneration` → 任选图片 → 「涂抹」：确认 overlay 头部「编辑 #N」、尺寸标注、清除/完成按钮、笔刷/橡皮 tab、笔刷粗细读数全部清晰可读（非近黑叠黑）
  2. 深色主题打开深搜章节面板与搜索结果列表：确认卡片内不再出现近黑矩形
  3. 系统开启「减弱动态效果」后打开对话：确认 composer dock 无 12px 位移残留、发送/停止行未被 dock 上缘裁切
  4. 长 unified diff 的 Edit 卡片在 nowrap 模式下横向滚动：确认行号 gutter 仍跟随（若 T043d 选择撤掉优化，此项自动通过）

**Checkpoint**: US5 完成 —— 所有死代码与未接线 API 清零

---

## Phase 6: 终局守卫与验收

**Purpose**: 把本次的清理成果固化成可重复执行的守卫，防止回退
**Independent Test**: 全部 grep 计数达标 + 全量编译测试通过

### Implementation for Final Guard

- [ ] T047 在 `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/subagent/StatelessToolSharingTest.java` 补 1 条控制面生命周期断言：经 `SubAgentContextFactory.create()` 构造父子上下文，断言 `child.sessionControl() == parent.sessionControl()` 且 `child.control() != parent.control()`（把 US1 的修复固化为长期守卫，防回归）
- [ ] T048 在 `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/subagent/StatelessToolSharingTest.java` 的目录扫描断言中追加：`BaseTool` 接口的 `getDeclaredMethods()` 中不得出现 `execute(Object)` 单参重载（T015 的行为锁升级为类型锁）- [ ] T049 [P] 在 `specs/026-stateless-tool-contract-convergence/` 补一份 `KNOWN-FIXES.md`，记录本轮三个「已核实、勿凭记忆改」的事实：
  1. `RunControl` / `SessionControl` 的共享边界（run 级 vs 会话级）及拆分理由
  2. `ToolIsolation` / `ContextScopedTool` 已删除，工具必须无状态；`AgentToolCollectionFactory` 不再有 context binder
  3. deferred 目录的 schema 是执行期求值，不是注册期快照

### Verification for Final Guard（全部为精确 grep / 命令验收）

- [ ] T050 执行 `grep -rc "return execute(input, null);" Cute-agent-domain/src/main/java`，期望输出 0
- [ ] T051 执行 `grep -rn "无 AgentContext" Cute-agent-domain/src/main/java`，期望输出 0
- [ ] T052 执行 `grep -rn "resolveSubAgentRunner|resolveActiveAgentRunRegistry|resolveSubAgentRegistry|resolvePlanArtifactStore" Cute-agent-domain/src/main/java`，期望输出 0
- [ ] T053 执行 `grep -rn "withSessionTaskList" Cute-agent-domain/src/main/java`，期望输出 0
- [ ] T054 执行 `grep -n "AtomicBoolean" Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/AgentContext.java`，期望输出 0
- [ ] T055 执行 `grep -rn "addStatelessTool" Cute-agent-domain/src/main/java`，期望输出 0
- [ ] T055a 执行 `grep -rn "import lombok.Setter" Cute-agent-domain/src/main/java`，期望输出 0（T043e 的死导入清理）
- [ ] T055b 执行 `grep -n "AtomicBoolean" Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/AgentContext.java`，期望输出 0
- [ ] T056 执行 `git diff --shortstat`，确认净删除 ≥ 600 行（不含测试与文档）
- [ ] T057 执行 `wc -l Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/AgentContext.java`，确认 ≤ 800 行
- [ ] T058 执行 `cd ui && pnpm check:tokens`，确认 0 违规；`pnpm test` 确认维持 2 失败基线
- [ ] T059 执行 `git diff --stat -- ui/src/components/Dialogue/Timeline.tsx`，确认 diff 行数 ≤ 45
- [ ] T060 执行 `mvn clean compile -DskipTests` + `mvn -pl Cute-agent-domain -am test -DskipTests=false` + `mvn -pl Cute-agent-app test -Dtest=*BoundaryTest -DskipTests=false`，确认全绿

---

## Dependencies & Execution Order

```text
Phase 0 (T001–T004)  回归测试先行，必须先跑红
    ↓
Phase 1 (T005–T014)  RunControl 拆分 + 回归修复  ← 可独立提交的原子单元
    ↓
Phase 2 (T015–T025)  删 44 份 stub（触 44 文件，一次性做完再编译）
    ↓
Phase 3 (T026–T030)  收敛 8 处样板（可与 Phase 4 并行）
    ↓                        ↘
Phase 4 (T031–T035)  deferred schema 求值
    ↓                        ↙
Phase 5 (T036–T046)  纯删除（低风险，可再分 3 批）
    ↓
Phase 6 (T047–T060)  终局守卫与验收
```

### 建议的提交切分

| 提交 | 内容 | 理由 |
|---|---|---|
| commit 1 | Phase 0 + Phase 1 | 含唯一的回归修复，独立可发布、可回滚 |
| commit 2 | Phase 2 | 44 文件机械删除，单独提交便于 review |
| commit 3 | Phase 3 + Phase 4 | 都是「消除样板 / 修正求值时机」，主题相邻 |
| commit 4 | Phase 5 | 纯删除，review 成本最低 |
| commit 5 | Phase 6 | 守卫固化 |

## Risk Gates（每个 Phase 的止损条件）

- **Phase 1**：若 T013/T014 出现非预期失败，立即停止。不要在拆分未稳定时进 Phase 2
- **Phase 1**：若 `backgroundTaskCancelMustNotKillParent` 或 `parentUserStopMustCancelChild` 仍红，说明令牌链的 `registerAbort` 没同时注册两个令牌 —— 检查是否只在 own 上注册
- **Phase 1**：若 `spawnMustMaterializeParentSessionScopeEagerly` 红，说明 T008 的 eager 物化没做或做晚了（不能用 `.sessionControl(...)` 传空 `SessionControl` 指望惰性补建）
- **Phase 2**：若 `mvn -pl Cute-agent-domain -am compile` 报错超过 20 处，说明有遗漏的调用点，先回到 Phase 1 完成态逐个模块排查
- **Phase 4**：若 `DeferredLocalToolCallTest` 因 schema 求值时机变化失败，检查是否误把 MCP 源也改成了惰性解析（MCP 必须保持快照）
- **Phase 5**：若 `pnpm test` 失败数超过 2，说明改坏了渲染，`git checkout` 该文件重来
- **Phase 5**：若 T043c 改 `motion-reduce:translate-none` 后 dock 仍有残留位移，检查 Motion 是否写的是 `transform` 而非 `translate`（用 devtools 看 computed style）

## Notes

- T039 的 67 处 `addStatelessTool` 替换建议用 sed / IDE 结构性替换，避免手工漏改
- T011 列出的 15 处测试构造点中，只有 6 处用 `withBackgroundTasks` 需要改；其余用 `withCancellation` 的**不要动**（`RunControl` 仍持有 own 令牌）
- T008 的 eager 物化是**本轮最容易漏的一步**：它看起来像「优化」，实际是 HEAD 的正确语义。子 Agent 的 `sessionId` 是 `sub_<agentId>`，任何惰性补建都会把子 key 绑进父子共享的 `SessionControl`
- T021 的 `TODO` 占位是临时措施，T034 必须清理，否则会留下新的技术债
- T042 推荐方案会改变 `<pre>` 的背景/前景色来源，需在浅色 + 深色两种主题下各目视一次
- T043a 只改 overlay 区域（`:568–655`）的文字色；`:373` / `:388` 两处在 `--color-danger` 填充按钮上，token 用法正确，**不要动**
- T043d 若选择撤掉 `content-visibility`，记得连注释一起删，别留下「对齐 ZCode」的悬空引用
