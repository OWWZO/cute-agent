---
title: 输出截断与实时流展示缺陷修复计划
status: in-progress
owner: wwz
created: 2026-11-24
last_reviewed: 2026-11-24
scope: Cute-agent / ReAct 输出截断 + 输出上限 + 实时时间线顺序 + 回复去重
supersedes:
superseded_by:
---

# 输出截断与实时流展示缺陷修复计划

## 0. 实施状态（2026-11-24）

| 阶段 | 状态 | 落地内容 |
| --- | --- | --- |
| Phase 0 回归测试 | 已完成 | 后端 `StreamResponseHandlerTruncationTest`(3)、`ReactTruncatedToolCallTest`(3)；前端新增 3 个用例 |
| Phase 1 截断 → 工具失败 | 已完成 | `StreamResponseHandler` 上报 dropped 工具；`ReactImplAgent` 合成占位调用并写失败观测，连续 3 次止损 |
| Phase 2 上限 100,000 | 已完成 | `CuteRuntimeDependencies` + `LlmModelCatalog` 两处默认值 |
| Phase 3 工具描述引导 | 已完成 | `WorkspaceWriteTool` 描述增加「单次 ≤12k、大文件拆多文件」 |
| Phase 4 实时时间线 | 部分完成 | 采用「开段锚点 + 封口插回原位」，未整体切换数据源（Option A 留待观察） |
| Phase 5 回复去重 | 已完成 | `llm_retry` 清空未完成正文；同 messageId 的 isFinal 快照原位更新 |
| Phase 6 Todo 归一 | 已完成 | `TodoWrite` 工具卡归为 notice，不再被 `write` 关键字误判成 edit |
| Phase 7 失败态 UI | 部分完成 | 终止时把半截正文替换为可读说明，run 置 ERROR；专用错误卡与「继续」按钮未做 |

验证：`mvn -pl Cute-agent-domain -am test -Dtest='StreamResponseHandler*Test'` 14/14；
`mvn -pl Cute-agent-app -am test -Dtest=ReactTruncatedToolCallTest,PlanSolveStep2ReactPathTest` 8/8；
`pnpm exec vitest run src/utils/chat.test.ts src/components/Dialogue/agentProcessModel.test.ts` 139/139；
`pnpm exec tsc -b` 通过。

> 目标：修复「模型输出被截断后 ReAct 静默结束」「工具卡 / Todo 出现在助手中间回复前面」
> 「实时助手回复重复」三类问题。
>
> 结论先行：**提高 `max_tokens` 要做，但光调高不够**。这次 16,384 的预算被 reasoning
> 和工具参数一起吃满，调到 100,000 后同类文件不会被截断。但只要还存在截断可能，
> 「截断后仍被标记成功」就是更危险的缺陷。所以两件事一起做：
> 先把预算调够，再把截断明确变成一次失败的工具调用，让模型在下一轮自己分段写。

## 1. 结论

### 1.1 调高 `max_tokens` 能做到什么、做不到什么

要做，而且要一次调够。

- 这次 `finish_reason=LENGTH` 的直接原因，是**请求里带的 `max_tokens=16384` 被用完**，
  供应商在工具参数 JSON 中途停下。调到 100,000 后，同类任务
  （reasoning 约 8k + 工具参数约 12k）有近 5 倍余量，不会再被截断。
- 但它做不到两件事：供应商如果不支持这么大的输出，请求会直接报错或被网关截断；
  模型仍可能生成超过 100k 的单次输出（实际几乎不会）。
- 最危险的不是截断本身，而是截断之后的语义：工具参数不完整被丢弃，`toolCalls` 变空，
  ReAct 把「无法执行」当成「模型主动结束」，最后仍返回成功。这个必须单独修。
- 推理 token 也计入同一个 completion 上限。这次 16,384 里有 8,314 是 reasoning，
  真正留给工具参数的只有约 8,000 token。

建议的优先级：

1. **P0：截断必须表现为一次失败的工具调用，不能静默成功。**
2. **P1：把默认输出上限从 16,384 提高到 100,000，并支持按模型配置。**
3. **P1：工具描述里明确「大文件拆多文件写」，让模型首次就少撞墙。**
4. **P1：前端时间线单一来源 + 回复去重（Phase 4 / 5）。**

### 1.2 这次到底在写什么、为什么这么多 token

这次 run 的收尾文案是：

> 我将把数据下载、回测引擎、敏感性网格、图表和 HTML 报告整合为一个可复跑脚本，
> 然后一次执行并核验产物。

截断日志的尾部已经出现 HTML 报告模板：

```text
<p class="muted">本地缓存：data/sp500_daily.csv；共 {len(prices)} 条日线
```

因此它不是「在聊天里说了很多话」，而是在**一次 `workspace_write` 里生成一个单体文件**：
数据下载、双均线回测、参数敏感性网格、图表、HTML/CSS/JS 报告模板全部塞进同一个脚本。

token 构成：

| 项目 | 数值 | 说明 |
| --- | --- | --- |
| `completion_tokens` | 16,384 | 已到上限 |
| `reasoning_tokens` | 8,314 | 一半以上花在推理 |
| 截断时工具参数长度 | 25,214 字符 | 还不是完整文件 |
| 最终正文 | 53 字符 | 只有开头那句「我将把……」 |
| `tool_call_count` | 0 | 因为工具调用被丢弃 |

所以「为什么输出这么多」的答案不是模型啰嗦，而是：

- 它选择了**单体脚本 + 内嵌 HTML 报告**，而不是拆成多个文件；
- 在动手写文件前先花了 8,314 个推理 token；
- HTML/CSS/JS、中文标签和长模板让工具参数迅速膨胀；
- 当前工具描述和提示词没有「大文件拆多文件」的约束，模型没有理由主动拆。

## 2. 证据

### 2.1 账本证据

会话：`session-1795498634942-8308`  
run：`1795498636638-370`  
失败调用：`ai_agent_llm_invocation.id = 17569`，`invocation_seq = 10`

```sql
SELECT id, finish_reason, tool_call_count, completion_tokens,
       reasoning_tokens, CHAR_LENGTH(response_text) AS text_len
FROM ai_agent_llm_invocation
WHERE id = 17569;
```

实测：

| id | finish_reason | tool_call_count | completion_tokens | reasoning_tokens | text_len |
| --- | --- | --- | --- | --- | --- |
| 17569 | `LENGTH` | 0 | 16384 | 8314 | 53 |

run 最终状态为成功，`final_summary_text` 就是那 53 个字符的开头句。也就是说，
**模型没有完成 Todo 第 3 项「编写双均线回测框架与敏感性分析脚本」，但整个 run 被记成了成功。**

### 2.2 日志证据

```text
26-11-24.13:41:08.997 WARN StreamResponseHandler
1795498636638-370 drop incomplete tool call:
name=workspace_write, argsLength=25214, tail=...<p class="muted">本地缓存...
```

紧接着：

```text
26-11-24.13:41:09.023 INFO CloseTurnNode
React Close: final answer for requestId: 1795498636638-370
```

### 2.3 账本时间线顺序是正常的

同一 run 的 `ai_agent_timeline_item` 顺序为：

```text
llm:17560 → tool → llm:17561 → tool → ... → llm:17569 → run-final
```

这说明持久化数据没有乱序。用户看到的 Todo / 工具卡跑到回复前面，是**实时展示层**的问题，
刷新后按账本回放就恢复正常。

### 2.4 代码断点

| 位置 | 当前行为 | 问题 |
| --- | --- | --- |
| `StreamResponseHandler.java:901` | 工具参数不是完整 JSON 时 `return null`，只打 warn | 截断信息没有传给上层 |
| `ReactImplAgent.java:186` | `toolCalls` 为空就 `setState(FINISHED)` | 无法区分「模型主动结束」和「工具被丢弃」 |
| `BaseAgent.java:292` | 主循环只检查 `currentStep < maxSteps && !state.isTerminal()` | 一旦误判 FINISHED 就直接退出 |
| `CuteRuntimeDependencies.java:432` | 默认 `llm.default.max_tokens=16384` | 只是上限，不是截断检测 |
| `ui/src/utils/chat.ts:828` | 当前轮正文先放 `conclusion`，终结帧才封口进时间线 | 实时阶段正文在底部，工具卡已在上方 |
| `ui/src/utils/chat.ts:1441` | `tool_call_delta` 到达即插入工具卡 | 到达顺序不等于语义顺序 |
| `ui/src/utils/chat/sessionTimelineChat.ts:277` | canonical tasks 与实时 `chat.conclusion` 混合投影 | 两套来源可能短暂重复/错位 |
| `ui/src/components/Dialogue/agentProcessModel.ts:169` | 只把 `messageType=session_tasks` 当 notice | `TodoWrite` 工具卡仍按普通步骤参与排序 |

## 3. 缺陷定性

| 编号 | 现象 | 定性 | 责任层 | 优先级 |
| --- | --- | --- | --- | --- |
| A | 输出截断后 ReAct 静默结束并标成功 | 真实缺陷，且会伪装成正常完成 | 后端 Agent / LLM 流 | P0 |
| B | 单体大文件一次写入，容易撞输出上限 | 输出预算偏低 + 缺少拆分引导 | 配置 / 工具描述 | P1 |
| C | 实时阶段工具卡出现在助手中间回复前面 | 展示层缺陷 | 前端时间线 | P1 |
| D | 同一次调用的回复重复 | 展示层缺陷，重试/重复终结帧均可触发 | 前端流式状态 | P1 |
| E | TodoWrite 工具卡参与执行步骤排序 | 展示层缺陷 | 前端时间线 | P2 |
| F | 刷新后顺序、重复都恢复 | 非缺陷，说明账本正确 | 无 | - |

## 4. 修复方案

### Phase 0：先补可复现测试

不先改行为，先把这次故障固化成测试。

#### 后端

新增一个 `StreamResponseHandler` 测试，模拟：

1. 模型流式输出一段正文；
2. `workspace_write` 参数在 JSON 中途截断；
3. `finish_reason=LENGTH`；
4. 断言不能得到「空 `toolCalls` + 正常完成」。

建议测试名：

```text
StreamResponseHandlerTruncationTest
  - incompleteToolCallIsReportedAsTruncated
  - truncatedResponseDoesNotProduceSilentSuccess
```

新增一个 `ReactImplAgent` / `BaseAgent` 测试：

```text
ReactTruncatedToolCallTest
  - truncatedToolCallDoesNotFinishRun
  - truncatedToolCallBecomesToolErrorObservation
```

#### 前端

在 `ui/src/utils/chat.test.ts` 补三条真实帧序列：

```text
1. agent_stream 增量 → tool_call_delta → agent_stream isFinal(moreRounds=true)
   断言时间线顺序是 [助手回复, 工具卡]，不是 [工具卡, 助手回复]

2. 同一次 llmInvocationId 的失败重试：
   第一段正文 → llm_retry → 第二段相同正文 → isFinal
   断言最终只有一条助手回复

3. 同一个 isFinal 快照重复投递两次
   断言只封口一次，不产生第二条相同文本
```

在 `agentProcessModel.test.ts` 补：

```text
TodoWrite 工具卡 + session_tasks 同时存在时，只形成一个 Todo 节点，不计入执行步骤
```

### Phase 1：截断检测与错误语义（P0）

目标：**只要工具调用因为 `LENGTH` 被丢弃，就绝不允许静默 FINISHED。**

#### 1.1 在流式解析层记录丢弃事实

`StreamResponseHandler.ToolCallAccumulator.toToolCall()` 目前直接 `return null`。
改为返回一个结构化结果，例如：

```java
record ToolCallBuildResult(
    ToolCall toolCall,
    boolean truncated,
    String toolName,
    int argsLength
) {}
```

`buildToolCalls` 汇总出：

```java
int droppedToolCallCount;
List<String> droppedToolNames;
```

并把这些字段放进 `LLM.ToolCallResponse`。建议新增：

```java
private boolean truncated;
private int droppedToolCallCount;
private List<String> droppedToolNames;
```

注意：这是**内部协议字段**，不需要进入前端普通渲染。

#### 1.2 把截断变成一次「工具调用失败」

这是本计划的核心改动，也是最省事的一层：**不引入恢复状态机，直接复用现有的工具失败通道。**

现在的链路：

```text
模型输出 {"path": "...", "content": "....        <- JSON 中途被截断
  → 参数不是合法 JSON
  → StreamResponseHandler 丢弃 tool call
  → toolCalls 为空
  → ReactImplAgent.set(FINISHED)  → run 成功
```

目标链路：

```text
模型输出 {... "content": "....  + finish_reason=LENGTH
  → 丢弃不完整参数，但保留「哪个工具、参数多长」
  → 合成一次 tool_call(workspace_write, arguments="{}")
  → 写入一条工具失败观测：
     {"ok": false, "error": "output_truncated", "message": "..."}
  → 本轮不 FINISHED，正常进入下一轮 while
  → 模型看到失败，改成拆文件 / 小步写
```

这样不需要新增恢复引擎、不需要重放，也不会有「恢复到一半状态不一致」的问题。

实现约束：

1. **必须补一条工具结果。** 历史里 assistant 的 `tool_calls` 必须配一条 tool 消息，
   否则下一次请求会被供应商拒绝。参数不完整时用 `{}` 占位即可。
2. **失败文案要可行动**，不能只说「失败了」：

```text
本次 workspace_write 未执行：模型输出达到上限被截断，参数不完整。
请拆分后重写：
- 把大脚本拆成多个文件，分别写入；
- 或先写含唯一标记的骨架，再用 workspace_edit 逐段替换该标记；
- 单次 content 建议不超过 12,000 字符。
```

3. **不要用半截参数续写。** 截断点落在 JSON 字符串中间，续写不可靠；重新生成才稳。
4. **连续截断要止损。** 同一个工具连续 2 次因截断失败，第 3 次直接结束 run 并报
   「输出上限仍然不足」，避免空转到 `maxSteps`。

#### 1.3 纯文本被截断的情况

没有工具调用、但 `finish_reason=LENGTH` 的回答同样不能当成功：

- run 标记为 `FAILED`（或新增 `TRUNCATED`）；
- 保留已完成的工具与 Todo 状态；
- 结论区显示「模型输出被截断，回答不完整」。

判断标准建议：

- `finishReason=LENGTH`：一律视为不可信完成。
- `droppedToolCallCount > 0`：一律视为不可信完成。
- 只有「没有截断 + 有符合 answer contract 的终答」才允许 FINISHED。

#### 1.4 增加可观测性

日志至少包含：

```text
requestId
llmInvocationId
finishReason
completionTokens
reasoningTokens
droppedToolNames
droppedArgsLength
```

前端错误卡文案建议：

> 模型输出被截断，本次写入没有执行。已在下一轮提示模型拆开重写。

不要继续显示「任务已完成」。

### Phase 2：提高输出上限到 100,000（P1）

不做 append、不做分块工具；只把预算调到够用，并让配置真正生效。

#### 2.1 改默认值

| 位置 | 当前 | 改为 |
| --- | --- | --- |
| `CuteRuntimeDependencies.java:432` | `parseInt(..., 16384)` | `100000` |
| `LlmModelCatalog.java:306` | `.maxTokens(16384)` 硬编码 | `100000` |

`LlmModelCatalog` 这处不能简单置 0：`OpenAiResponsesProbeAdapter` 和
`OpenUiAutofixService` 会直接消费 `modelCatalog.resolve(...)`，不经过
`enrichSamplingFromYml`；给 0 会让它们把 `max_tokens=0` 发出去。所以两处统一成 100,000。

#### 2.2 这条链路上的实际约束

- 模型：`group/deepseek`
- 数据库 `ai_client_model.context_window`：`1,000,000`
- 本次失败请求 `prompt_tokens`：`22,185`

22,185 输入 + 100,000 输出 = 122,185，远小于 1,000,000，不会撞上下文窗口。
已用同一网关实测：`max_output_tokens=100000` 的请求正常返回 `completed`，
说明网关接受这个上限，不会在入口直接 400。

#### 2.3 按模型覆盖

`LLMSettings.maxTokens` 已经支持按模型生效，在模型配置里写 `max_tokens` 即可覆盖默认值。
如果某个模型自身最大输出只有 32k / 64k，就必须在该模型上单独配置较小的值，
否则供应商会直接拒绝请求。

#### 2.4 防止「调了但供应商不支持」

1. 启动日志打印每个模型的生效 `maxTokens`，避免以为改了其实没生效。
2. 保留 `finish_reason=LENGTH` 检测（Phase 1）作为唯一可信信号：
   配置再大，也以供应商实际返回为准。
3. 如果供应商直接报参数越界，回退到该模型已知的安全值并告警，不要静默降级。

#### 2.5 代价

- 100,000 是天花板不是目标：模型写完就停，不会为了凑数把 token 填满；
- 普通回答的耗时和成本不变，只有真正需要长输出时才会用满；
- 最坏情况下的单次延迟会变长，需要观察长任务的超时配置；
- 这一层只降低截断概率，不代替 Phase 1 的错误语义。

### Phase 3：工具描述与提示词引导（P1）

不改 `workspace_write` 的契约，只让模型**第一次就别写一个两万字符的单体文件**。

在 `WorkspaceWriteTool.getDescription()` 里补：

- 单次 `content` 建议不超过 12,000 字符；
- 大脚本拆成多个文件（数据、引擎、报告模板分开）；
- HTML 报告不要把 CSS / JS 全内嵌，拆成独立文件；
- 需要续写时，先写含唯一标记的骨架，再用 `workspace_edit` 替换标记。

同时在系统提示里保留一条通用原则：

```text
生成代码时优先多文件、小文件；单个文件预计超过约 12k 字符时先拆分。
```

这一层不改任何执行逻辑，风险最低，可以先上。

### Phase 4：实时时间线只保留一个权威来源（P1）

当前 `ChatView` 在 canonical timeline 一有内容后，就用它重投影 `tasks`；
但结论区在没有 `run-final` 之前仍回退到控制流的 `chat.conclusion`。
这就是实时阶段顺序错位和重复的温床。

建议二选一：

#### 方案 A（推荐，改动小）

- `RUNNING` 期间只使用实时控制流渲染。
- 收到 canonical `run-final` 后，再整体切换到账本投影。
- 切换时保留滚动位置和已展开的卡片。

优点：不会出现两套来源混排；刷新前后最终结构一致。

#### 方案 B（改动大）

- 让 canonical timeline 从第一帧起就包含完整正文和稳定 `orderKey`。
- 所有可见行统一按 `orderKey + subOrder` 排序。
- 不再使用 `chat.conclusion` 回退。

建议先做 A，等 Phase 1–3 稳定后再评估 B。

无论选哪个，都要改掉这个混合规则：

```text
canonical tasks + 实时 chat.conclusion
```

### Phase 5：助手回复去重（P1）

#### 6.1 封口幂等

`handleAgentStreamMessage` 封口中间轮时增加身份键：

```text
llmInvocationId + messageId
```

如果同一条助手文本已经封口过：

- 不新建 segment；
- 不重复 push 到 `multiAgent.tasks`；
- 用更长的文本原位替换，而不是追加。

#### 6.2 重试时清空临时正文

收到 `llm_retry` 时：

- 如果当前 `conclusion` 属于同一个 `llmInvocationId`，清空该次尝试的临时正文；
- 或在 `TimelineStore` 中记录 attempt epoch，旧 attempt 的 delta 不再累加；
- 最终只保留成功 attempt 的正文。

当前 `llm_retry` 只更新提示条，没有任何流状态重置，这是重复的直接缺口。

#### 6.3 重复终结帧

对同一个 `isFinal` 快照：

- 如果已有相同 `llmInvocationId + messageId` 的封口段，直接忽略；
- 如果文本相同但身份不同，记录一次诊断日志，不重复渲染。

建议在 `timelineDiagnostics` 中增加一个 `duplicate_agent_stream_final` 计数，
方便下一次线上复现时直接确认。

### Phase 6：Todo 展示归一（P2）

`TodoWrite` 目前会留下两张事实：

1. `tool_call` 工具卡，`toolName=TodoWrite`，显示 `Todo 5 todos`；
2. `session_tasks` 通知，渲染任务状态变化。

但 `agentProcessModel` 只把 `messageType=session_tasks` 当 notice，
所以第 1 张仍按普通执行步骤参与排序。

建议：

- `resolveProcessStepKind` 增加 `toolName === "todowrite"` 判定，归为 `notice`；
- 或直接在时间线隐藏 TodoWrite 工具卡，只保留 `session_tasks`；
- 两者只能保留一个可见节点，且不计入「执行了 N 个步骤」。

### Phase 7：失败态 UI（P0/P1）

当 Phase 1 判定截断、模型按提示重写仍然失败：

- run 状态改为 `FAILED` 或新增 `TRUNCATED`；
- 不要发送成功 `result`；
- 时间线保留已完成的工具和 Todo 状态；
- 结论区显示可操作错误卡：

```text
模型输出被截断，文件未写入。
[继续分段写入] [查看原始错误]
```

如果模型在下一轮改成分段 / 多文件写入并成功：

- 显示一条轻量提示「本次写入因输出截断已拆开重写」；
- 只有文件实际写入并校验通过后，才把 Todo 标完成。

## 5. 验收标准

### 5.1 后端

- [ ] `finish_reason=LENGTH` 且工具调用被丢弃时，run 不得以 `SUCCESS` 结束。
- [ ] `toolCalls` 为空但存在 `droppedToolCallCount > 0` 时，`ReactImplAgent` 不得 `FINISHED`。
- [ ] 截断日志包含 `requestId`、`llmInvocationId`、工具名、参数长度、finishReason。
- [ ] 截断的工具调用会产生一条 `ok=false` 的工具观测，并进入下一轮 while。
- [ ] 同一个工具连续 2 次截断后，run 以明确错误结束，不空转到 `maxSteps`。
- [ ] 生效的 `maxTokens` 在启动日志可见，默认值为 100,000。
- [ ] `LlmModelCatalog` 不再把 `maxTokens` 硬编码为 16,384。

### 5.2 前端

- [ ] 同一帧序列在实时与刷新后得到相同的时间线顺序。
- [ ] 中间回复不会因为工具卡先到而沉到底部。
- [ ] 同一次 `llmInvocationId` 的重试不会产生重复正文。
- [ ] 重复 `isFinal` 快照不会产生第二条相同助手文本。
- [ ] `TodoWrite` 只形成一个 Todo 展示节点，不计入执行步骤。
- [ ] 截断失败时显示明确错误，不显示「任务已完成」。

### 5.3 回归

- [ ] 现有 `agent_stream` 行模型测试全部通过。
- [ ] 现有工具卡顺序、文件卡、子 Agent 嵌套测试全部通过。
- [ ] 刷新、切换会话、断线续流后不出现新的重复或丢卡。

## 6. 测试计划

### 后端

```bash
mvn -pl Cute-agent-domain -am test -DskipTests=false \
  -Dtest='StreamResponseHandlerTruncationTest,ReactTruncatedToolCallTest'

mvn -pl Cute-agent-app test -DskipTests=false \
  -Dtest='*BoundaryTest,ReplayAgentStreamRowModelTest'
```

### 前端

```bash
cd ui
pnpm exec vitest run \
  src/utils/chat.test.ts \
  src/utils/chat/sessionTimelineChat.test.ts \
  src/components/Dialogue/agentProcessModel.test.ts \
  src/components/Dialogue/AgentStepTimeline.test.tsx \
  src/components/ChatView/useConversationStream.test.ts

pnpm exec tsc -b --pretty false
pnpm exec eslint <本次改动文件>
```

### 手工回归

1. 复现原任务：S&P500 双均线 + 敏感性 + HTML 报告。
2. 人为把 `max_tokens` 调低到 4,096，确认截断表现为工具失败、模型在下一轮改成分段 / 多文件写入。
3. 人为制造 `finish_reason=LENGTH`，确认 UI 显示截断错误且 run 不是成功。
4. 在流式过程中刷新，确认顺序和重复情况与刷新前最终状态一致。
5. 连续触发两次 `TodoWrite`，确认只出现一个 Todo 节点。

## 7. 风险与非目标

### 风险

- 提高 `max_tokens` 可能超出供应商真实能力，导致请求直接失败；
  `group/deepseek` 已实测接受 100,000，其他模型上线前要逐个确认。
- 提高上限会增加单次请求的最坏耗时和成本，需要观察延迟。
- 合成空参数 `tool_call` 可能被个别供应商校验拒绝，需要按 `apiMode` 分别验证。
- 连续截断的止损阈值定得太小会误伤正常的大文件写入，需要按实际数据调整。
- 前端从「混合源」切到「单一源」可能重新引入「终答晚到」问题，必须用 `run-final` 门控并补测试。
- 把 `TodoWrite` 归为 notice 后，要确认工作区/右侧任务面板仍能拿到工具事实。

### 非目标

- 不通过简单删除 `finish_reason` 判断来掩盖截断。
- 不为所有模型统一翻倍 `max_tokens`。
- 不重构整个 SSE / TimelineItem 协议。
- 不修改 Execution Ledger 表结构，除非 Phase 1 的可观测字段确实无法放在现有 invocation 行。
- 不合并 Spec Kit 与 OpenSpec 文档体系。

## 8. 实施顺序与预估

| 阶段 | 内容 | 依赖 | 预估 |
| --- | --- | --- | --- |
| Phase 0 | 截断、顺序、重复的回归测试 | 无 | 0.5–1 天 |
| Phase 1 | 截断 → 工具失败 + 禁止假成功 + 日志 | Phase 0 | 1–1.5 天 |
| Phase 2 | 输出上限 16,384 → 100,000 | Phase 0 | 0.5 天 |
| Phase 3 | 工具描述与提示词引导 | 无 | 0.5 天 |
| Phase 4 | 实时时间线单一来源 | Phase 0 | 1–2 天 |
| Phase 5 | 助手回复封口幂等 + 重试重置 | Phase 0 | 1 天 |
| Phase 6 | Todo 展示归一 | Phase 0 | 0.5 天 |
| Phase 7 | 截断失败态 UI | Phase 1 | 0.5 天 |

建议先合并 Phase 0 + 1 + 2，一次解决「截断却成功」和「预算不够」；
再做 Phase 4 + 5，解决用户当前最直观的乱序和重复；
Phase 3 成本最低，可以随时先上。
