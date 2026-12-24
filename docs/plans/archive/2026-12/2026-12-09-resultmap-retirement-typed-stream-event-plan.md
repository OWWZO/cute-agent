---
title: ResultMap 退役与 ZCode 式类型化流事件重构计划
type: plan
status: completed
owner: wwz
created: 2026-12-09
last_reviewed: 2026-12-10
scope: domain + case + ui + docs
---

# ResultMap 退役与 ZCode 式类型化流事件重构

> 2026-12-22 计划审计确认已完成，归档。

> 状态（2026-12-10）：已完成。生产端 0 写入，读取端也不再遍历 `resultMap` 链；
> 旧账本兼容已按用户要求彻底删除。本文中早期阶段出现的“保留兼容信封 /
> LegacyResultMapAdapter”均为已废弃设计，以“2026-12-10 读取端收口”一节为准。

## 1. 一句话

把 `resultMap` 从“业务事实协议”彻底移除：所有实时事件在进入领域层
之前归一化成类型化、字段扁平的 canonical event；工具、思考、正文都走显式生命周期；
前端只按稳定 `toolCallId/rowId` 消费扁平字段，不再猜 `resultMap` 的嵌套深度。

## 2. 背景

### 2.1 用户可见现象

- 工具调用开始执行时没有卡片，必须等 `tool_result` 才出现。
- `tool_call_delta` 已经在后端发送，但前端完全没有流式参数展示。
- 深度思考结束后内容不自动折叠，要等整轮 run 结束，甚至一直不折叠。
- 同类问题反复出现：工具卡空壳、完成态又扫光、思考不结束、重复卡片。

### 2.2 当前真实信封

实时工具事件目前是三层 `resultMap`：

```text
eventData
  └─ resultMap              ← handler 层
       └─ resultMap         ← AgentSessionPrinter 包装层
            └─ resultMap    ← 真正的 toolName/toolCallId/argumentsText
```

关键代码：

- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionPrinter.java:226`
  把工具 payload 放进 `wrapper.resultMap`。
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/handler/BaseAgentStreamEventHandler.java:353`
  又把 wrapper 放进 `payload.resultMap`。
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationRowMapper.java:436`
  的 `toolViews` 只读到第二层，真正的工具身份在第三层，读不到。

### 2.3 为什么这会导致“完成才出现”

- `tool_call(running)` 帧的 `toolName/toolCallId` 在第三层，`payloadOf` 读不到，
  `hasToolIdentity` 判定为空，整行被丢弃。
- `tool_call_delta` 被 `ConversationRowMapper.NON_RENDERABLE_LOGICAL_TYPES`
  直接过滤，流式参数永远进不了行。
- 只有 `tool_result` 的 `toolResult` 在第一层，所以第一张卡只能等工具执行完。

### 2.4 为什么思考不折叠

- `llm_reasoning` 的最后一帧带 `isFinal=true`，这个标记已经进入
  `BaseAgentStreamEventHandler.java:323` 的 `payload.isFinal`。
- `TimelineItemProjection.resolveStatus`（`TimelineItemProjection.java:691`）
  只认 `status` 字段和整帧 `frameStatus`，不把 `isFinal` 当成“这一段结束”。
- 思考行在整个 run 结束前一直是 `RUNNING`。
- `ConversationRowView.tsx:196` 用 `row.status` 决定
  `ThinkingBlock` 的 `streaming/autoCollapseOnStreamEnd`，所以不会自动收起。

这不是 `ThinkingBlock` 的 bug，是上游把“思考段结束”误判成了“整轮还在运行”。

## 3. ZCode 参考基线

### 3.1 ZCode 没有 `resultMap`

在 `D:\zcode\zcode\ZCode-main` 全仓搜索 `resultMap`，0 命中。它不是把
`resultMap` 设计得更好，而是没有用通用展示信封承载业务身份。

### 3.2 类型化 discriminated union

ZCode 的实时事件是显式类型：

- `ZCodeStreamEvent` 包含 `tool_call`、`tool_call_update`、
  `agent_message_chunk`、`agent_thought_chunk` 等。
- `ZCodeToolCall` 字段全部在事件顶层：`toolId`、`parentToolUseId`、`input`、
  `toolName`、`kind`、`title`、`raw`（`zcode-task-types-core.ts:548`）。
- `ZCodeToolCallUpdate` 字段也在顶层：`toolId`、`status`、`input`、`content`、
  `error`（`zcode-task-types-core.ts:572`）。
- 工具状态是状态机：`pending | in_progress | completed | failed | denied | stopped`。

### 3.3 单一适配边界

`zcodeTaskServiceAdapter.ts` 的 `mapModelStreaming` 负责把 provider 的
`text_delta`、`reasoning_delta`、`tool_input_start/delta/end`、最终
`tool_call` 一次性映射成 typed event。下游只消费 typed event，不再读 provider 原始
`kind`，也不再从多层 Map 里猜字段。

### 3.4 增量投影内存

`ZCodeToolProjectionMemory` 按 `toolId` 保存：

- `streamingToolInputById`：累计 raw input；
- `toolNameById`：后续帧缺工具名时补齐；
- `completeToolInputById`：最终完整 input。

增量状态放在投影器内存里，不塞进每一帧 payload。这样 delta 先到、id/name 还没到
也能收敛到同一个工具实体。

### 3.5 类型化持久化

ZCode 的 message part 是 strict union：

- `ZCodeMessagePart`：`text`、`reasoning`、`tool`、`file`、`compaction` 等。
- tool part 字段是 `callId`、`tool`、`state`。
- `zcodeToolStateSchema` 按 `status` 分成 `pending/running/completed/error`
  四个严格 schema（`zcode-protocol-legacy-types.ts:263`）。

## 4. 目标与非目标

### 4.1 目标

- 工具事件从“完成才有一张卡”变成“第一帧 delta 就有一张卡”。
- 流式参数走同一张卡，参数增长、running、completed 不产生第二张卡。
- 思考段在 `isFinal=true` 时结束，不等整轮 run。
- 实时与冷回放使用同一套 typed 事件和同一套行状态。
- `resultMap` 只允许存在于边缘兼容适配器，不再进入领域层、行投影和前端渲染。

### 4.2 非目标

- 本计划不新建 `ai_agent_conversation_row` 表。
- 本计划不修改视觉语言、Tailwind token、工具卡特有组件。
- 本计划不删除 provider 调试用的 `raw` 字段。
- 本计划不一次性迁移 `deep_search/browser` 的全部专用阶段卡；它们先在边缘
  legacy adapter 中保持兼容，再按同一原则迁移。
- 本计划不把前端变成第二套业务事实源；事实仍由服务端归一化。

## 5. 目标架构

### 5.1 分层

```text
Provider / LLM SDK
  └─ raw event（可以有 provider 自定义 kind/字段）
       └─ CanonicalStreamEvent（唯一归一化边界，字段扁平、强类型）
            └─ TimelineItem / ConversationRow（展示事实）
                 └─ UI（只读 typed row payload，不再猜 resultMap 深度）
```

### 5.2 CanonicalStreamEvent

建议用 Java 21 sealed interface + record 表达：

```java
sealed interface CanonicalStreamEvent
    permits TextStreamEvent, ReasoningStreamEvent, ToolStreamEvent,
            SubAgentStreamEvent, HitlStreamEvent, ArtifactStreamEvent,
            NoticeStreamEvent {

    String protocolVersion();
    String eventId();
    String sessionId();
    String runId();
    String turnId();
    long seq();
    String agentId();
    String parentToolCallId();
    Instant createdAt();
}
```

共同身份字段必须扁平、固定层级，不允许再出现“有时在第一层、有时在第三层”。

### 5.3 ToolStreamEvent

工具生命周期拆成显式事件，而不是一个任意 Map：

```java
sealed interface ToolStreamEvent extends CanonicalStreamEvent {

    String toolCallId();
    String streamToolKey();
    String toolName();
    ToolStreamPhase phase();
    Map<String, Object> input();
    String rawInput();
    String output();
    String error();
    boolean argsStreaming();
    boolean truncated();
    String childSessionId();
    String childRequestId();
}
```

`ToolStreamPhase`：

```text
INPUT_START
INPUT_DELTA
INPUT_END
RUNNING
COMPLETED
FAILED
CANCELLED
```

没有 `INPUT_START` 的 provider，首个 `INPUT_DELTA` 隐式建立 start。

### 5.4 ReasoningStreamEvent / TextStreamEvent

```java
record ReasoningStreamEvent(
    ...,
    String text,
    ContentMode contentMode,
    boolean isFinal
) implements CanonicalStreamEvent {}

record TextStreamEvent(
    ...,
    String text,
    ContentMode contentMode,
    boolean isFinal,
    boolean moreRounds
) implements CanonicalStreamEvent {}
```

`ContentMode`：`APPEND | SNAPSHOT`。实时增量是 `APPEND`，账本回放和终帧是
`SNAPSHOT`。

### 5.5 展示行 payload

`ConversationRow` 的 wire 仍可以是 JSON Map，但 Map 只能由 typed payload 编码产生，
键名固定、无嵌套 `resultMap`。例如工具行：

```json
{
  "toolCallId": "call_1",
  "streamToolKey": "stream_1",
  "toolName": "Bash",
  "input": { "command": "ls" },
  "argumentsText": "{\"command\":\"ls\"}",
  "argsStreaming": false,
  "output": "...",
  "status": "COMPLETED"
}
```

不再出现：

```json
{
  "resultMap": {
    "resultMap": {
      "toolCallId": "call_1"
    }
  }
}
```

## 6. Phase 0：真实信封基线与契约测试

### 6.1 目的

先用真实三段式信封锁住问题，避免继续用简化 Map 写测试，导致测试全绿但线上仍坏。

### 6.2 改动

- 新增测试夹具 `RawStreamFixtureFactory`，直接构造
  `AgentSessionPrinter → BaseAgentStreamEventHandler → ReplayProjector` 的真实
  `eventData` 形状。
- 至少覆盖：
  - `tool_call(running)` 三层信封；
  - `tool_call_delta` 三层信封，含/不含 `toolCallId`；
  - `tool_result` 完成帧；
  - `llm_reasoning` 非终帧与 `isFinal=true` 终帧；
  - `agent_stream` `moreRounds=true/false`；
  - `subagent_start` 和派发工具行。
- 为 `ConversationRowMapperTest`、`ConversationLiveProjectorTest`、
  `TimelineItemProjectionTest` 增加真实信封用例。

### 6.3 验收

- 复现“running 工具行被丢弃”和“delta 不生成行”两个失败用例。
- 后续每个 Phase 都至少有一个真实信封测试从红变绿。

## 7. 止血批次：P0 - P3

### P0：统一 payload 提取

#### 改动

- 新增唯一入口 `StreamPayloadResolver.resolve(eventData)`，沿 `resultMap` 链
  找到带 `toolCallId/toolName/argumentsText` 的最深一层。
- 返回稳定的 `ResolvedStreamPayload`：
  - `logicalType`
  - `messageId`
  - `toolCallId`
  - `streamToolKey`
  - `toolName`
  - `input`
  - `output`
  - `argumentsText/argumentsRaw`
  - `isFinal`
  - `parentToolUseId`
  - `childSessionId/childRequestId`
- `TimelineItemProjection.normalizeUiEvent`、`resolveItemId`、
  `ConversationRowMapper.toolViews/payloadOf` 全部改用它。

#### 验收

- `tool_call(running)` 一到达就生成 `tool:<toolCallId>` 的 RUNNING 行。
- `itemId` 不再退化成 `item:<messageId>`。
- 工具行有 `toolName/toolCallId/input`，不是空壳。

#### 回滚

- 用单一常量 `STREAM_PAYLOAD_NORMALIZER_ENABLED` 控制；异常时回退旧读取逻辑。
  该开关在 Phase 6 删除。

### P1：tool_call_delta 进入同一张卡

#### 改动

- `ConversationRowMapper` 不再把 `tool_call_delta` 放进
  `NON_RENDERABLE_LOGICAL_TYPES`。
- `tool_call_delta` 映射为 `TOOL_CALL` 行：
  - `status=RUNNING`
  - `payload.toolName`
  - `payload.toolCallId`
  - `payload.streamToolKey`
  - `payload.argumentsText/argumentsRaw`
  - `payload.argsStreaming=true`
  - `payload.truncated`
- `ConversationLiveProjector` 维护 `ToolStreamDraft`：
  - 有 `toolCallId` 时行身份固定为 `tool:<toolCallId>`；
  - 首帧还没有 `toolCallId` 时，用 `tool:stream:<streamToolKey>` 临时行；
  - 后续 `tool_call`/`tool_result` 带 id 时，把临时行合并进
    `tool:<toolCallId>` 并移除临时行。
- `resolveItemId` 必须优先使用 `toolCallId`，不再用 `item:<messageId>`
  充当工具身份。

#### 验收

- 第一个 delta 到达就出现一张工具卡。
- 连续 20 个 delta 仍然只有一张卡，`argumentsText` 递增。
- 最终 `tool_result` 更新同一张卡，不产生第二张。
- 刷新后历史回放与实时行身份一致。

#### 回滚

- 只回滚 `tool_call_delta` 映射和 `ToolStreamDraft`，保留 P0 的提取器。

### P2：SessionProjection 字段级合并

#### 改动

- `SessionProjection.upsert` 对 `TOOL_CALL`/`SUBAGENT` 行做字段级 payload 合并：
  - incoming 非空字段覆盖 existing；
  - incoming 缺失字段保留 existing；
  - `toolName/toolCallId/streamToolKey/childSessionId/childRequestId`
    永不被空值覆盖。
- `mergeStatus` 继续保证终态不可回退到 RUNNING。
- 支持按 `streamToolKey` 查找/吸收临时行，避免 draft 和 canonical 两张卡。

#### 验收

- `tool_result` 只带 output、不带 toolName 时，工具身份不丢。
- delta 只带 args、不带 toolName 时，已有 toolName 不丢。
- 已完成工具不会因为迟到 delta 重新变成 RUNNING。

### P3：前端 adapter 参数透传

#### 改动

- `ui/src/conversation/render/conversationToolTask.ts` 的 `toConversationToolTask`
  补齐：
  - `argumentsText`
  - `argumentsRaw`
  - `argsStreaming`
  - `truncated`
- 同时放进 `task.resultMap` 和 task 顶层，兼容现有
  `resolveTaskToolArg/toolStreamPreview` 的读取路径。
- 不改 `ToolArgStreamPreview`、`ToolParametersBlock` 的视觉实现。

#### 验收

- 流式参数出现时，工具卡显示原始参数预览。
- `argsStreaming=true` 时有流式态；`COMPLETED` 后停止闪烁。
- 终态完整 input 优先于旧的 argumentsText，不退化成旧参数。

## 8. 深度思考与正文段终态

### 8.1 改动

在 `TimelineItemProjection.resolveStatus` 增加“段终态”规则：

- 当前帧 `isFinal=true` 且逻辑类型属于流式段：
  - `llm_reasoning`
  - `agent_stream`
  - `tool_thought`
  - `plan_thought`
- 该行直接返回 `COMPLETED`。
- 整轮 run 仍是 `RUNNING`；只结束这一条行。
- `tool_result/file` 继续走现有完成规则。
- HITL 继续返回 `WAITING_INPUT`。
- `result` 继续按 run 终态/完成语义处理。

### 8.2 验收

- `llm_reasoning` 终帧到达后，思考行立即变 `COMPLETED`。
- `ThinkingBlock` 在 220ms settle 后自动收起。
- 整轮 run 仍在 RUNNING 时，后续工具卡继续实时出现。
- 中间 `agent_stream` 终帧后不再一直显示流式光标。
- 历史回放和实时流对同一段正文给出相同 status。

### 8.3 测试

- `TimelineItemProjectionTest`：
  - 非终帧 reasoning → RUNNING；
  - 终帧 reasoning → COMPLETED；
  - `agent_stream` `moreRounds=true` 终帧 → COMPLETED，但 run 仍 RUNNING。
- `ConversationTurnView.test.tsx`：
  - reasoning 行 COMPLETED 后 `ThinkingBlock` 收起；
  - 中间 assistantText 行 COMPLETED 后不再 streaming。

## 9. Phase 6：全面退役 resultMap

### 9.1 最终形态

- `resultMap` 只存在于 `LegacyResultMapAdapter`，负责读取旧持久化帧和旧客户端兼容。
- 领域层、行投影、前端渲染不再出现 `resultMap`。
- 新实时链路的业务字段全部来自 `CanonicalStreamEvent`。

### 9.2 迁移顺序

1. 工具事件先迁：`tool_call/tool_call_delta/tool_result` → `ToolStreamEvent`。
2. 思考/正文迁：`llm_reasoning/agent_stream/tool_thought` →
   `ReasoningStreamEvent/TextStreamEvent`。
3. 子 Agent 与 HITL 迁：扁平 `childSessionId/childRequestId/parentToolCallId`。
4. `deep_search/browser/session_tasks` 等专用卡迁：保留 typed stage payload，
   不再保留通用 `resultMap` 包装。
5. 删除 `ConversationRowMapper.toolViews`、`deepValue`、`firstValueFrom`
   的多层 fallback，只保留 legacy adapter 内的读取。
6. 删除 `TimelineItemProjection.normalizeUiEvent` 的深度猜测；
   改为接收已归一化的 canonical event。

### 9.3 持久化

- 不新建投影表；沿用 `ai_agent_timeline_item` 的 payload。
- 新写入的 payload 使用 typed canonical event 结构：
  - `kind`
  - 扁平身份字段
  - 扁平工具字段
  - 可选 `raw`（只做调试）
- 旧数据由 `LegacyResultMapAdapter` 读取；不做一次性数据库回填。

### 9.4 删除清单

- `ConversationRowMapper` 里的 `resultMap` 深度候选读取。
- `TimelineItemProjection` 里的 `resultMap` 深度身份猜测。
- `ConversationRowView/toConversationToolTask` 里的 `resultMap` 兼容分支
  （保留一个旧数据 adapter，不进入主渲染路径）。
- `docs/reference/event-catalog.md` 里“业务消息进入 resultMap.eventData”的旧描述。

## 10. 文件级改动清单

| 文件 | 改动 | Phase |
|---|---|---|
| `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionPrinter.java` | 工具事件改为 typed payload；逐步停止产生双层 wrapper | 6 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/handler/BaseAgentStreamEventHandler.java` | 输出 canonical event；保留 legacy `eventData` 适配 | 0/6 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineItemProjection.java` | 使用统一 resolver；段终态；删除深度猜测 | 0/8/6 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ConversationHistoryReplayService.java` | 冷回放消费 typed envelope；旧帧走 legacy adapter | 6 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/TimelineFactAssembler.java` | 工具身份只补 typed 字段，不补嵌套 map | 6 |
| `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationRowMapper.java` | P0 提取器；delta 映射；删除 resultMap fallback | 0/1/6 |
| `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationLiveProjector.java` | ToolStreamDraft；临时行合并 | 1 |
| `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjection.java` | 工具行字段级合并；streamToolKey 索引 | 2 |
| `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java` | 冷回放走同一 typed 行；不产生第二套工具行 | 6 |
| `ui/src/conversation/render/conversationToolTask.ts` | 透传 argumentsText/argsStreaming | 3 |
| `ui/src/conversation/render/ConversationRowView.tsx` | 只读 row.status/typed payload，不做深度猜测 | 3/6 |
| `ui/src/components/Dialogue/ThinkingBlock.tsx` | 不改折叠逻辑；验证上游 status | 8 |
| `Cute-agent-domain/src/test/java/.../TimelineItemProjectionTest.java` | 真实信封 + 段终态测试 | 0/8 |
| `Cute-agent-case/src/test/java/.../ConversationRowMapperTest.java` | running/delta/result 单卡测试 | 0/1/2 |
| `Cute-agent-case/src/test/java/.../ConversationLiveProjectorTest.java` | 实时 delta 到单卡测试 | 1/2 |
| `ui/src/conversation/render/conversationToolTask.test.ts` | 参数透传测试 | 3 |
| `ui/src/conversation/render/ConversationTurnView.test.tsx` | 思考折叠/中间正文终态测试 | 8 |

## 11. 测试矩阵

### 11.1 后端

- `tool_call(running)` 真实三层信封 → 立即一行 RUNNING。
- `tool_call_delta` 无 id → 临时行；后续 `tool_call` 带 id → 合并为
  `tool:<id>`，临时行删除。
- 连续 delta → 同一 rowId，`argumentsText` 递增。
- `tool_result` → 同一 rowId，状态 COMPLETED，output 写入。
- delta 只带 args → 不覆盖已有 `toolName/toolCallId`。
- `tool_result` 只带 output → 不覆盖已有身份。
- `llm_reasoning` 终帧 → 行 COMPLETED，run 仍 RUNNING。
- `agent_stream` `moreRounds=true` 终帧 → 行 COMPLETED，后续新行独立。
- 实时行与冷回放行在相同 requestId 下 deep-equal（时间字段除外）。

### 11.2 前端

- `toConversationToolTask` 输出 `argumentsText/argsStreaming/truncated`。
- `ToolArgStreamPreview` 在 delta 阶段显示参数。
- 工具 COMPLETED 后停止 streaming 态。
- 思考行 COMPLETED 后自动折叠。
- 中间 assistantText COMPLETED 后不再流式。

### 11.3 回归命令

```powershell
mvn -pl Cute-agent-domain -am test "-Dtest=TimelineItemProjectionTest,BaseAgentStreamEventHandlerFinishTest" "-Dsurefire.failIfNoSpecifiedTests=false"
mvn -pl Cute-agent-case -am test "-Dskip.tests=false" "-Dtest=ConversationRowMapperTest,ConversationLiveProjectorTest,SessionProjectionTest,SessionProjectionServiceTest" "-Dsurefire.failIfNoSpecifiedTests=false"
pnpm exec vitest run src/conversation/render/conversationToolTask.test.ts src/conversation/render/ConversationTurnView.test.tsx src/components/Dialogue/ThinkingBlock.test.tsx
pnpm exec tsc --noEmit -p tsconfig.json
pnpm exec eslint src/conversation/render/conversationToolTask.ts src/conversation/render/ConversationRowView.tsx
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

## 12. 验收指标

- 首张工具卡出现时间：首个 `tool_call_delta` 到达后 ≤ 200ms（本地）。
- 每个 `toolCallId` 在整轮中只产生 1 行。
- delta 阶段 `argumentsText` 单调增长，完成后仍保留最后一次参数。
- 思考行在终帧后 ≤ 500ms 自动折叠，且 run 仍可继续执行。
- 刷新/冷回放与实时行的 rowId、status、toolName、argumentsText 一致。
- 不再出现 `tool` 字面量空壳卡。

## 13. 风险、灰度与回滚

- Phase 1-6 使用 `STREAM_CANONICAL_EVENT_ENABLED` 开关；默认关闭，灰度打开。
- 旧持久化帧始终走 `LegacyResultMapAdapter`，不要求数据库回填。
- 每个 Phase 独立提交；P0-P3 可以单独回滚，不影响 typed refactor。
- `deep_search/browser` 专用卡不在 P0-P3 改动范围内，避免破坏现有阶段 UI。
- 删除 `resultMap` 读取前，先保留一个只读 legacy adapter 并跑满真实会话回归。

## 14. 文档影响面

代码落地后必须同步：

- `docs/reference/event-catalog.md`：把“业务消息进入 resultMap.eventData”改为
  typed canonical event 描述。
- `docs/architecture/timeline-render-contract.md`：更新工具行身份、delta 合并、
  段终态和 resultMap 退役规则。
- `docs/reference/test-suite-map.md`：登记真实信封、delta 单卡、思考折叠测试。
- `docs/architecture/known-drift.md`：登记旧 resultMap 兼容层已移除（2026-12-10）。
- `docs/reference/database-schema.md`：如果 timeline payload 结构变化，补充新
  typed payload 说明；不新增表。

## 15. 实施顺序与提交拆分

1. `test: add real stream envelope fixtures`（Phase 0，只加测试，先红）。
2. `fix: resolve tool payload at any depth`（P0）。
3. `feat: stream tool_call_delta into one tool row`（P1）。
4. `fix: merge tool row payload fields`（P2）。
5. `fix: pass tool streaming args to row adapter`（P3）。
6. `fix: complete reasoning/text segment on isFinal`（思考/正文段终态）。
7. `refactor: introduce canonical stream event`（Phase 6）。
8. `refactor: retire resultMap from domain/ui`（Phase 6 收尾）。
9. `docs: sync event and timeline contracts`。

## 16. 完成定义

- 真实会话中，工具卡从第一个 delta 开始出现，参数流式增长，完成后不换卡。
- 深度思考结束后自动折叠，不再等整轮 run。
- 实时和刷新后的行身份、状态、参数一致。
- 领域层与前端主渲染路径不再出现 `resultMap` 深度读取。
- 所有新增测试、`tsc`、eslint、`check-docs.ps1` 通过。

## 17. 实施进度（2026-12-09）

已落地：

- Phase 0：`TimelineItemProjectionTest`、`ConversationRowMapperTest`、
  `ConversationLiveProjectorTest`、`BaseAgentStreamEventHandlerFinishTest`
  增加真实三层信封用例。
- P0：新增 `StreamPayloadResolver`，作为 `TimelineItemProjection` 与
  `ConversationRowMapper` 的唯一 payload 读取入口。
- P1：`tool_call_delta` 映射为 `TOOL_CALL` 行；无 id 时用
  `tool:<streamToolKey>` 临时行，有 id 时由 `SessionProjection` 吸收合并。
- P2：`SessionProjection#mergePayload` 做字段级合并，空值不覆盖已有身份；
  `mergeStatus` 继续保证终态不回退。
- P3：`conversationToolTask.ts` 透传 `argumentsText / argumentsRaw /
  argsStreaming / truncated`，复用现有流式参数组件，不改视觉。
- 段终态：`resolveStatus` 对 `llm_reasoning / agent_stream / tool_thought /
  plan_thought` 的 `isFinal=true` 行直接返回 `COMPLETED`。
- Phase 6 第一步：`BaseAgentStreamEventHandler` 对 `tool_call /
  tool_call_delta` 输出扁平业务字段；旧 `resultMap` 兼容信封已在 2026-12-10 删除。
- Phase 6 第二步（读取收口）：`ConversationRowMapper`、`ConversationLiveProjector`、
  `TimelineItemProjection` 的业务字段读取全部改为 `StreamPayloadResolver`；
  `resolveStatus / resolvePhase / isFinalSegment / isFinalAgentStream` 不再分别
  读外层 `task` 与内层 `nested`，同一份快照只按一条解析规则判定。
  `ConversationRowMapper` 不再输出 `payload.resultMap`；普通工具、思考、正文、
  HITL、子 Agent 身份都已走扁平字段。
- Phase 6 第三步（专用卡去信封）：新增 `StreamPayloadResolver#stage`，把
  `resultMap` 信封链摊平成自包含的阶段载荷。`deep_search / browser /
  session_tasks` 行改为 `payload.stage`，前端适配层直接用它构建旧组件需要的
  视图，不再下钻 `payload.resultMap.resultMap`。真实接口已确认同一
  `deep_search` 行从 `resultMap=true/stage=false` 变为 `resultMap=false/
  stage=true`，阶段类型仍为 `report`。
- 没有引入 `STREAM_PAYLOAD_NORMALIZER_ENABLED` 双路径开关：解析器是纯读路径，
  回滚按代码回退处理，避免长期保留“开关关了 bug 就回来”的第二套逻辑。
- 冷回放的工具参数以 `input` 结构化参数为准，不复制流式 `argumentsText` 原文：
  两者在完成态视觉一致，避免大工具入参在 wire 上重复传输。
- 真实浏览器验收（ego-browser，2026-12-09，迁移后重启后端复验）：20 秒工具任务
  在 3.4 秒出现工具卡、4.0 秒思考段自动折叠，此时 run 仍在执行；完成后展开工作组
  只有 1 张 Bash 卡、2 条思考行、1 条终答。整页刷新并重新打开同一会话后，
  卡片数与终答数完全一致，没有重复、丢失或状态回退。

## 2026-12-09 展示链收口

- 主会话、集群模式、历史 `dataAgent` 会话、左侧会话树、右侧 Agent 面板全部只消费
  canonical 行；前端不再有第二套事件派生层。
- 已删除 `combineData / handleTaskData / buildConversationTaskData /
  projectChatWithTimelineSource / useSessionTimeline* / sessionTimelineChat /
  agentEventProjection / agentEventContract / timelineFrameProjection /
  conclusionEligibility / DataDialogue / dataChatList`。
- `chat.tasks` 只作为行投影给现有视觉组件的只读适配结果存在，不再由事件流生成。
- `TimelineItemProjection.normalizeUiEvent` 不再创建或写回 `resultMap`：身份、
  状态、delta 等规范化字段只写事件顶层。
- `TimelineFactAssembler` 的工具/产物补全与 `RunFinalEventAssembler.eventData`
  终答事件也改为扁平字段，不再新造 `resultMap` 信封。
- 本计划不新建 `ai_agent_conversation_row` 表；当前投影仍在内存组装。

## 2026-12-10 生产端收口

以下生产者已停止写 `resultMap`，新实时帧与冷回放帧都不再带内层信封：

- `AgentSessionPrinter`：工具/阶段载荷直接扁平；`deep_search` / `browser`
  改为显式 `stage` 子对象。
- `BaseAgentStreamEventHandler`：`toPayload` 的 default 与 `task_summary`
  分支不再写 `resultMap`；子 Agent 嵌套标签只写外层。
- `ReplayProjector`：`toFrame` 把 payload 摊进 `eventData`，并用内层
  `messageType` 覆盖外层 `task` 包装。
- `AbstractToolInvocationProjector`：工具与专用卡回放都不再写 `resultMap`。
- `WorkspaceFileUiEventAdapter`：文件事件直接放帧载荷顶层。
- `StreamPayloadResolver.stage()` 只识别显式 `stage`，不再遍历旧信封链。

验证：生产代码 `put("resultMap")` 为 0 命中；`ConversationRowMapperTest`、
`ConversationLiveProjectorTest`、`SessionProjectionServiceTest`、
`BaseAgentStreamEventHandlerFinishTest`、`ReplayAgentStreamRowModelTest`、
投影器测试与前端 2080 项测试全部通过。

## 2026-12-10 读取端收口（旧账本兼容彻底移除）

用户明确旧对话不需要兼容后，读取侧的旧信封分支也已全部删除：

- 后端：`StreamPayloadResolver.layers()` 只返回 `eventData` 与 `toolResult`；
  `TimelineItemProjection.normalizeUiEvent` 移除 `resultMap`；`TimelineFactAssembler`、
  `HistoryReplayPrinter`、`ConversationHistoryReplayService`、`RunFinalEventAssembler`、
  `BaseAgentStreamEventHandler`、`AgentTimelineFrameEnricher`、`AgentStreamProjection`
  不再读取或回写旧信封。
- 前端：`EventData` 删除 `resultMap` 字段；`utils/chat.ts`、`timelineItems.ts`、
  `toolCalls.ts`、`subagent.ts`、`taskIdentity.ts`、`deepSearchCanonicalizer.ts`
  以及 HITL / 桌面控制 / 计划审批 / 专用工具卡全部删除 `resultMap.resultMap`
  下钻，只读扁平 `eventData`、`toolResult` 与显式 `stage`。
- `task.resultMap` 仅作为 canonical 行适配给现有视觉组件的视图字段保留，
  不再是 wire 协议，也不再有嵌套层。
- 验证：`StreamPayloadResolverTest`、`TimelineItemProjectionTest`、
  `ConversationRowMapperTest`、`ConversationLiveProjectorTest`、
  `SessionProjectionServiceTest`、`BaseAgentStreamEventHandlerFinishTest`、
  `ReplayAgentStreamRowModelTest`、`DeepSearchToolInvocationProjectorTest`
  通过；前端 `247` 个测试文件、`2079` 项测试全部通过，`tsc -b` 通过。
