---
title: ReAct 循环与工具执行管线
type: explanation
status: archived
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: zread-import
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---
本页深入剖析 Cute Agent 的**推理-行动运行时内核**——即 ReAct（Reason + Act）范式如何在 Java 领域层被实现为一个可取消、可预算、可恢复、全链路可观测的状态机。我们将从第一性原理出发：一个 Agent 循环本质上是一个「模型提出意图 → 系统兑现意图 → 结果回填上下文」的不动点迭代；本仓库将这条循环拆解为 `BaseAgent`（通用循环骨架）、`ReActAgent`（think/act 契约）、`ReactImplAgent`（LLM 驱动实现）与 `ToolExecutionPipeline`（工具执行管线）四个职责分明的层次，并通过策略树节点 `RunReactLoopNode` 接入上层编排。理解这套管线，是读懂执行账本、工作记忆压缩、人机协作等上层能力的先决条件。建议先阅读 [请求流与 SSE 事件流](8-qing-qiu-li-yu-sse-shi-jian-liu) 建立事件流心智模型，再继续本页。

## 一、分层架构：从策略树到工具内核

ReAct 运行时并非单一大类，而是一条**逐层收窄职责的调用链**。最外层是领域服务层的策略树，`RunReactLoopNode` 作为树中的一个执行节点，负责实例化 `ReactImplAgent`、注入步数上限（来自 `SubAgentDefinition`）、调用 `executor.run(query)`，并捕获三类「让出信号」——`UserInputRequiredException`（询问用户）、`DesktopControlRequiredException`（申请桌面控制）、`PlanApprovalRequiredException`（计划审批）——将其转交对应的 YieldService 做挂起与通知，而不是当作失败处理。这一设计使 ReAct 循环可以在任意一步**暂停并把控制权交还人类**，为 [Human-in-the-loop 人机协作](./15-human-in-the-loop-ren-ji-xie-zuo.md) 提供了底层机制。Sources: [RunReactLoopNode.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/react/step/RunReactLoopNode.java)

向内一层是 `BaseAgent`，它持有所有 Agent 共有的状态：记忆（`Memory`）、可用工具集（`ToolCollection`）、LLM 门面、当前状态（`AgentState`）、步数计数器，以及一个 `final transient ToolExecutionPipeline toolPipeline`。`ReActAgent` 在此之上抽象出 `think()` 与 `act()` 两个原语，并用模板方法 `step()` 将它们串联；`ReactImplAgent` 则是面向工具调用的具体实现——`think()` 调用 `LLM.askTool()` 产生 `List<ToolCall>`，`act()` 消费这批调用并把观测写回记忆。这种「基类管循环不变量、子类管单步语义」的分工，是理解整个系统的第一把钥匙。Sources: [BaseAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java) · [ReActAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ReActAgent.java) · [ReactImplAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ReactImplAgent.java)

下面的类图展示了四个核心类的职责边界与协作关系；注意 `ToolExecutionPipeline` 是 `final` 包私有类，它通过构造注入反过来持有 `BaseAgent` 引用，形成「循环调用管线、管线回调 Agent 能力」的双向协作。Sources: [BaseAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java) · [ToolExecutionPipeline.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java)

```mermaid
classDiagram
    class RunReactLoopNode {
        +doApply() String
        +get() StrategyHandler
        -yieldAndNotify() 三类让出
    }
    class BaseAgent {
        +run(query) String
        +step()* String
        -maxSteps : int
        -currentStep : int
        -state : AgentState
        -memory : Memory
        -toolPipeline : ToolExecutionPipeline
        +writeToolObservationToMemory()
        +executeToolOutcomes()
    }
    class ReActAgent {
        +think()* boolean
        +act()* String
        +step() String
        +finalizeAfterBudget()
    }
    class ReactImplAgent {
        -toolCalls : List~ToolCall~
        -truncatedToolCallId : String
        +think() boolean
        +act() String
    }
    class ToolExecutionPipeline {
        -ledger : ToolLedgerRecorder
        -batchRunner : ToolBatchRunner
        -events : ToolCallEventEmitter
        -timings : ToolTimingTracker
        +executeOne() ToolExecutionOutcome
        +executeBatch() Map
    }
    RunReactLoopNode --> ReactImplAgent : 创建并 run()
    BaseAgent <|-- ReActAgent
    ReActAgent <|-- ReactImplAgent
    BaseAgent --> ToolExecutionPipeline : 持有并委托
    ToolExecutionPipeline --> BaseAgent : 回调 buildFinalLlmObservation()
```

## 二、主循环：BaseAgent.run() 的不变量守卫

`run()` 是整个 Agent 的驱动器，其核心是一个 `while (currentStep < maxSteps && !state.isTerminal())` 循环。每一轮迭代在调用 `step()` 之前依次执行五项守卫：① **取消检查**——`context.isRunCancelled()` 命中断言式短路，将状态置为 FINISHED 并追加 `"Terminated: User stopped"`，防止用户放弃后继续产生副作用；② **预算收尾判定**——`RunBudget.claimFinalization()` 在 token/工具调用接近上限时触发一次纯文本 LLM 调用把现有证据压成最终答案（`finalizeAfterBudget` 注入 `STOP all exploration and do not request or call any tool` 的指引）；③ **步进边界排水**——`drainPendingInjectsIntoMemory()` 把用户中途指导（inbox 用户消息）包装为 `<system-reminder>` 注入记忆，并补投后台子 Agent 完成通知；④ **位置标记**——`context.markExecutionPosition(getName(), currentStep)` 为 LLM 与工具账本提供当前运行位置的关联键；⑤ **上下文水位检查**——`compactWorkingMemoryIfNeeded("step")` 在每步 LLM 前触发工作记忆压缩。只有全部守卫通过，才递增 `currentStep` 并调用 `step()`。Sources: [BaseAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java) · [ReActAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ReActAgent.java)

循环的三个终止出口值得单独辨析，它们直接决定上层 `ReactFinalAnswerResolver` 如何解析结果。正常终止是 `think()` 返回 false 且状态非 ERROR 时，`act()` 判定 `toolCalls` 为空并把最后一条 assistant 消息作为终答，状态置为 FINISHED；预算收尾终止由 `finalizeAfterBudget` 完成；异常终止则包括达到 `maxSteps`（追加 `"Terminated: Reached max steps"`）、LLM think 失败（`ReactImplAgent.think()` 捕获异常后置 `AgentState.ERROR` 并记录 `thinkFailureReason`，`step()` 返回 `"Terminated: LLM think failed: ..."`）以及输出截断（连续 3 次 `LENGTH` 截断后明确失败）。`RunReactLoopNode` 会识别 `Terminated: LLM think failed` 前缀并走入失败终态节点，而不是误判为成功。Sources: [BaseAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java) · [ReActAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ReActAgent.java) · [ReactImplAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ReactImplAgent.java) · [RunReactLoopNode.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/react/step/RunReactLoopNode.java)

## 三、think() 阶段：LLM 决策与截断恢复

`ReactImplAgent.think()` 是 Reason 阶段的实现。它调用 `LLM.askTool(context, messages, systemPrompt, availableTools, ToolChoice.AUTO, ...)`，其中工具定义来自 `availableTools`（`ToolCollection`），流式开关与超时由上下文和配置决定（默认超时 1200 秒）。响应返回后依次经过三步处理：`recoverTruncatedText`（纯文本 `finish_reason=LENGTH` 时最多 4 次重试，用 `ToolChoice.NONE` 的空工具集请求更短终答）、`applyOutputTruncation`（工具调用参数被截断丢弃时，合成一个带 `"{}"` 参数的假 tool call 并标记 `truncatedToolCallId`，使下一轮 `act()` 写入可读失败观测而非误判为模型主动结束）、`appendAssistantMessage`（将 tool_calls 或文本写入记忆，同时通过 `ContextTokenTracker.recordProviderUsage` 更新 token 水位）。在非流式模式下，推理内容与附带工具调用的思考文本还会通过 `sendLlmEvent` 以 `reasoning` / `tool_thought` 事件推给前端。Sources: [ReactImplAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ReactImplAgent.java) · [ReactImplAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ReactImplAgent.java) · [BaseAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java)

截断恢复是这套实现的工程亮点：它把「模型输出超限」这一概率性故障转化为**确定性的下一轮重试信号**。当 `droppedToolNames` 非空时，`applyOutputTruncation` 构造 `ToolExecutionOutcome.failure(..., "OUTPUT_TRUNCATED")`，`act()` 中的 `truncatedToolOutcome()` 甚至会针对 `workspace_write` 给出可操作的拆分建议（大文件拆多个、写骨架后逐段 `workspace_edit` 替换标记、单次 content 不超过 12,000 字符）。连续截断达到 `MAX_CONSECUTIVE_TRUNCATIONS = 3` 时，系统主动失败并提示提高 max_tokens 或进一步拆分，避免空转到 maxSteps。这一机制与 LLM 调用层的协议路由细节参见 [LLM 调用与协议路由](./9-llm-diao-yong-yu-xie-yi-lu-you.md)。Sources: [ReactImplAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ReactImplAgent.java) · [ReactImplAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ReactImplAgent.java)

## 四、act() 阶段：从工具调用到观测回填

`act()` 负责兑现 think 阶段产生的意图，其核心流程可概括为「过滤 → 执行 → 事件 → 写回」。首先过滤掉被截断的假调用，剩余可执行命令交给 `executeToolOutcomes()`（最终委托 `toolPipeline.executeBatch()`）并发执行；随后逐条遍历**原始 toolCalls 列表**（包括被截断的调用），为每条调用发送 `tool_result` SSE 事件并通过 `writeToolObservationToMemory()` 把 `llmObservation` 写入记忆。值得注意的是对「结果缺失」的防御：空 ID 或重复 ID 的工具调用不会写入 outcome 表，`act()` 会补一个 `TOOL_RESULT_MISSING` 显式失败，否则 function_call 模式在写 observation 时会 NPE 且失败原因被吞掉。`writeToolObservationToMemory` 还需兼容两种协议：`STRUCT_PARSE` 模式下没有 tool_use_id 绑定，观测直接拼进 assistant content 并补回工具名；`FUNCTION_CALL` 模式下则通过 `Message.toolMessage(observation, callId, base64Image)` 新增独立的 tool 消息。Sources: [ReactImplAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ReactImplAgent.java) · [BaseAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java)

`tool_result` 事件的发送还有一层展示策略：`BaseAgent.TOOLS_WITHOUT_RESULT_EVENT` 集合中的工具（`code_interpreter`、`deep_search`、`canvas_publish` 等）不单独推送结果事件，因为它们通过产物或结构化事件展示；`TOOLS_REQUIRING_LLM_ARTIFACT_SUMMARY` 集合中的工具（`document_generate`、`deep_search` 等）则在 `buildFinalLlmObservation` 阶段由 `attachToolArtifactSummary` 追加文件摘要，确保模型能精确选择产物文件。失败结果的事件会附带 `status=failed/cancelled` 与 `errorMsg` 字段，供前端区分展示。Sources: [BaseAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java) · [BaseAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java) · [BaseAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java)

## 五、工具执行管线：六阶段流水线

`ToolExecutionPipeline` 的类注释将其概括为「预登记 → 执行 → observation 收口 → 账本/产物/SSE 终态」。它以四个协作类分解横切关注点：`ToolLedgerRecorder`（账本 ID 预登记与写入）、`ToolBatchRunner`（并发调度、超时与取消）、`ToolCallEventEmitter`（SSE running/progress/finished 协议装配）、`ToolTimingTracker`（墙钟时间跟踪）；管线自身只保留编排顺序与单工具执行语义。批量执行 `executeBatch()` 的完整时序如下图所示，注意让出类异常（UserInput/DesktopControl/PlanApproval）在 `handle()` 中被捕获到 `yieldSignal`，批次等待结束后统一抛出，由 `RunReactLoopNode` 转为挂起流程。Sources: [ToolExecutionPipeline.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java) · [ToolExecutionPipeline.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java)

```mermaid
sequenceDiagram
    participant RA as ReactImplAgent.act()
    participant TP as ToolExecutionPipeline
    participant TR as ToolTimingTracker
    participant TL as ToolLedgerRecorder
    participant TE as ToolCallEventEmitter
    participant BR as ToolBatchRunner
    participant TC as ToolCollection

    RA->>TP: executeBatch(commands)
    TP->>TR: start(commands)
    TP->>TL: ensureIds(dispatches, commands)
    TL-->>TP: toolInvocationIds
    TP->>TE: emitRunning(commands, dispatches, mapping)
    par 每个 ToolCall 并发
        TP->>BR: executorFor(toolCall) 选择线程池
        TP->>TP: executeInternal(dispatch, command)
        TP->>TC: executeResolved(toolName, args, context, progressCallback)
        TC-->>TP: resultObject
        TP->>TP: normalizeToolResultPayload + finalizeOutcome
    end
    TP->>BR: await(futures, executionFutures, commands)
    BR-->>TP: 完成/取消/超时/让出信号
    TP->>TP: settle() 写账本 + SSE 终态
    TP-->>RA: Map~callId, ToolExecutionOutcome~
```

### 5.1 单工具执行：executeInternal 的守卫链

`executeInternal()` 是真正调用工具的场所，它在执行前后设置了七道检查：格式校验（function/name 非空）、预解析 dispatch 的 earlyOutcome（如被禁用的延迟工具直接返回失败）、取消检查、`RunBudget.tryAcquireTool()` 预算裁决（超限返回 `EVAL_BUDGET_EXCEEDED` / `EVAL_BUDGET_RESERVE`）、参数解析与 `PlanModeToolPolicy.denyReason()` 策略拒绝、产物源绑定（`context.bindCurrentToolArtifactSource()` 使工具执行期间产生的文件自动归属到当前 toolCall），最后才调用 `agent.getAvailableTools().executeResolved(toolName, args, context, progressCallback)`。日志策略刻意分层：INFO 只记录参数/结果的类型与长度，DEBUG 才以 `SENSITIVE_LOG_FIELD` 正则脱敏后打印完整内容，避免凭证与 PII 泄漏。Sources: [ToolExecutionPipeline.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java)

### 5.2 观测规范化：从原始结果到 LLM 可见文本

`normalizeToolResultPayload()` 解决的核心问题是**同一份工具结果要服务三个消费者**：前端展示（`toolResult` 完整 JSON）、LLM 上下文（`llmObservation` 紧凑投影）、账本（`structuredOutput` 结构化字段）。它对 `ToolResultPayload`、`String`、其他 Object 三种输入形态分别处理，优先使用 `ToolObservationFormatter.format()` 的按工具注册的紧凑投影器，未注册的（MCP/Python/legacy）走 `ToolObservationSerializer.serializePayload()` 兜底，最后统一经过 `ToolObservationBudget.apply(context, toolName, ...)` 做按工具预算裁剪。此外 `toolFailureSignal()` 会递归扫描结果中的 `ok=false`、HTTP 403、连接失败、pytest 未执行等失败信号，防止工具返回 `status=SUCCESS` 却正文承认失败时被「洗白」——但仅最外层的 `status=403` 才算失败，抓取到的网页内容中的 403 是数据而非调用失败。详细观测压缩策略参见 [工作记忆与上下文压缩](./12-gong-zuo-ji-yi-yu-shang-xia-wen-ya-suo.md)。Sources: [ToolExecutionPipeline.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java)

### 5.3 并发、超时与让出工具独占

`ToolBatchRunner` 只负责「等」，不决定单个工具的成功与否。它为 Agent 派发工具（`AgentDispatchTool`）选择 `taskExecutor`，其余工具选择 `toolExecutor`；`await()` 以 100ms 间隔轮询取消信号与截止时间（默认 600 秒，含长运行 Agent 工具时降级为无限等待），超时或取消会 `cancel(true)` 所有未完成的 execution future。值得注意的是任务池饱和时的 CallerRuns 回退：Agent 工具在 task 池满时改为在**当前 ReAct 线程内联执行**（`SubAgentExecutionScope.runInline`），避免父子树互相等待线程死锁。另有 `detectSoleYieldToolViolation()` 强制 `AskUserQuestion`、`ExitPlanMode`、`RequestDesktopControl` 必须独占一轮——否则模型会把用户答复与其他工具结果混在同一批观测中，造成语义混淆。Sources: [ToolBatchRunner.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolBatchRunner.java) · [ToolExecutionPipeline.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java) · [ToolExecutionPipeline.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java)

## 六、模式对比与设计权衡

理解各机制的适用边界，比记住实现细节更重要。下表总结了 ReAct 循环中的关键设计决策及其权衡：

| 维度 | 机制 A | 机制 B | 选择依据 |
|------|--------|--------|----------|
| 工具调用协议 | `FUNCTION_CALL`（独立 tool 消息，带 callId） | `STRUCT_PARSE`（观测拼入 assistant content） | 由 `LlmAskToolProtocol.fromCode(llm.getFunctionCallType())` 决定，写代码时必须兼容两者 |
| 工具调度 | 并发批次（`toolExecutor`） | 内联回退（`SubAgentExecutionScope.runInline`） | 任务池饱和时对 Agent 派发工具降级，避免父子互等 |
| 截断恢复 | 纯文本重试（`ToolChoice.NONE`，最多 4 次） | 合成失败观测（`OUTPUT_TRUNCATED`，最多 3 次） | 终答截断与工具参数截断是两类故障，分别处理 |
| 终止路径 | 正常终答（FINISHED） | 预算收尾 / maxSteps / 让出挂起 | 上层 `ReactFinalAnswerResolver` 依赖不同的终止文案做区分 |
| 结果可见性 | 紧凑投影 `llmObservation`（省 token） | 完整 `toolResult` 落账本（保真） | 同一结果双通道，投影器未注册时序列化兜底 |

Sources: [ReactImplAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ReactImplAgent.java) · [BaseAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java) · [ToolExecutionPipeline.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java) · [ToolExecutionPipeline.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java)

## 七、与相邻子系统的边界

ReAct 循环是运行时内核，但它刻意**不拥有**以下职责，理解边界有助于避免过度归因。账本的持久化与历史回放由 `ToolLedgerRecorder` 写入后交给独立的回放投影体系处理，详见 [执行账本与历史回放](./11-zhi-xing-zhang-ben-yu-li-shi-hui-fang.md)；工作记忆的跨轮 preload 与压缩算法属于 `SessionContextCompactionService`，循环只在步边界调用它，详见 [工作记忆与上下文压缩](./12-gong-zuo-ji-yi-yu-shang-xia-wen-ya-suo.md)；工具的注册、发现与 MCP 集成由 `ToolCollection` / `AgentToolCollectionFactory` 在 Agent 装配阶段完成，循环只消费 `availableTools`，详见 [工具发现与 MCP 集成](./16-gong-ju-fa-xian-yu-mcp-ji-cheng.md)；子 Agent Task 工具的执行走同一管线但使用独立线程池与 `SubAgentExecutionScope`，详见 [多智能体协作与后台任务](./14-duo-zhi-neng-ti-xie-zuo-yu-hou-tai-ren-wu.md)。Sources: [BaseAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java) · [ToolExecutionPipeline.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java) · [RunReactLoopNode.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/react/step/RunReactLoopNode.java)

**下一步阅读建议**：若你想追踪一次工具调用从发生到前端展示的完整链路，继续阅读 [执行账本与历史回放](./11-zhi-xing-zhang-ben-yu-li-shi-hui-fang.md)；若你关注长对话如何避免 token 爆炸，阅读 [工作记忆与上下文压缩](./12-gong-zuo-ji-yi-yu-shang-xia-wen-ya-suo.md)；若你想理解 Agent 如何在人类介入后从挂起点恢复，阅读 [Human-in-the-loop 人机协作](./15-human-in-the-loop-ren-ji-xie-zuo.md)。Sources: [RunReactLoopNode.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/react/step/RunReactLoopNode.java)