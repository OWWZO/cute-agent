# LLM Fallback / Stream Timeout 修复交接报告

> 2026-12-22 核查确认已实现（文档状态未回填），归档。

## 1. 任务目标

修复 Java 主链路中 LLM 超时、网络失败后的 fallback/retry 问题，覆盖以下两个现象：

1. fallback 在异步线程启动时丢失 `agentName`，导致执行账本插入 `agent_name = null`。
2. 上游平台显示请求正常返回，但应用侧 `ReactImplAgent` 仍收到 `TimeoutException` 并将子 Agent 标记为失败。

本报告只描述调查结论和修复要求。接手 agent 需要修改代码并补回归测试。

## 2. 用户现场证据

典型请求为子 Agent：

```text
sub:b4951e7b97ce4f23:43a357ef
sub:1efea8af9f834294:84e262bc
```

已出现过的错误：

```text
Column 'agent_name' cannot be null
```

```text
Unknown status code [524]
stream transient failure before first chunk (attempt 1/6)
```

```text
WebClientRequestException: Connection reset
Request to POST https://.../v1/chat/completions
```

最终上层错误：

```text
ReactImplAgent - sub:... react think error
java.lang.RuntimeException: java.util.concurrent.TimeoutException
```

数据库异常发生在线程：

```text
CompletableFutureDelayScheduler
```

## 3. 代码路径

主路径：

```text
ReactImplAgent.think
  -> LLM.askTool
  -> askToolOnCurrentModel
  -> StreamResponseHandler.handleToolCallStream
  -> LlmRequestRetry.stream
  -> CompletableFuture timeout / upstream error
  -> withFallbackModel
  -> LlmModelFallback.executeFallbackChain
  -> new LLM(fallbackModel).askToolOnCurrentModel
```

关键文件：

- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM.java`
- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmModelFallback.java`
- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmRequestRetry.java`
- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/StreamResponseHandler.java`
- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/AgentRunState.java`
- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/executor/AgentExecutorSupport.java`
- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ReactImplAgent.java`
- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRunner.java`

## 4. 已确认根因

### 4.1 fallback 异步边界丢失执行位置

`AgentRunState` 的 `currentAgentName`、`currentStepNo` 和当前 invocation 使用 `ThreadLocal` 保存。

`BaseAgent.run` 在 Agent 工作线程上调用：

```java
context.markExecutionPosition(getName(), currentStep);
```

但 `LLM.withFallbackModel` 的 `primary.handle(...)` 可能在 `CompletableFutureDelayScheduler` 上执行。该线程没有原工作线程的 `ThreadLocal` 值。

因此 fallback 调用进入 `LLM.startLlmInvocation` 时：

```java
.agentName(context.getAgentRunState().getCurrentAgentName())
.stepNo(context.getAgentRunState().getCurrentStepNo())
```

会得到 `null`。

`AgentExecutionRecorderImpl.createLlmInvocation` 当前会捕获数据库异常并 fail-open 返回 `null`，所以该问题主要导致 fallback invocation 账本缺失，同时制造高噪音二次错误；它不是 HTTP 524 或最终超时的直接根因。

修复不能只补 `agentName`，至少要同时保证 `agentName` 和 `stepNo` 在 fallback invocation 中来自原始调用位置，而不是从 fallback 回调线程的 `ThreadLocal` 重新读取。

### 4.2 流式 `orTimeout` 不取消上游请求

function-call 流式路径在 `LLM.java` 中使用：

```java
streamResponseHandler.handleToolCallStream(...).orTimeout(timeout, TimeUnit.SECONDS)
```

JDK `CompletableFuture.orTimeout` 只会将 Future 置为异常完成，不会取消底层 Reactor `Flux` 订阅或 HTTP 请求。

`StreamResponseHandler` 当前只在协作式 run cancellation 时尝试 dispose，上游流因 timeout 结束时没有对应的取消桥接。

结果可能是：

```text
本地 Future: 已经 TimeoutException，且状态不可逆
底层 HTTP: 仍在执行或继续重试
第三方平台: 最终记录 200 / 正常生成
```

因此第三方平台的“正常返回”可能是本地 timeout 之后到达的迟到响应。它不能改变已经异常完成的 CompletableFuture。

还要注意，`StreamResponseHandler` 的订阅回调可能在 Future timeout 后继续收到 chunk；需要避免 timeout 后继续向前端推送迟到内容或与 fallback 内容交错。

### 4.3 应用成功需要完整流终止，不只是 HTTP 200

`StreamResponseHandler` 只有在流的 `onComplete` 中构造成功的 `ToolCallResponse`；`onError` 直接完成异常。

所以以下情况都可能让应用失败，即使上游服务端已经生成了结果：

- 响应生成成功，但连接在返回途中被 reset。
- 没有收到完整的 SSE 结束信号，例如 `[DONE]`。
- 收到了部分 chunk，之后连接断开。
- 上游响应格式被 Spring AI / WebClient 聚合器判定为异常。

日志中的 `Connection reset` 是应用接收侧失败的直接证据。

### 4.4 retry 只覆盖首 chunk 之前

`LlmRequestRetry.stream` 的 retry 条件包含：

```java
!emitted.get() && isTransient(error)
```

也就是说，收到首个 chunk 后再连接 reset，不会透明重开同一条流。这是为了避免重复向前端发送部分响应，但接手 agent 需要确认：

- 这种失败是否应交给下一个 fallback model。
- 已经发送过的前端内容如何避免和 fallback 内容重复。
- 超时/取消后旧订阅是否确实 dispose。

## 5. fallback 成功为何仍可能显示失败

从当前 `CompletableFuture` 链的语义看，如果同一次 `LLM.askTool` 调用中的 fallback Future 真正正常完成，`withFallbackModel(...).thenCompose(...)` 会返回 fallback 结果，不会再把 primary 的 `TimeoutException` 重新返回。

因此“第三方显示成功，但应用最终失败”只能归入以下几类：

1. 第三方成功是本地 timeout 之后的迟到响应，Future 已不可逆地失败。
2. 第三方成功对应 primary/fallback 的另一轮 retry attempt，不是最终等待的那一轮。
3. 同一子 Agent 在 fallback 成功后进入了下一个 ReAct step，后续 LLM invocation 又失败。
4. 上游 HTTP 200 之后，应用侧没有收到完整 SSE 终止事件，`StreamResponseHandler` 没有完成成功 Future。
5. 运行中的部署包与当前源码不一致，或相关日志中间缺失。

`LLM.java` 中的 `call llm askTool` 只代表开始发送请求，不代表成功。流式 function-call 成功后，应用侧应能看到类似：

```text
[LLM-RESP] kind=askTool model=...
```

该日志比第三方平台的“正常返回”更能证明应用 Future 已完成。

## 6. 时间线注意事项

用户给出的两条时间：

```text
13:58:50.465  call llm askTool
14:00:02.834  react think error TimeoutException
```

相差约 72 秒，而当前 `ReactImplAgent.think` 传给 `LLM.askTool` 的 timeout 是 300 秒。

这说明不能直接把这两行认定为同一次 fallback invocation。需要检查：

- 中间是否存在同一个 `requestId` 的其它 `call llm`。
- 是否发生了多个 ReAct step。
- 是否有 fallback 切换日志被截断。
- 运行中的 class 是否来自当前 commit。

## 7. 建议修复边界

### 7.1 必须修复

- fallback invocation 显式携带原始执行位置，不能依赖 fallback 回调线程的 `ThreadLocal`。
- `agent_name` 必填约束下，任何正常 LLM invocation 都不能向 DAO 传入 `null`。
- 流式 timeout 必须能取消底层订阅/HTTP 请求，或至少阻止 timeout 后继续处理和推送流事件。
- primary timeout/error 后，fallback 的最终成功结果必须真正返回给 `ReactImplAgent`。
- fallback 最终失败时，必须返回最后一个真实错误，并正确完成 invocation 状态。
- 每个 retry/fallback attempt 必须能按 `requestId`、`model`、`invocationSeq` 和阶段区分。

### 7.2 不要做

- 不修改 `ai_agent_llm_invocation.agent_name` 为可空。
- 不使用固定字符串伪造真实 `agentName`，例如随意写 `unknown` 或 `fallback`。
- 不把旧 `ai_agent_message*` 或 transcript 表接回主路径。
- 不新增第二套执行账本。
- 不修改 `schema.sql`，本问题不是 schema 设计问题。
- 不覆盖工作区中其他 agent 正在进行的未提交改动。
- 不把 `application-dev.yml` 中已有的凭证复制到日志、测试或报告中。

## 8. 建议测试

### 8.1 fallback 上下文传播测试

构造 `AgentContext` 和 `AgentRunState`，在测试线程标记：

```text
agentName = subagent:DeepSearch
stepNo = 3
```

让 primary Future 在另一个线程异步失败，再让 fallback 在同一个异步线程启动。断言 recorder 收到的 `LlmInvocationStartRecord` 仍包含：

```text
agentName = subagent:DeepSearch
stepNo = 3
```

同时断言 fallback 成功时最终 `askTool` Future 成功完成。

### 8.2 流式 timeout 取消测试

使用可观察的 `Flux` / `Disposable`：

1. primary stream 在 timeout 前不完成。
2. timeout 后断言底层订阅被 dispose，或后续 chunk 不再向 printer 推送。
3. fallback 成功时只看到 fallback 的有效结果。
4. provider/Flux 迟到完成不能改变已经失败的本地 Future。

### 8.3 524 / connection reset 测试

- 524 在首 chunk 前：确认 retry 次数和 fallback 顺序。
- connection reset 在首 chunk 前：确认 retry 和 fallback。
- connection reset 在部分 chunk 后：确认不会重复推送或遗留 RUNNING invocation。
- fallback 返回非流式/流式成功：确认 `ReactImplAgent` 收到成功结果。
- 所有 fallback 都失败：确认最终错误是最后一个真实错误。

### 8.4 多 step 关联测试

同一 `requestId` 让第一步 fallback 成功，第二步失败。断言最终状态确实由第二步决定，并且日志/账本能够区分两次 `invocationSeq`，避免把第一步成功误认成整轮成功。

## 9. 当前验证结果

调查期间没有修改 Java 代码。

已执行并通过：

```powershell
mvn -pl Reactor-agent-domain test '-Dtest=org.wwz.ai.test.domain.LlmModelFallbackTest,org.wwz.ai.domain.agent.runtime.llm.LlmModelFallbackChainTest' '-DskipTests=false'
mvn -pl Reactor-agent-app test '-Dtest=org.wwz.ai.test.spring.ai.StreamResponseHandlerTest' '-DskipTests=false'
```

当前测试只覆盖通用 fallback 链和流处理器的正常行为，没有覆盖本报告中的真实 LLM 异步 fallback、timeout cancellation 和账本上下文传播。

## 10. 接手后的完成标准

修复完成后，需要能回答并用测试证明：

1. primary 发生 524 / reset / timeout 时，fallback 是否真的启动。
2. fallback 启动在哪个线程，为什么仍能拿到正确的 `agentName` 和 `stepNo`。
3. fallback 的应用侧 Future 是否收到完整终止事件并成功完成。
4. 上游迟到响应是否已取消或被忽略，不再污染前端事件。
5. 同一 request 的多个 invocation/step 是否能被准确区分。
6. 整个过程中不再出现 `Column 'agent_name' cannot be null`。
