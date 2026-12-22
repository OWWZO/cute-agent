# 会话预览事件语义统一修复计划

> 2026-12-22 核查确认已实现/已被后续重构覆盖（文档状态未回填），归档。

日期：2026-11-28  
范围：`D:\Java Code\ai-agent\Cute-agent`  
状态：待实施  
优先级：P0  
目标问题：主 Agent 会话预览把 WebFetch 内部模型抽取结果当成最终回复展示；主会话和子会话预览行为分叉；实时链路与回放重建链路靠猜字段判断事件语义。

---

## 1. 这次要先说清楚的问题

用户截图里的现象是：右侧工作区打开**主 Agent 会话轨迹预览**时，WebFetch 工具抓网页后，小模型从网页正文里提炼出来的内容，被展示成了这个 run 的最终回复。

这不是 WebFetch 工具卡片自己展示错了，而是：

> WebFetch 的“工具内部小模型输出”，在回放链路里被投影成了主 Agent 的助手正文 `agent_stream`，然后会话轨迹预览又把它兜底成了最终结论。

子会话预览看起来没这个问题，不代表子会话的建模更正确，而是子会话碰巧走了另一套过滤规则：带 `parentToolUseId` 的内容更容易被当成过程内容或被剥离。

所以这不是一个单点 UI bug，而是架构问题：

> 当前系统没有把“会话身份”和“事件语义”分开建模，前端和后端都在根据“主会话/子会话”“是否有 parentToolUseId”“agentName 是不是 react”“是不是 run:*:final”等线索反推事件含义。

结果就是同一个语义在主会话和子会话里表现不同，在实时链路和刷新回放里也可能不同。

---

## 2. 必须确认的设计原则

### 2.1 预览统一按 sessionId

主会话和子会话都是会话。

右侧预览应该只有一种语义：

```text
SessionTimelinePreview(sessionId)
```

`sessionKind = main / subagent` 只能用于会话树展示，不允许决定事件是不是最终回复、是不是内部内容、要不要显示。

### 2.2 事件语义必须由事实源显式声明

实时链路和回放链路都不能再靠前端猜。

每个 UI 可见事件都要带明确的语义字段：

```text
semanticRole
visibility
producerToolCallId
conclusionEligible
```

含义见第 4 节。

### 2.3 结论只能有一个入口

底部“最终回复”只能由明确允许成为结论的事件生成：

```text
conclusionEligible === true
&& visibility === "USER_VISIBLE"
&& !producerToolCallId
```

不能再出现“最后一段看起来像助手正文的 `agent_stream` 就当结论”这种兜底。

### 2.4 工具内部 LLM 调用不是助手正文

WebFetch 内部的小模型调用、数字员工生成、compact、其它工具内部抽取，都属于：

```text
semanticRole = TOOL_INTERNAL_LLM
visibility = INTERNAL
conclusionEligible = false
```

它们可以服务于工具结果，但不能进入最终回复区域。

### 2.5 实时和回放必须共享语义判定

实时 SSE 和历史 replay 必须共用同一个语义分类器或同一份契约字段。

禁止出现：

- 实时链路靠 `moreRounds` 判断；
- 回放链路靠 `agentName` 判断；
- 前端再靠 `parentToolUseId` 二次判断；
- 主会话预览和子会话预览各补一套规则。

---

## 3. 当前根因链路

### 3.1 WebFetch 内部小模型没有内部调用语义

位置：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/WebFetchTool.java:482`

当前调用：

```java
llm.ask(
    context,
    Collections.singletonList(Message.userMessage(modelPrompt, null)),
    Collections.emptyList(),
    true,
    false,
    0.0
)
```

这里虽然 `pushToClient=false`，实时不推给前端，但账本里仍然是普通 `ask`。

位置：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/ExecutionLedgerConstants.java:30`

当前只有：

```text
CALL_KIND_ASK
CALL_KIND_ASK_TOOL
CALL_KIND_INTERNAL_DIGITAL_EMPLOYEE
CALL_KIND_INTERNAL_COMPACT
```

没有 WebFetch / 工具内部抽取这种 callKind。

结果：WebFetch 内部小模型输出写进 `ai_agent_llm_invocation`，但回放时无法知道它是工具内部调用。

### 3.2 回放把普通 ask 投影成主 Agent 正文

位置：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ReplayProjector.java:254`

`shouldSkipInternalLlmReplay(...)` 只跳过：

```text
internalDigitalEmployee
internalCompact
```

WebFetch 内部抽取逃过过滤。

位置：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ReplayProjector.java:364`

`resolveLlmMessageType(...)` 对 React 主 Agent 的正文返回：

```text
agent_stream
```

位置：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ReplayProjector.java:389`

`shouldProjectResponseTextAsProcess(...)` 对 React 主 Agent 基本都返回 true。

于是 WebFetch 内部抽取结果被投影成主会话的 `agent_stream`。

### 3.3 会话轨迹预览把 agent_stream 兜底成结论

位置：

`ui/src/utils/chat/sessionTimelineChat.ts:44`

`resolveAssistantStreamConclusion(...)` 的规则是：

- 找最后一段 `agent_stream`；
- `moreRounds !== true`；
- 没有 `parentToolUseId`；
- 就把它当成可展示结论。

位置：

`ui/src/utils/chat/sessionTimelineChat.ts:173`

`applySourceFallbackConclusion(...)` 在 run 还没结束时也会用这个 `streamConclusion` 作为临时答复。

所以截图中那段：

> 当前提供的网页内容仅包含项目标题……

就被显示成了最终回复。

### 3.4 主/子会话分叉只是现象，不是根因

位置：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ReplayProjector.java:96`

回放会跳过 `subagent:*` 的 LLM 或把它挂到父卡上。

前端也有 `parentToolUseId` 相关剥离逻辑：

`ui/src/utils/chat/timelineProjection.ts`

所以同一个“内部模型输出”问题，在主会话里变成 `agent_stream`，在子会话里可能被跳过或变成过程卡。

这不是合理的差异化设计，而是缺少统一语义契约后的补丁堆叠。

---

## 4. 新事件契约

### 4.1 固定字段

所有实时帧、回放帧、canonical timeline item 的 `payload.eventData.resultMap` 都要归一化这些字段。

| 字段 | 取值 | 说明 |
|---|---|---|
| `semanticRole` | `ASSISTANT_FINAL` / `ASSISTANT_INTERMEDIATE` / `TOOL_INTERNAL_LLM` / `TOOL_RESULT` / `SUBAGENT_SUMMARY` / `SYSTEM_NOTICE` | 这个事件到底是什么 |
| `visibility` | `USER_VISIBLE` / `INTERNAL` / `MODEL_ONLY` | 是否给用户看 |
| `producerToolCallId` | string? | 如果事件来自某个工具内部模型调用，记录该工具调用 ID |
| `conclusionEligible` | boolean | 是否允许进入底部最终回复 |

### 4.2 各场景默认值

| 场景 | semanticRole | visibility | producerToolCallId | conclusionEligible |
|---|---|---|---|---|
| 主 Agent 最终 run result | `ASSISTANT_FINAL` | `USER_VISIBLE` | 无 | true |
| 主 Agent 中间轮正文 | `ASSISTANT_INTERMEDIATE` | `USER_VISIBLE` | 无 | false |
| WebFetch 内部抽取 | `TOOL_INTERNAL_LLM` | `INTERNAL` | WebFetch toolCallId | false |
| 数字员工生成 | `TOOL_INTERNAL_LLM` | `INTERNAL` | 无或生成工具 ID | false |
| compact / memory 生成 | `TOOL_INTERNAL_LLM` | `INTERNAL` | 无 | false |
| 普通工具结果 | `TOOL_RESULT` | `USER_VISIBLE` | 当前 toolCallId | false |
| 子 Agent 摘要帧 | `SUBAGENT_SUMMARY` | `USER_VISIBLE` | 父 Agent toolCallId | false |
| 系统控制帧 | `SYSTEM_NOTICE` | `INTERNAL` | 无 | false |

### 4.3 老数据兼容

历史账本可能没有这些字段。

兼容规则：

1. canonical `run:<requestId>:final` 仍可视为 `ASSISTANT_FINAL`；
2. 没有语义字段、但 `callKind` 是 `CALL_KIND_INTERNAL_*` 的 LLM，一律视为 `TOOL_INTERNAL_LLM`；
3. 没有语义字段、但带 `parentToolUseId` 的子 Agent 内容，一律 `conclusionEligible=false`；
4. 没有语义字段、又不是 run-final 的 `agent_stream`，不再允许兜底成结论；
5. 不猜测、不拿主会话身份补 semanticRole。

---

## 5. 非目标

本计划不做以下事项：

- 不改变 Agent 调度、工具执行、WebFetch 抓取逻辑；
- 不改变会话树视觉和布局；
- 不重写 Execution Ledger 表结构；
- 不迁移老数据；
- 不兼容旧工作区 tab；
- 不清理工作区已有无关脏改动；
- 不 `git commit`、不 `git push`。

---

## 6. 分阶段实施

## P0：先写回归测试，锁定截图里的 bug

目标：先把“WebFetch 内部模型输出不能成为结论”写成测试，允许短期红，但 P0 内必须修到绿。

### P0-1：前端会话轨迹测试

位置：

`ui/src/utils/chat/sessionTimelineChat.test.ts`

新增场景：

1. 主会话 run 仍 `RUNNING`；
2. source 里有一条 `agent_stream`；
3. 这条事件来自 WebFetch 内部模型：

```ts
semanticRole: "TOOL_INTERNAL_LLM"
visibility: "INTERNAL"
producerToolCallId: "fetch-call-1"
conclusionEligible: false
```

断言：

```ts
expect(chat.conclusion).toBeUndefined()
```

再补一个对照场景：

```ts
semanticRole: "ASSISTANT_INTERMEDIATE"
visibility: "USER_VISIBLE"
conclusionEligible: false
```

断言：

```ts
expect(chat.conclusion).toBeUndefined()
```

最后补 run-final 场景：

```ts
semanticRole: "ASSISTANT_FINAL"
conclusionEligible: true
```

断言：

```ts
expect(chat.conclusion?.result).toBe("正式最终答复")
```

### P0-2：子会话同样测试

同一组事件，用：

```ts
sessionId = "sub-1"
```

断言行为必须与主会话完全一致。

这一步是架构护栏：**主/子会话不能因为 sessionKind 不同产生不同结论规则。**

### P0-3：后端回放测试

位置：

`Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/ledger/replay/ReplayProjector...`

新增场景：

- LLM invocation 的 `callKind=CALL_KIND_INTERNAL_TOOL_EXTRACT`；
- `agentName` 是主 Agent（例如 `react`）；
- `responseText` 是 WebFetch 抽取结果；
- linked tool 是 WebFetch。

断言：

- 不投影成 `agent_stream`；
- 或投影成事件但必须带：

```text
semanticRole = TOOL_INTERNAL_LLM
visibility = INTERNAL
conclusionEligible = false
producerToolCallId = WebFetch 的 toolCallId
```

验收：相关测试先红，后面阶段修到绿。

---

## P1：后端给内部 LLM 打上语义身份

目标：让 WebFetch 内部小模型在账本层就不是普通 `ask`。

### P1-1：新增内部 callKind

位置：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/ExecutionLedgerConstants.java`

新增：

```java
CALL_KIND_INTERNAL_TOOL_EXTRACT = "internalToolExtract"
```

如希望更精确，也可以新增：

```java
CALL_KIND_INTERNAL_WEB_FETCH_EXTRACT = "internalWebFetchExtract"
```

推荐先用统一的 `internalToolExtract`，避免每加一个工具就加一个常量。

### P1-2：WebFetch 调用传入 internal callKind

位置：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/WebFetchTool.java:482`

把当前 6 参数 `ask(...)` 改为带 `callKind` 的重载，传入：

```java
ExecutionLedgerConstants.CALL_KIND_INTERNAL_TOOL_EXTRACT
```

保持：

```text
stream = true
pushToClient = false
```

含义：模型侧仍走流式以兼容网关，但不向用户前端推流，也不被当成用户可见正文。

### P1-3：所有内部 LLM 调用统一规则

检查其它内部 `ask(...)`：

- `ReActAgent` 数字员工生成已经是 `CALL_KIND_INTERNAL_DIGITAL_EMPLOYEE`；
- compact 已经是 `CALL_KIND_INTERNAL_COMPACT`；
- 其它工具如果调用 LLM 只为工具服务，也要改成 `CALL_KIND_INTERNAL_TOOL_EXTRACT` 或对应 internal callKind。

验收：

```text
凡是不面向用户输出的 LLM 调用，callKind 必须以 internal 开头。
```

---

## P2：回放链路按语义过滤和投影

目标：历史回放不再把内部 LLM 输出投影成助手正文。

### P2-1：统一跳过内部 callKind

位置：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ReplayProjector.java:254`

把 `shouldSkipInternalLlmReplay(...)` 改成：

```java
callKind != null && callKind.startsWith("internal")
```

或集中到 helper：

```java
AgentEventSemantics.isInternalLlm(callKind)
```

注意：这里只跳过“LLM 过程文”。工具事件仍按现有逻辑追加到工具卡，WebFetch 的结果仍可在工具卡里看到。

### P2-2：给保留事件补语义字段

对于仍需投影的事件，在 `buildLlmReplayEvent(...)` / replay event 的 `resultMap` 上补：

```text
semanticRole
visibility
conclusionEligible
producerToolCallId
```

不要在前端二次判断。

### P2-3：不要让 agentName 决定结论资格

位置：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ReplayProjector.java:389`

`shouldProjectResponseTextAsProcess(...)` 可以继续保留为历史兼容，但不得再作为结论资格判据。

结论资格只看：

```text
semanticRole === ASSISTANT_FINAL
&& conclusionEligible === true
```

### P2-4：统一契约字段写入 TimelineItemProjection

位置：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineItemProjection.java:154`

在上一轮新增的 `normalizeUiEvent(...)` 中补：

```text
semanticRole
visibility
producerToolCallId
conclusionEligible
```

要求：

- 从顶层 / resultMap / 嵌套 resultMap 中读取；
- 固定写回 `resultMap`；
- 不根据 sessionId、agentName、parentToolUseId 猜测；
- 缺失时保持缺失，由前端兼容层保守处理。

验收：

- P0-3 后端测试转绿；
- live / replay 的 `payload.eventData.resultMap` 语义字段一致。

---

## P3：前端统一事件语义消费

目标：前端只消费契约，不再靠主/子会话身份猜。

### P3-1：类型定义

位置：

`ui/src/types/timeline.ts`

给 `AgentUIEventEnvelope` 增加：

```ts
semanticRole?: "ASSISTANT_FINAL" | "ASSISTANT_INTERMEDIATE" | "TOOL_INTERNAL_LLM" | "TOOL_RESULT" | "SUBAGENT_SUMMARY" | "SYSTEM_NOTICE";
visibility?: "USER_VISIBLE" | "INTERNAL" | "MODEL_ONLY";
producerToolCallId?: string;
conclusionEligible?: boolean;
```

### P3-2：归一化函数补齐字段

位置：

`ui/src/utils/chat/agentEventContract.ts`

从：

- `eventData.resultMap`
- 嵌套 `eventData.resultMap.resultMap`
- 顶层 `eventData`

读取语义字段。

不根据 `agentName` 或 `parentToolUseId` 生成字段。

### P3-3：结论资格函数

位置建议新增：

`ui/src/utils/chat/conclusionEligibility.ts`

导出唯一函数：

```ts
canBecomeConclusion(envelope): boolean
```

规则：

```ts
return envelope.conclusionEligible === true
  && envelope.visibility !== "INTERNAL"
  && envelope.visibility !== "MODEL_ONLY"
  && !envelope.producerToolCallId;
```

历史兼容：

```ts
if (envelope.semanticRole) {
  return canBecomeConclusion(envelope);
}
return isRunFinal(item/frame);
```

也就是说：**只有新契约缺席时才允许老 run-final 兼容，不再允许 agent_stream 兜底。**

### P3-4：收紧 applyTimelineFrameToChat

位置：

`ui/src/utils/chat/timelineFrameProjection.ts:80`

当前：

```ts
const resultEligible = frame.itemId
  ? isRunFinalReplayFrame(frame)
  : options.allowLegacyResult;
```

改成：

```ts
const envelope = normalizeAgentUiEvent({ frame, eventData });
const resultEligible = envelope.semanticRole
  ? canBecomeConclusion(envelope)
  : (frame.itemId ? isRunFinalReplayFrame(frame) : options.allowLegacyResult);
```

确保：

```text
messageType === result && !resultEligible -> 不写 chat.conclusion
```

### P3-5：实时链路复用同一判据

位置：

`ui/src/components/ChatView/useConversationStream.ts`

当前多处 `isRootResult` 判断：

- `eventData.resultMap?.messageType === "result"`
- `!resolveParentToolUseId(eventData)`
- `isConclusionEligibleLiveFrame(data)`

这些判断逐步改成：

```ts
const envelope = normalizeAgentUiEvent({ frame, eventData });
const isConclusion = canBecomeConclusion(envelope);
```

`resolveParentToolUseId(...)` 可以保留为兼容字段，但不再是主判据。

---

## P4：会话轨迹预览删除 agent_stream 兜底结论

目标：截图里的错误展示路径彻底关闭。

### P4-1：改造 resolveAssistantStreamConclusion

位置：

`ui/src/utils/chat/sessionTimelineChat.ts:44`

当前函数找“最后一段像最终答复的 agent_stream”。

改成：

```ts
resolveExplicitPreviewConclusion(source)
```

只接受：

```text
semanticRole === ASSISTANT_FINAL
&& conclusionEligible === true
&& visibility === USER_VISIBLE
&& !producerToolCallId
```

不再接受普通 `agent_stream`。

### P4-2：运行中不再显示临时结论

位置：

`ui/src/utils/chat/sessionTimelineChat.ts:173`

`applySourceFallbackConclusion(...)` 改成：

- run 终态：只从 `finalSummaryText` / canonical final 事件取结论；
- run 运行中：如果没有 explicit final，就不写 `chat.conclusion`；
- `streamConclusion` 只能来自 `resolveExplicitPreviewConclusion(...)`。

这样 WebFetch 内部抽取结果即使在时间线里，也不会跑到最终回复区。

### P4-3：SessionTimelinePreview 不需要知道主/子会话

位置：

`ui/src/components/Dialogue/SessionTimelinePreview.tsx`

保持当前只接 `sessionId` 的设计。

禁止新增：

- `isRootSession`
- `sessionKind === "subagent"`
- 主会话专属 `conclusion` 分支

验收：

- 同一条 WebFetch 内部事件，用主 sessionId 和子 sessionId 打开，展示行为一致。

---

## P5：约束架构，防止再次分叉

目标：把这次的规则固化成代码边界和测试边界。

### P5-1：会话身份轴与事件语义轴分离

代码约束：

- sessionId / rootSessionId / parentSessionId 只用于会话树、订阅、权限、标题；
- agentName / subAgentType 只用于展示；
- 事件是否最终答复只看语义契约；
- parentToolUseId 只用于归属工具卡，不用于判断是不是最终答复。

### P5-2：live / replay 共用语义映射

建议新增后端 helper：

`AgentEventSemantics`

职责：

- 判断 internal callKind；
- 生成 `semanticRole`；
- 生成 `visibility`；
- 生成 `conclusionEligible`；
- 生成 `producerToolCallId`。

调用方：

- live：`StreamResponseHandler` / `BaseAgentStreamEventHandler` / `AgentTimelineFrameEnricher`
- replay：`ReplayProjector` / `TimelineItemProjection`

不允许其它地方再写一套规则。

### P5-3：前端只保留一个结论入口

结论写入必须统一到：

```text
applyTimelineFrameToChat(...)
canBecomeConclusion(...)
```

`useConversationStream` 中重复的 `buildTaskFromEventData(...) -> chat.conclusion` 要逐步收敛到同一个 helper。

### P5-4：禁止“最后一段正文兜底”

代码评审规则：

禁止再新增类似：

```ts
const lastAssistantLikeText = ...
chat.conclusion = lastAssistantLikeText
```

如果确实需要“运行中临时答复”，必须由后端显式给 `semanticRole=ASSISTANT_FINAL` 或单独的 `previewText` 字段，不允许前端猜。

---

## P6：测试与验证

### P6-1：新增 / 更新测试

后端：

- `ReplayProjectorInternalLlmSemanticsTest`
- `TimelineItemProjectionContractTest` 增加语义字段断言
- `WebFetchTool` 相关测试：断言内部抽取调用使用 internal callKind（如果当前没有测试 seam，则最小增加包级可见常量或直接通过 ReplayProjector 测试覆盖，不新增大抽象）

前端：

- `ui/src/utils/chat/sessionTimelineChat.test.ts`
- `ui/src/utils/chat/agentEventContract.test.ts`
- `ui/src/utils/chat/timelineFrameProjection.test.ts`
- `ui/src/components/Dialogue/SessionTimelinePreview.test.tsx`
- `ui/src/components/ChatView/useConversationStream.test.ts`

### P6-2：核心验收用例

必须覆盖：

1. WebFetch 内部抽取结果在主会话预览不成为 conclusion；
2. WebFetch 内部抽取结果在子会话预览不成为 conclusion；
3. WebFetch 内部抽取结果仍能在 Fetch 工具卡中查看；
4. run 运行中，没有 explicit final 时，会话轨迹预览不显示最终回复；
5. run 完成后，只有 canonical final 成为 conclusion；
6. live 与 replay 对同一事件得到相同 semanticRole / conclusionEligible；
7. 老数据缺语义字段时，run-final 仍兼容，普通 agent_stream 不再兜底。

### P6-3：验证命令

前端定向：

```powershell
cd ui
pnpm exec vitest run src/utils/chat/sessionTimelineChat.test.ts src/utils/chat/agentEventContract.test.ts src/utils/chat/timelineFrameProjection.test.ts src/components/Dialogue/SessionTimelinePreview.test.tsx src/components/ChatView/useConversationStream.test.ts
```

前端全量：

```powershell
pnpm exec tsc -b --pretty false
pnpm test
pnpm check:tokens
pnpm build
```

后端定向：

```powershell
mvn -pl Cute-agent-domain test '-Dtest=TimelineItemProjectionContractTest,ReplayProjectorInternalLlmSemanticsTest' -DskipTests=false
mvn -pl Cute-agent-app test '-Dtest=AgentTimelineFrameEnricherTest,AgentStreamProjectionTimelineEnvelopeTest' -DskipTests=false
```

差异检查：

```powershell
git diff --check
```

说明：当前 `Cute-agent-app` 测试编译可能受工作区已有无关脏改动影响。若出现与本次修改无关的编译错误，只记录并跳过，不顺手修复。

---

## 7. 风险与控制

### 7.1 老历史数据缺语义字段

风险：老 run 没有 `semanticRole`，如果直接禁用所有兜底，可能丢失一些旧会话的最终答复。  
控制：只对 canonical `run:*:final` 做兼容；普通 `agent_stream` 不再兜底。

### 7.2 WebFetch 抽取结果完全消失

风险：把 WebFetch 内部 LLM 标成内部后，用户可能看不到抽取结果。  
控制：只禁止它进入最终回复区；它仍应作为 WebFetch 工具结果内容保留在工具卡里。

### 7.3 实时链路行为变化

风险：收紧 conclusion 判据后，运行中临时答复消失。  
控制：这是期望行为。运行中显示“正在执行/工具过程”，正式答复等 explicit final 或 run 完成摘要。

### 7.4 主/子会话行为不一致继续存在

风险：其它地方仍按 sessionKind 分叉。  
控制：P5 增加评审约束和同事件双 sessionId 测试。

### 7.5 工作区已有大量脏改动

风险：误 revert 用户改动。  
控制：只改本计划列出的文件；不 stash、不 commit、不 push。

---

## 8. 最终验收标准

完成后必须满足：

1. 打开主 Agent 会话轨迹预览，不再把 WebFetch 内部抽取结果显示成最终回复；
2. 打开子 Agent 会话轨迹预览，同样不把工具内部模型输出显示成最终回复；
3. WebFetch 工具结果仍可在工具卡内查看；
4. 主会话和子会话使用同一套 `SessionTimelinePreview(sessionId)`；
5. 主会话和子会话对同一语义事件行为一致；
6. 实时 SSE 与刷新回放对同一事件拥有一致语义字段；
7. 结论只能由 `conclusionEligible=true` 的 USER_VISIBLE 事件产生；
8. 所有内部 LLM 调用的 callKind 都以 `internal` 开头；
9. 前端不再靠“最后一段像助手正文”猜结论；
10. 相关测试、构建、token 检查通过；
11. 不提交、不推送，不清理无关脏改动。

---

## 9. 与上一轮计划的关系

上一轮计划：

`docs/plans/archive/2026-11/2026-11-27-live-replay-event-contract-and-preview-consistency-plan.md`

解决了身份字段丢失和预览 tab 语义拆分问题：

- sessionId / childSessionId / childRequestId 要齐全；
- 会话树按 sessionId 打开会话轨迹；
- Agent 派发卡按 childSessionId 打开子 Agent；
- 统一 `AgentUIEventEnvelope`。

本计划解决下一层问题：

- 事件“是什么”必须显式声明；
- 哪些事件能成为最终答复必须显式声明；
- 工具内部 LLM 输出不能再被当成助手正文；
- 主/子会话预览必须完全同构。

两轮计划合起来，目标是一致的：

> 所有会话按 sessionId 统一订阅和预览；所有事件按统一契约消费；实时链路和回放链路行为一致。
