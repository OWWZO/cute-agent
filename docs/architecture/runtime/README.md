# Cute-agent 运行时深度文档

> 目标：读完能说出**一次请求的完整生命史**、**关键状态的所有权与流转**、**类与类之间的协作契约**。
> 全部结论来自直接阅读源码，不引用既有架构图，也不把 `CLAUDE.md` 当事实来源（与代码不符处已在
> [`../README.md`](../README.md) 第五节列出）。

**证据基线**：本文最初来自 `45369960b061b0a18106012063ed7630d859ac33`（2026-10-23）的历史静态分析；当前仓库 HEAD 为 `86e17304`。文中未逐条复核的行号引用按历史基线理解，引用前先核对代码。扫描排除 `.claude/worktrees/`。

**方法**：静态分析。未启动服务、未连 MySQL、未调用外部 LLM。所有 `file:line` 锚点均为「在该行能直接看到
所述变量或调用」的位置，可按行号打开复现。文中不出现任何运行时值快照。

---

## 图表索引

| # | 场景 | 类型 | 文件 | 覆盖 |
|---|------|------|------|------|
| a | ReAct 单轮循环 | sequence | [`a-react-turn.html`](a-react-turn.html) | Prepare → Run → Close 三节点、`BaseAgent.run` 主循环 |
| b | 一次工具调用 | sequence | [`b-tool-call.html`](b-tool-call.html) | `tool_invocation` 预登记 → 终态 → `tool_output_*` 分表 → artifact |
| c | working memory hydrate | sequence | [`c-working-memory-hydrate.html`](c-working-memory-hydrate.html) | 投影优先 / ledger 回退两段优先级 + 三个 resume 分支 |
| d | Ledger 落库 | sequence | [`d-ledger-write.html`](d-ledger-write.html) | `initializeRun` 写序、`finishRun` 汇总与终态守卫 |
| e | SSE 帧发射 | sequence | [`e-sse-frame.html`](e-sse-frame.html) | Printer → Projection → EventBus → Hub → SseEmitter |
| f | stop 与 inject | sequence | [`f-stop-inject.html`](f-stop-inject.html) | `ActiveAgentRunRegistry` 双索引、取消语义、注入队列 |
| g | 子 Agent 派生 | sequence | [`g-subagent-spawn.html`](g-subagent-spawn.html) | 并发闸门、独立 run、子会话流注册 |
| h | run 状态机 | lifecycle | [`h-run-state-machine.html`](h-run-state-machine.html) | SUCCESS / FAILED / STOPPED / WAITING_INPUT 判定与写入时机 |

每张图都是自包含 HTML：明暗主题、平移缩放、搜索、语义视图（顶栏章节）、PNG/SVG 导出。
JSON 规格与 HTML 同目录，改 JSON 后可重新生成（命令见文末）。

**核查状态**（逐张实测）：

| 图 | validate --quality showcase | 1440×900 | 1600×1000 | 1920×1080 | 2048×1320 |
|---|---|---|---|---|---|
| a-react-turn | 9/9，0 错 0 警 | 通过 | 通过 | 通过 | 通过 |
| b-tool-call | 9/9，0 错 0 警 | 通过 | 通过 | 通过 | 通过 |
| c-working-memory-hydrate | 9/9，0 错 0 警 | 通过 | 通过 | 通过 | 通过 |
| d-ledger-write | 9/9，0 错 0 警 | 通过 | 通过 | 通过 | 通过 |
| e-sse-frame | 9/9，0 错 0 警 | 通过 | 通过 | 通过 | 通过 |
| f-stop-inject | 9/9，0 错 0 警 | 通过 | 通过 | 通过 | 通过 |
| g-subagent-spawn | 9/9，0 错 0 警 | 通过 | 通过 | 通过 | 通过 |
| h-run-state-machine | 9/9，0 错 0 警 | 通过 | 通过 | 通过 | 通过 |

未使用 `overflow: hidden`、内部滚动容器或缩小字体等手段伪造通过。

---

## 一、状态所有权表

生命周期级别定义：

| 级别 | 含义 | 谁持有 |
|------|------|--------|
| `request` | 单次 HTTP 提交 / 单个 run | 请求栈、`AgentExecutionCommand`、`DynamicContext` |
| `run` | 单个 run 内跨线程共享 | `AgentContext`、`AgentRunState` |
| `session` | 跨 run，按 sessionId 索引 | `SessionProjectionRegistry`、`SessionEventClock`、`SessionBackgroundTaskHub` |
| `process` | 进程级，跨 session | `ActiveAgentRunRegistry`（按 requestId 索引，但需跨请求查找） |

### 1.1 `AgentExecutionCommand`（domain，request 级）

`Cute-agent-domain/.../runtime/command/AgentExecutionCommand.java`

| 字段 | 类型 | 写入点 | 读取点 | 失效条件 |
|------|------|--------|--------|----------|
| `requestId` | `String` | Mapper 构造 `:36`（`AgentExecutionCommandMapper.java`） | `AgentContext` 构造 `PrepareAgentContextAssembly.java:103`；`ActiveAgentRunRegistry.begin` `GptQueryApplicationService.java:110` | run 结束后无意义，但作为 ledger `request_id` 永久保留 |
| `sessionId` | `String` | 同上 `:37` | `:104`；`SessionEventClock` 按它分桶（`next` `:26`） | 会话删除 |
| `userId` | `String` | `GptQueryApplicationService.java:90`（`resolveUserId` 覆盖） | `:105`；`ActiveRun` 构造 | 请求结束 |
| `query` | `String` | `:39` | `PrepareAgentContextAssembly.java:107`；`BaseAgent.run` `:264` 作为本轮 user 消息 | 请求结束 |
| `agentType` | `Integer` | `:40`（`deepThink != 0` → PLAN_SOLVE，否则 REACT） | `AgentDispatchService.dispatch` `:38-43`；`AgentStreamProjection` 选 handler `:148` | 请求结束 |
| `workingMemoryMessages` | `List<Message>` | **`WorkingMemoryHydration.enrich` `:73`**（`setWorkingMemoryMessages`） | `PrepareAgentContextAssembly.java:119` → `AgentContext`；`BaseAgent.run` `:235-237` | 请求结束 |
| `basePrompt` | `String` | `:49`（旧文档写 `ReactorConfig.getReactorBasePrompt()`；当前配置入口以 `CuteConfig` 为准） | `PrepareAgentContextAssembly.java:118` → system prompt 组装 | 请求结束 |
| `isStream` | `Boolean` | `:50` 恒 `true` | `:121` → `ReactImplAgent.think` 的 `askTool(..., stream, ...)` | 请求结束 |
| `sessionFiles` | `List<AgentExecutionFile>` | Mapper 映射上传附件引用 | `PrepareAgentContextAssembly.materializeSessionFiles` 物化到 workspace 并生成 `turnFileContext`；`ExecutionLedgerRunSupport.initializeRun` 记输入 artifact | 请求结束 |
| `resumeQuestionId` / `resumeDesktopControlId` / `resumeApprovalId` | `String` | 由调用方构造，Mapper 不写 | `WorkingMemoryHydration` `:54/:60/:66`；`PrepareAgentContextAssembly` `:176` | 续跑那一轮结束 |
| `model` / `thinking` / `thinkingEffort` | `String`/`Boolean`/`String` | `:43-45` | `PrepareAgentContextAssembly.java:109-111` | 请求结束 |

**注意**：`AgentExecutionCommand` 没有 `DynamicContext` 的字段。`DynamicContext` 是 wrench 策略树
节点间的载体，只在当前 `AgentExecuteStrategy.applyHandler` 内按链路构造一次。

### 1.2 `AgentContext`（domain，run 级）

`Cute-agent-domain/.../runtime/agent/AgentContext.java`（766 行，40+ 字段）

只列决定运行语义的字段：

| 字段 | 类型 | 写入点 | 读取点 | 失效条件 |
|------|------|--------|--------|----------|
| `requestId` | `String` | `PrepareAgentContextAssembly.java:103` | 全链路日志与 ledger 外键 | run 结束 |
| `printer` | `Printer` | `:106`（来自 `DynamicContext.printer`，实际实例是 `AgentSessionPrinter`） | `BaseAgent` / `ReactTurnCloseSupport.java:73` | run 结束 |
| `toolCollection` | `ToolCollection` | `PrepareAgentContextAssembly.java:164-166`（`buildForReact` + `setToolCollection`） | `ReactImplAgent.think` 的 `availableTools` | run 结束 |
| `workingMemoryMessages` | `List<Message>` | `:119`（从 command 复制引用，不是深拷贝） | `BaseAgent.run` `:235-241` → `memory.replaceMessages(...)` | run 结束 |
| `executionRecorder` | `AgentExecutionRecorder` | `:123` | 所有 `getExecutionRecorder()` 调用点 | run 结束 |
| `agentRunState` | `AgentRunState` | builder 默认新建 `:324`；`activateLedgerRun` 填 `runId` | 见 1.4 | run 结束 |
| `runCancellation` | `RunCancellation` | **`ActiveAgentRunRegistry.bindContext` `:166`**（`agentContext.setRunCancellation(run.getCancellation())`） | `isRunCancelled()` `:462-464`；`registerRunAbort` `:473` | run 结束 |
| `pendingInjects` | `ConcurrentLinkedQueue<PendingInjectMessage>` | **`bindContext` `:167`**（与 `ActiveRun` 共享同一实例） | `drainPendingInjects` `:507` ← `BaseAgent.run` `:283` | run 结束 |
| `turnClosed` | `AtomicBoolean` | `ExecutionLedgerRunSupport.finishRun` `:60`（`markTurnClosed()`） | `AgentRunInjectApplicationService` 判断父 run 是否已收口 | 进程内对象，随 run 丢弃 |
| `toolArtifactRegistry` | `ToolArtifactRegistry` | builder 默认新建 `:277`；`registerGeneratedArtifact` `:587` | `ToolLedgerRecorder.recordArtifacts` `:195` | run 结束 |
| `memoryScope` | `String` | builder 默认 `"main"` `:390` | `resolveMemoryScope` `:517` → working_memory 写 scope | run 结束 |
| `turnFileContext` | `String` | **`PrepareAgentContextAssembly.materializeSessionFiles`**：根据 `MaterializedSessionFile` 报告写入 | `BaseAgent.run` 在 working memory 替换 / `session_env` 之后、用户 query 之前注入 `modelOnly=true`、`kind=file_context` 的 USER 消息 | 请求结束 |
| `parentToolUseId` / `subAgentId` / `subAgentChildSessionId` | `String` | 仅 `SubAgentContextFactory` 写 | `ToolLedgerRecorder.preRegister` `:102-105`；SSE 子帧标签 | 子 run 结束 |

**上传附件模型可见清单**：`sessionFiles` 先由 `WorkspaceSessionFileMaterializer` 逐文件物化，
返回成功 / 无下载地址 / 下载失败 / 空内容 / 超限 / 非法路径 / 路径重复 / 写入失败等报告；
`SessionFileContextFormatter` 只把事实写入 `AgentContext.turnFileContext`。消息顺序固定为
「历史或 `session_env` → 附件清单 → 用户 query」。清单使用 `role=USER`、`modelOnly=true`、
`modelOnlyKind=file_context`；working memory 对应 `visibility=MODEL_ONLY`、
`message_kind=file_context`。它不进入用户可见 transcript、LTM 或 session_search，也不自动读取文件内容。

**为什么 `DynamicContext` 每轮新建**：它只有 5 个字段（`printer` / `agentContext` / `executor` /
`finalAnswer` / `waitingUserInput`），是 wrench `StrategyHandler` 泛型参数要求的节点间传递载体。
`AgentExecuteStrategy.applyHandler` 在每次 `execute()` 调用时按链路 `builder()` 一个新的，
把 `printer` 注入后交给策略树。它**不承载**任何跨轮状态 —— 跨轮状态在 `AgentExecutionCommand`
（hydrate 结果）和 `working_memory_*` 表里。所以 `DynamicContext` 必须每轮新建：它的生命周期
恰好等于一次 `execute()`，复用会把上一轮的 `agentContext` / `executor` 泄漏到下一轮。

### 1.3 `ActiveAgentRunRegistry` 条目（domain，process 级）

`Cute-agent-domain/.../runtime/cancel/ActiveAgentRunRegistry.java`

**key 结构是两张索引，不是一张**：

```
byRequestId: ConcurrentHashMap<String requestId, ActiveRun>   // :89
bySessionId: ConcurrentHashMap<String sessionId, String requestId>  // :91
```

| `ActiveRun` 字段 | 类型 | 写入点 | 读取点 | 清理点 |
|------------------|------|--------|--------|--------|
| `requestId` | `final String` | 构造 `:41-46` | `getRequestId()` | `end()` 移除两张索引 `:246-257` |
| `sessionId` | `final String` | 同上 | `bySessionId` 反查；stop 校验 | 同上 |
| `cancellation` | `final RunCancellation` | 同上 | `cancel()` `:211`；`isCancelled()` `:259-262` | 随条目丢弃 |
| `pendingInjects` | `final ConcurrentLinkedQueue` | 字段初始化 `:37` | `inject()` 经 `run.getPendingInjects().offer(...)` | 随条目丢弃 |
| `agentContext` | `volatile AgentContext` | `bindContext` `:165` | stop / inject 取 `ctx` | 随条目丢弃 |
| `stream` | `AtomicReference<AgentMessageStream>` | `bindStream` `:177` | stop 时 `run.getStream()` | **`detachStream` `:189-199`** 只解绑流，不移除条目 |

**生命周期不变量（代码实证）**：

1. `begin()` 只建进程内索引，**不建 ledger run**（`:115-116` 注释明确）。ledger run 由
   `PrepareAgentContextAssembly.assemble` 内的 `initializeRun` 创建。
2. 同一 session 只允许一个活跃 run；冲突抛 `AgentConcurrentRunException`（`:128-141`）。
   同一 userId 的不同 session 可并发（`:112` 注释）。
3. `bindContext` 可能晚于 `stop` 到达 —— 取消令牌仍然有效，后续 bind 把同一令牌注入 context
   （`:158-160` 注释）。
4. **SSE 断开不等于 stop**：`bindStream` 只登记观察流，`detachStream` 只解绑，`run` 继续执行
   （`:170-172` 注释）。
5. `end()` 只移除内存索引，run 的最终状态已由 ledger `finishRun` 持久化（`:247-248` 注释）。

### 1.4 `AgentRunState`（domain，run 级，线程内视图）

`Cute-agent-domain/.../ledger/model/AgentRunState.java`

| 字段 | 类型 | 写入点 | 读取点 |
|------|------|--------|--------|
| `runId` | `Long` | `AgentContext.activateLedgerRun` `:617` ← `ExecutionLedgerRunSupport.initializeRun` `:45` | 所有 ledger 写入的 `runId` |
| `nextLlmInvocationSeq` | `AtomicInteger` | `nextInvocationSeq()` `:50` | `LlmInvocationLedger.start` `:45` |
| `toolInvocationIdByToolCallId` | `ConcurrentMap` | `bindToolInvocationIds` `:85` ← `ToolExecutionPipeline` | `resolveToolInvocationId` `:95` ← `ToolLedgerRecorder.finish` `:132` |
| `currentAgentNameHolder` / `currentStepNoHolder` / `currentLlmInvocationIdHolder` | `ThreadLocal` | `markExecutionPosition` `:57` ← `BaseAgent.run` `:285` | `LlmInvocationLedger.start` `:46-47` |

**跨线程传递**：`AgentExecutorSupport.TaskContextSnapshot.capture`（`runtime/executor/AgentExecutorSupport.java`）
在提交异步任务前捕获 `AgentRunState` + `agentName` + `stepNo` + `llmInvocationId`，任务线程进入时
`open()` 覆盖 ThreadLocal，退出时 `close()` 恢复。这是「同一 run 在工具线程池里仍能正确记账」的机制。

### 1.5 `WorkingMemory*`（domain 模型 + 投影表）

| 类型 | 位置 | 关键字段 |
|------|------|----------|
| `WorkingMemoryTurn` | `memory/WorkingMemoryTurn.java` | `sessionId` / `memoryScope` / `requestId` / `runId` / `turnSeq` / `entryAgent` / `status`（BUILDING=0 / READY=1 / INVALID=2） |
| `WorkingMemoryMessage` | `memory/WorkingMemoryMessage.java` | `turnId` / `originMessageKey` / `seqNo` / `role` / `content` / `reasoningContent` / `toolCallId` / `toolCallsJson` / `messageKind` / `visibility` |
| `WorkingMemoryScopes` | `memory/WorkingMemoryScopes.java` | `MAIN = "main"`；`forSubAgent(agentId) = "sub:" + agentId`（`:22`） |

**流转**：

```
读（下一轮开始）  SessionWorkingMemoryService.loadReadyMessages(sessionId, requestId)
                    ← WorkingMemoryHydration.enrich :48
写（本轮结束）    SessionWorkingMemoryService.persistTurn(sessionId, requestId, runId, entryAgent, delta)
                    ← ReactTurnCloseSupport :92，delta 来自 executor.exportWorkingMemoryDelta() :97
压缩替换          replaceReadyProjection(...) — 旧 turns 标 INVALID
```

**关键约束（代码实证）**：`WorkingMemoryProjector.project` `:27-28` 注释 —— working_memory 是
「跨轮 prompt 的投影，不是历史回放账本」，只保存下一轮 hydrate 所需字段。前端历史回放**不读**这些表。

### 1.6 `AgentStreamResult`（domain，request 级，单帧）

`Cute-agent-domain/.../runtime/stream/AgentStreamResult.java`

| 字段 | 类型 | 默认值 | 写入点 | 读取点 |
|------|------|--------|--------|--------|
| `status` | `String` | `"running"` | `AgentStreamEventHandler.handle` 派生 | `AgentStreamFrameMapper.toFrame` `:17` |
| `contentDelta` | `String` | `""` | 同上 | `:18` → frame `response` |
| `content` | `String` | `""` | 同上 | `:19` → frame `responseAll` |
| `complete` | `boolean` | `false` | 同上 | `:20` → frame `finished` |
| `frameType` | `String` | `"result"` | 同上 | `:30` → frame `packageType` |
| `eventData` | `Map` | `null` | 同上 | `:23` → frame `resultMap` |
| `sequence` | `long` | `0` | **`AgentStreamProjection.assignSeq` `:327`** 覆盖（domain 侧不赋序） | `:32` → frame `eventSeq` |
| `requestId` / `traceId` | `String` | `null` | handler 侧 | `:25-26` |

**不变量**：`AgentStreamResult` 是**每帧新建**的不可变载体；`AgentStreamProjection` 持有的是
`AgentStreamAccumulator eventResult`（跨帧累积），不是 `AgentStreamResult` 实例。序号由 case 层
`assignSeq` 统一赋，domain 侧不感知 seq。

---

## 二、端到端追踪：一次 `queryAgentStreamIncr`

九跳，逐跳写变量名、声明类型、该跳携带的字段子集、锚点。

### 跳 1 — HTTP body → `GptQueryRequestVO`

- 变量：`params`，声明类型 `GptQueryRequestVO`
- 锚点：`Cute-agent-trigger/.../http/AiAgentController.java:49`
- 携带：`query` / `sessionId` / `requestId` / `deepThink` / `outputStyle` / `traceId` / `user` /
  `model` / `thinking` / `thinkingEffort` / `sessionFiles` / `forcePlanMode`
- **`requestId` 不是服务端生成的**：由前端 `getUniqId()` 生成
  （`ui/src/utils/utils.ts:35`，形态 `${Date.now()}-${Math.floor(Math.random()*10000)}`），
  在 `ui/src/components/ChatView/useConversationStream.ts:2652` 赋给本轮 chat 并随 POST 提交。
  服务端只在缺失时兜底（`AiAgentController.java:50` → `"legacy-gpt-query"`）。
  真正决定 ledger `request_id` 的是 `AgentExecutionCommandMapper.toExecutionCommand` `:30-32`：
  有值用 `trim()` 后的值，无值退化为 `traceId`。

### 跳 2 — `GptQueryRequestVO` → `GptQueryCommand`

- 变量：`command`，声明类型 `GptQueryCommand`（case 层用例命令）
- 锚点：`AiAgentController.java:52` → `GptQueryRequestMapper.toCommand` `:16`
- 携带：12 个字段同名字段平移；`sessionFiles` 由 `FileReferenceVO` 转 `AgentExecutionFile`
  （`GptQueryRequestMapper.toFiles` `:34-53`）
- 该跳只做协议→用例的字段改名，不做校验

### 跳 3 — `GptQueryCommand` → `AgentExecutionCommand`

- 变量：`agentRequest`，声明类型 `AgentExecutionCommand`
- 锚点：`GptQueryApplicationService.submitAgentQuery` `:84-85` → `AgentExecutionCommandMapper.toExecutionCommand` `:21`
- 携带的**派生字段**：
  - `agentType` ← `deepThink != 0 ? PLAN_SOLVE : REACT`（`:33` / `:40`）
  - `requestId` ← `command.requestId.trim()`，空则用 `traceId`（`:30-32`）
  - `traceId` ← 空则 `buildTraceId(user, sessionId, requestId)`（`:54-60`）
  - `outputStyle` ← 只保留 `"dataAgent"`，其他置 null（`:41`）
  - `basePrompt` ← REACT 取 `reactorConfig.getReactorBasePrompt()`，PLAN_SOLVE 为 `""`（`:49`）
  - `isStream` 恒 `true`（`:50`）
- 随后 `GptQueryApplicationService` 覆盖 `userId`（`:90`）、校验模型（`:86`）、校验会话归属（`:91`）

### 跳 4 — `AgentExecutionCommand` → `AgentContext`

- 变量：`agentContext`，声明类型 `AgentContext`
- 锚点：`PrepareAgentContextAssembly.assemble` `:97-144`（经 `PrepareAgentContextNode.doApply` `:34`）
- 携带的字段子集：`requestId` / `sessionId` / `userId` / `printer` / `query` /
  `model` / `thinking` / `thinkingEffort` / `disabledSkillNames` / `disabledMcpIds` / `dateInfo` /
  `workspaceRoot` / `basePrompt` / **`workingMemoryMessages`** /
  `agentType` / `isStream` / `executionRecorder` / `runtimeDependencies`
- 装配期间发生的副作用（顺序不可换）：
  1. `materializeSessionFiles` —— 文件物化，best-effort；同时生成 `turnFileContext`
  2. `hydrateWorkspaceReadState`（`:128`）
  3. `restoreResumePlanMode`（`:129`）
  4. `LtmRuntimeBootstrap.bootstrap`（`:130`）
  5. **`ExecutionLedgerRunSupport.initializeRun`（`:135`）—— 建 run，拿 runId**
  6. `bindTools`（`:141`）—— 先建 run 再建工具，保证工具调用从一开始就能挂到 runId
  7. `bindActiveRunIfPresent`（`:142`）—— `ActiveAgentRunRegistry.bindContext` `:208`

### 跳 5 — `AgentContext` → LLM 请求体

- 变量：`response`，声明类型 `LLM.ToolCallResponse`
- 锚点：`ReactImplAgent.think` `:97-108`（`getLlm().askTool(...)`）
- 请求体组成：
  - `messages` ← `getMemory().getMessages()`（`BaseAgent.run` 已 preload working memory、
    在本轮有附件时先追加 `modelOnly` 附件清单，再 append 用户 query）
  - `systemMsgs` ← `Message.systemMessage(getSystemPrompt(), null)`（静态段，prompt cache 友好）
  - `tools` ← `availableTools`（即 `AgentContext.toolCollection`）
  - `toolChoice` = `ToolChoice.AUTO`
  - `stream` ← `context.getIsStream()`
- 记账：`LLM.askToolOnCurrentModel` 内 `new LlmInvocationLedger(context, model)`（`LLM.java:348`）
  → `start()` `:38` 写 `llm_invocation` 行（`status=RUNNING`），闸门是 `context.hasActiveLedgerRun()`（`:40`）

### 跳 6 — LLM 响应 → 工具调用

- 变量：`toolCalls`，声明类型 `List<ToolCall>`（`ReactImplAgent.toolCalls` 字段 `:36`）
- 锚点：`ReactImplAgent.think` `:110`（`setToolCalls(response.getToolCalls())`）
- 携带：每个 `ToolCall` 有 `id` / `function.name` / `function.arguments`
- 分流：`act()` `:172` —— `toolCalls` 空则 `setState(FINISHED)` 并把最后一条 assistant 正文作为终答

### 跳 7 — 工具调用 → Ledger 行

- 变量：`toolInvocationIds`，声明类型 `Map<String, Long>`（toolCallId → invocationId）
- 锚点：`ToolExecutionPipeline.executeBatch` `:74` → `ensureToolInvocationIds` → `ToolLedgerRecorder.preRegister` `:82`
- 写入顺序：
  1. `createToolInvocations(batch)` `:117` → `AgentExecutionRecorderImpl.createToolInvocations` `:233`
     → `insertToolInvocation` `:261`（每 item 独立写，单个失败不影响同批其他）
  2. 返回的映射 `bindToolInvocationIds` 写入 `AgentRunState`（`ToolExecutionPipeline` 内）
  3. 工具执行完 → `finish` `:127` → `finishToolInvocation` `:160`
     → `updateToolInvocationFinish`（`AgentExecutionRecorderImpl.java:272`）
  4. **`persistStructuredOutput`（`:288`）** → `ToolOutputWriter.write` →
     `ToolOutputWriterImpl` 按 `toolName` switch（`:83-89`）写 6 张 `tool_output_*` 之一
  5. 有产物时 `recordArtifacts` `:185` → `recordArtifacts` `:220` 写 `artifact` 行

**「工具输出从 domain 到 DB 经过谁」**（完成标准之一）：
`ToolExecutionPipeline`（编排）→ `ToolLedgerRecorder`（domain 记账，闸门 `hasActiveLedgerRun`）
→ `AgentExecutionRecorder`（domain 接口）→ `AgentExecutionRecorderImpl`（domain 实现，主表 + 分派）
→ `ToolOutputWriter`（domain 端口）→ `ToolOutputWriterImpl`（infrastructure 实现，6 个 DAO 之一）
→ MySQL。domain 全程不 import DAO，也不直接建 OkHttpClient。

### 跳 8 — 收口 → Ledger 终态

- 变量：无新变量，复用 `agentContext`
- 锚点：`CloseTurnNode.doApply` `:31` → `ReactTurnCloseSupport.closeSuccessfulTurn` `:53`
- 顺序（不可换）：
  1. `persistWorkspaceReadState` `:60`
  2. `resolveForDelivery` `:62` —— 从 finalAnswer + 可见 artifact 派生 `TaskSummaryResult`
  3. `printer.send("result", taskResult)` `:73` —— **先推 SSE 终帧**
  4. `ExecutionLedgerRunSupport.finishRun(..., SUCCESS, taskSummary, null, null)` `:74`
     —— 内部先 `markTurnClosed()`（`:60`）再写库
  5. `persistWorkingMemory` `:81` → `persistTurn` `:92`
  6. `LtmTurnSyncSupport.syncSuccessfulTurn` `:83`

### 跳 9 — Ledger 终态 → SSE 帧

- 变量：`frame`，声明类型 `AgentSessionStreamFrame`
- 锚点链：`AgentSessionPrinter.send` `:74` → `stream.sendRuntimeEvent(response)` `:277`
  → `AgentStreamProjection.sendRuntimeEvent` `:139` → `handler.handle(...)` `:161`
  → `frameMapper.toFrame(result)` `:162` → `assignSeq(frame)` `:163`
  → `offerReplayBuffer(frame)` `:164` → `forwardIfLive(frame)` `:165`
  → `eventBus.publish(sessionId, payload)` `:311`
  → `AgentSessionStreamHub.publish` `:60` → `Conn.offer(frame)` → `SseEmitterAgentSessionStream.send`
- 携带的字段子集（`AgentStreamFrameMapper.toFrame` `:16-34`）：
  `status` / `response`(←contentDelta) / `responseAll`(←content) / `finished`(←complete) /
  `useTimes` / `useTokens` / `resultMap`(←eventData) / `responseType`(←contentType) /
  `traceId` / `reqId` / `encrypted` / `query` / `messages` / `packageType`(←frameType) /
  `errorMsg` / `eventSeq`(←sequence) / `retryMs`

---

## 三、协作契约表

| Seam（FQN） | 方法签名 | 实现类 | 调用方 | 不变量 |
|-------------|----------|--------|--------|--------|
| `org.wwz.ai.application.agent.query.IGptQueryApplicationService` | `AgentQuerySubmitResult submitAgentQuery(GptQueryCommand)` | `GptQueryApplicationService` | `AiAgentController.queryAgentStreamIncr` `:53` | 只提交不占 SSE；`begin()` 在 `validateRequestedModel` 之后（`:86` vs `:109`）；成功返回 `{accepted, sessionId, requestId}` |
| `org.wwz.ai.application.agent.dispatch.IAgentDispatchService` | `void dispatch(AgentExecutionCommand, AgentSessionStream) throws Exception` | `AgentDispatchService` | `GptQueryApplicationService.dispatchOnExecutor` `:153` | 当前只使用 `STRATEGY_BEAN = "agentExecuteStrategy"`；ReAct / PlanSolve 差异由 `AgentExecuteStrategy` 内部按 `agentType` 选择；并发冲突转结构化终帧而非裸异常 |
| `org.wwz.ai.application.agent.execute.IExecuteStrategy` | `void execute(AgentExecutionCommand, AgentSessionStream) throws Exception` | `AgentExecuteStrategy`（`@Service("agentExecuteStrategy")`） | `AgentDispatchService.dispatch` `:58` | 先 hydrate 再执行；`begin` + `bindStream` 必须成对；异常路径必须写 ledger 终态。ReAct 与 PlanSolve 只在工厂和失败码上不同 |
| `org.wwz.ai.domain.agent.adapter.port.Printer` | `send(messageId, messageType, message, extraResultMap, digitalEmployee, isFinal)` 等 5 个重载 + `close()` + `updateAgentType()` | `AgentSessionPrinter`（case）；子 Agent 用 `SubAgentPrinter`（domain 装饰器） | domain 各处（`BaseAgent` / `ReactTurnCloseSupport` / `AgentRunStopApplicationService`） | 只做事件→流端口适配，不碰 SSE；`finish` 只对 root result / stream_settle / HITL yield 置 true（`:120-123`）；子 Agent 事件必须带 `parentToolUseId`/`subAgentId` 且不置 finish（`:303-319`） |
| `org.wwz.ai.application.agent.stream.AgentSessionStream`（继承 `AgentMessageStream`） | `sendRuntimeEvent(AgentStreamEvent)` / `sendFrame(AgentSessionStreamFrame)` / `complete()` / `completeWithError(Throwable)` / `isAborted()` / `onAbort(Runnable)` | `AgentStreamProjection`（case）；`SseEmitterAgentSessionStream`（trigger） | case 各策略；trigger Hub | 协议无关；`SseEmitter` 只在 trigger；投影单写（`projectionLock` `:54`） |
| `org.wwz.ai.domain.agent.adapter.port.AgentMessageStream` | 同上（更窄的 domain 面） | 同 `AgentSessionStream` | `ActiveAgentRunRegistry.ActiveRun.stream` 字段类型 | registry 只持有 `AgentMessageStream`，不认识 case/trigger 具体类型 |
| `org.wwz.ai.domain.agent.ledger.IExecutionLedgerWriteRepository` | `insertRun` / `updateRunFinish` / `upsertSessionOnRunStart` / `updateSessionRunFinish` / `insertLlmInvocation` / `updateLlmInvocationFinish` / `insertToolInvocation` / `updateToolInvocationFinish` / `batchInsertArtifacts` / `bumpSessionEventSeq` | `ExecutionLedgerWriteRepository`（infrastructure） | `AgentExecutionRecorderImpl`；`SessionEventClock.persist` `:33` | 领域服务禁止直接注入 ledger `*Dao`；`updateRunFinish` 返回 0 = 已是终态 |
| `org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository` | `queryRunByRequestId` / `queryRunsBySessionId`（多签名）/ `querySession*` / `queryLlmInvocationsByRunId(s)` / `queryToolInvocationsByRunId(s)` / `queryArtifactsByRunId(s)` / `queryArtifactsByRunIdWithSubagentFold` | `ExecutionLedgerReadRepository`（infrastructure） | `AgentRunFollowApplicationService`；`SessionEventClock.loadWatermark` `:48`；history replay 服务 | 只读；`queryRunsBySessionId(sessionId, after, limit)` 不得补 artifact / rich output |
| `org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort` | `String execute(RemoteHttpRequest)` / `RemoteHttpResponse executeDetailed(RemoteHttpRequest)` | infrastructure 适配器 | domain 内需要同步 HTTP 的服务 | domain 禁止 `new OkHttpClient`；`execute` 非 2xx 抛异常，`executeDetailed` 不因 3xx 抛错 |
| `org.wwz.ai.domain.agent.adapter.port.RemoteStreamPort` | `RemoteStreamSession openStream(RemoteStreamRequest, RemoteStreamListener)` | `OkHttpRemoteStreamAdapter`（infrastructure） | LLM 流式调用、SSE 上游 | 返回可取消句柄；domain 不碰 OkHttp SSE / Callback |
| `org.wwz.ai.domain.agent.adapter.port.FileArtifactPort` | `upload` / `register` / `uploadLocalFile` / `materializeLocalFile` / `get` / `readText` / `readBytes`（3 个重载） | infrastructure 文件适配器 | 文件工具、workspace 物化 | 工具层只调 `materializeLocalFile`，不感知共享卷 vs 非共享部署 |
| `org.wwz.ai.domain.agent.adapter.port.SubAgentSessionStreamPort` | `Printer openChildSessionStream(childSessionId, userId, requestId, queryText)` / `void closeChildSessionStream(childSessionId, Printer)` | `SubAgentSessionStreamPortAdapter`（case） | `SubAgentRunner` `:432` / `:469` | 子会话投影按 `childSessionId` 注册进 `SessionProjectionRegistry`；handlerMap 与主链同源 |
| `org.wwz.ai.application.agent.stream.AgentSessionEventBus` | `publish(sessionId, frame)` / `completeSession(sessionId)`（default 空实现） | `AgentSessionStreamHub`（trigger） | `AgentStreamProjection.forwardIfLive` `:311`；`completeWithError` `:205` | 唯一生产实现；投影只赋序 + 发布，连接由 Hub 订阅 |

**辅助 seam（非接口，但是稳定协作点）**：

| 类型 | 位置 | 职责 |
|------|------|------|
| `AgentRunLaunchGate` | case `run/AgentRunLaunchGate.java` | `defer` 登记 → 首个观察者订阅（`launchBySession` `:59`）或 2s 超时（`AUTO_LAUNCH_MS`）后 `launchNow`；`cancel` 摘掉未启动的 launch |
| `SessionProjectionRegistry` | case `stream/SessionProjectionRegistry.java` | sessionId → 活投影列表；占用释放后后台子 Agent 仍可发帧 |
| `SessionEventClock` | case `stream/SessionEventClock.java` | 会话内单调 seq：内存占号 + 高水位回写 `dialogue_session.event_seq` |
| `AgentExecutorSupport` | domain `runtime/executor/` | 受控提交、拒绝转 `AgentExecutorBusyException`、跨线程传递 MDC/userId/runState/observation |

---

## 四、运行状态机（详见 [`h-run-state-machine.html`](h-run-state-machine.html)）

| 终态 | `status` | 判定条件 | 写入点 | 终态字段 |
|------|----------|----------|--------|----------|
| `SUCCESS` | 1 | `CloseTurnNode` 正常走完，未抛异常、未取消 | `ReactTurnCloseSupport.java:74-80` | `final_summary_text = taskSummary`；`error_code` / `error_msg` 为 null |
| `FAILED` | 2 | 未取消且执行抛异常 | `AgentExecuteStrategy.finishTerminal` | `error_code = "REACT_EXECUTE_ERROR"` 或 `"PLAN_SOLVE_EXECUTE_ERROR"`；`error_msg = e.getMessage()` |
| `STOPPED` | 4 | `ctx.isRunCancelled()` 为 true（**先于异常类型判断**） | `AgentExecuteStrategy.finishTerminal`；`AgentRunStopApplicationService.java:70-75`（stop 入口直接写） | `error_code = "USER_STOP"`；`error_msg = "用户停止本轮对话"` |
| `WAITING_INPUT` | 5 | HITL 让步（AskUserQuestion / DesktopControl / PlanApproval） | `RunReactLoopNode.java:61-91` 各 `yieldAndNotify` | 非失败、非运行；本轮不写 SUCCESS，`Run.get()` 返回 null 跳过 Close |

**幂等守卫**：`updateRunFinish` 返回 0 表示 run 已是终态，`finishRun` 直接 return，不重复累加会话计数
（`AgentExecutionRecorderImpl.java:135-138`）；会话计数只在首次进终态时下发 `delta=1`（`:140-146`）。

**`markTurnClosed()` 先于写库**：`ExecutionLedgerRunSupport.finishRun` `:58-61` 先置内存标志，避免
后台子 Agent 在 ledger 写回前误关父 SSE。

---

## 五、完成标准自检

| 问题 | 答案 | 证据 |
|------|------|------|
| `requestId` 在哪生成？ | 前端 `getUniqId()` 生成，随 POST 提交；服务端只在缺失时兜底 `"legacy-gpt-query"`，并在 Mapper 里 trim 后写 ledger | `ui/src/utils/utils.ts:35`；`ui/src/components/ChatView/useConversationStream.ts:2652`；`AiAgentController.java:50`；`AgentExecutionCommandMapper.java:30-32` |
| 工具输出从 domain 到 DB 经过谁？ | `ToolExecutionPipeline` → `ToolLedgerRecorder` → `AgentExecutionRecorder`(接口) → `AgentExecutionRecorderImpl` → `ToolOutputWriter`(端口) → `ToolOutputWriterImpl` → 6 个 `IToolOutput*Dao` 之一 → MySQL | 见 §二 跳 7 全部锚点 |
| `DynamicContext` 为什么每轮新建？ | 它只承载一次 `execute()` 内的节点间传递（5 个字段），跨轮状态在 `AgentExecutionCommand` 和 `working_memory_*`；复用会把上轮 `agentContext`/`executor` 泄漏 | `DefaultReactAgentExecuteStrategyFactory.java:33-47`；`AgentExecuteStrategy.applyHandler` |

### 锚点抽检（随机 3 个，用 Read 打开确认）

| 锚点 | 断言 | 实测 |
|------|------|------|
| `AgentExecutionCommandMapper.java:30` | `requestId` 三目选择 | `String requestId = StringUtils.isNotBlank(command.getRequestId())` ✓ |
| `ToolLedgerRecorder.java:145` | `observation` 取 `getLlmObservation()` | `String observation = outcome == null ? null : outcome.getLlmObservation();` ✓ |
| `BaseAgent.java:285` | 每步刷新执行位置 | `context.markExecutionPosition(getName(), currentStepNo)` ✓ |

（其余锚点在制作过程中逐条 `sed -n` 核对过，见各节引用。）

### 每场景对应的现有测试类

| 场景 | 测试类 | 路径 |
|------|--------|------|
| a ReAct 单轮 | `PrepareAgentContextAssemblyTest`、`ReactTurnCloseSupportTest` | `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/execute/` |
| a ReAct 单轮（节点路由） | `StepReactNodeRoutingTest` | 仓库中未找到（CLAUDE.md 提及，实际缺失）→ **无测试覆盖** |
| b 工具调用 | `ToolExecutionPipelineLedgerTest`、`ToolInvocationLedgerToolResultTest`、`ToolExecutionPipelineCancellationTest`、`RuntimeTimingToolPipelineTest` | `Cute-agent-domain/src/test/.../runtime/agent/`；`Cute-agent-app/src/test/.../test/domain/` |
| c working memory hydrate | `WorkingMemoryHydrationTest`、`WorkingMemoryCompactorTest`、`WorkingMemoryMapperBindingTest`、`SessionContextMemoryIntegrationTest` | `Cute-agent-case/src/test/.../execute/`；`Cute-agent-app/src/test/.../test/domain/` |
| d Ledger 落库 | `ReactExecutionLedgerIntegrationTest`、`PlanSolveExecutionLedgerIntegrationTest`、`AgentExecutionRecorderLlmInvocationGuardTest`、`ExecutionLedgerBoundaryTest`、`LlmInvocationLedgerTest` | `Cute-agent-app/src/test/.../test/domain/`；`Cute-agent-domain/src/test/.../domain/llm/` |
| e SSE 帧 | `AgentSessionStreamHubTest`、`AgentSessionPrinterSubAgentFinishTest`、`BackgroundStreamSettleTest`、`SessionEventClockTest`、`AgentStreamEventHandlerReplayContractTest` | `Cute-agent-app/src/test/.../test/domain/`、`.../test/stream/`、`.../test/application/agent/stream/` |
| f stop / inject | `ActiveAgentRunRegistryTest`、`AgentRunInjectDegradeTest`、`RunCancellationAbortTest` | `Cute-agent-domain/src/test/.../test/domain/`；`Cute-agent-app/src/test/.../test/stream/` |
| g 子 Agent 派生 | `SubAgentConcurrencyHardeningTest`、`SubAgentSessionStreamIsolationTest`、`SubAgentRunIsolationTest`、`SubAgentDispatchTest`、`SubAgentSessionPortAdapterTest`、`SubAgentChildSessionPersistenceTest`、`SubAgentLtmIsolationTest`、`SubAgentParentToolUseIdTest` | `Cute-agent-domain/src/test/.../domain/subagent/`；`Cute-agent-app/src/test/.../test/domain/` |
| h 状态机 | `ReactTurnCloseSupportTest`、`DialogueRunBehaviorTest`、`BackgroundAgentLedgerStatusTest`、`RunCancellationAbortTest` | `Cute-agent-domain/src/test/.../domain/ledger/`、`.../runtime/agent/` |

> 注意：根 `pom.xml` 的 `skip.tests` 缺省为 `true`，上述测试默认不执行。跑法见 `CLAUDE.md`。
> 本次为**静态分析**，未运行任何测试，因此上表是「代码中存在对应测试类」，不是「测试已通过」。

---

## 六、重新生成

```bash
SKILL="C:/Users/WWZ/.claude/skills/archify/bin/archify.mjs"

# 校验（showcase：9 项 artifact 检查 + 0 错 0 警）
node "$SKILL" validate sequence docs/architecture/runtime/a-react-turn.sequence.json \
  --quality showcase --json

# 交付（冻结规格字节，原子提交 HTML，输出 SHA-256）
node "$SKILL" deliver sequence docs/architecture/runtime/a-react-turn.sequence.json \
  docs/architecture/runtime/a-react-turn.html --quality showcase --json

# 浏览器容纳核查（1440×900 / 1600×1000 / 1920×1080 / 2048×1320）
node "$SKILL" visual-check docs/architecture/runtime/a-react-turn.html --json
```

**排版约束（实测得出，改图时不要突破）**：

| 类型 | 约束 | 依据 |
|------|------|------|
| `sequence` | `meta.viewBox` 必须显式给出。高度预算：7 条消息 480、9 条消息 480、10 条消息 480、11 条消息 520；>560 在 1440×900 溢出 | 逐张实测 `scrollHeight`；660 时 b/c 溢出 14–18px |
| `sequence` | 消息 `y` 落在 `[160, viewBox[1]-83]`，相邻间距 ≥ 28px（共享水平空间时）；11 条消息时步长 27px 会触发校验，需 ≥ 31px | 渲染器硬校验 |
| `sequence` | 8 参与者时 `viewBox[0]=1080`，participant label ≤ 96px、sublabel ≤ 88px | 渲染器硬校验；长类名进 `cards` |
| `lifecycle` | `meta.viewBox[1]` ≥ 640（含 `terminal` lane 时） | <640 报 "State exceeds the vertical lifecycle area" |
| `lifecycle` | 必须有 id 为 `main` 的 lane；`terminal` 是保留 id；非 main/terminal 的 lane 共用中间事件带，col 只能 0..2 | 渲染器硬校验 |
| `lifecycle` | 卡片条目 ≤ 2 行短文本，否则 1440×900 溢出 | 实测 3 行 × 2 卡片 → 961px |

---

## 七、如实报告：未覆盖与已知边界

1. **`StepReactNodeRoutingTest` 不存在**。`Cute-agent-domain/CLAUDE.md` 的「核心测试」列出它，
   但全仓 `find` 无此文件。场景 a 的节点路由因此**无测试覆盖**，结论仅来自读源码。
2. **PlanSolve 执行树已由 `docs/architecture/plansolve-execution-and-orchestration.md` 承接**；PlanSolve 复用 `PrepareAgentContextAssembly` 与 `ReactTurnCloseSupport`，差异是 `ToolScope.PLAN_SOLVE_MAIN_AND_SUB` 与主/子工具池分流。
3. **`agent_stream` 聚合语义已由 `docs/architecture/agent-stream-accumulator-contract.md` 承接**。
4. **当前配置入口是 `CuteConfig`**，已无 `ReactorConfig`；逐项 `@Value` 绑定仍非本文档范围。
5. **未运行任何测试**。本文档是静态分析产物；§五 的测试类表只证明「测试类存在且主题对应」，
   不证明其当前通过。
6. **`sequence` 类型的容纳上限是渲染器固有属性**。同一套约束下，7 张图通过显式
   `viewBox` + 收紧消息间距达成，未使用 `overflow: hidden`、内部滚动容器或缩小字体。

---

## 八、可选能力状态机（2026-12-07 起）

DataAgent 的向量 / ES 能力不再把配置开关当健康状态：

| 概念 | 代码 | 语义 |
|---|---|---|
| 配置意图 | `DataQuerySettings.qdrantConfig.enable` / `esConfig.enable` | 用户是否希望启用；初始化失败不再改写它 |
| 运行状态 | `CapabilityState` | `AVAILABLE` / `DEGRADED` / `DISABLED` |
| 状态快照 | `CapabilityStatus` | 连续失败次数、最近错误、下次重试时间 |
| 状态注册表 | `DataAgentCapabilityRegistry` | 进程内唯一真相源；查询链路只认 `isAvailable` |
| 失败分类 | `CapabilityFailureClassifier` | `UnknownHostException` / 配置错误 → 永久；连接/超时/未知 → 瞬时 |
| 恢复入口 | `DataAgentCapabilityRecoveryService` | 瞬时失败进入 `DEGRADED` 并按 5s→300s 有界退避重试；成功后回到 `AVAILABLE` |
| 启动编排 | `DataAgentInitRunner` + `BoundedCapabilityRetryScheduler` | 单线程有界执行器异步初始化；`force-refresh=true` 仍同步 fail-fast |

查询链路（`DataAgentQueryServiceImpl` / `TableRagService` / `ChatModelInfoService`）在真实调用失败时调用
`reportRuntimeFailure`，因此运行中依赖挂掉也会降级，而不是继续把能力当成可用。

Actuator `health` 暴露 `dataAgentCapability` 组件；`/actuator/health` 的 details 在 dev profile 打开。
