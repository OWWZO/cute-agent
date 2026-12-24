# Agent Timeline Consolidation Implementation Plan

## Status

- Status: Accepted / ready for implementation
- Date: 2026-11-17
- Scope: backend + frontend
- Affected systems: Agent runtime, Execution Ledger, timeline replay, subagent preview
- Deployment mode: backend + frontend lockstep

## 1. Objective

把 Agent 时间线收敛成一个不可违反的模型：

```text
Live SSE event   !=  Execution Ledger fact  !=  Timeline projection
```

最终必须满足：

1. `Execution Ledger` 是唯一事实源。
2. `ai_agent_timeline_item` 是可重建的窄目录，不是第二套事件日志。
3. 任何持久化 Timeline Item 都必须能解析到一个 Ledger 身份。
4. 实时 SSE 可以包含临时展示事件，但临时事件不能写持久化时间线。
5. 主 Agent 与子 Agent 使用同一套时间线协议、同一套前端合并与渲染逻辑。
6. 只有 run 终态后生成的 run-final 事实拥有最终答复身份。

## 2. Confirmed Decisions

以下决策已经锁定，实施过程中不得重新引入第二条路径。

### D1. Live event is ephemeral

未结算的 `file`、tool delta、流式正文等事件只存在于 SSE/内存缓冲中，不要求跨进程崩溃恢复。

崩溃或重启后恢复的是：

- Ledger 已提交的 LLM invocation。
- Ledger 已注册/结算的 tool invocation。
- Ledger 已提交的 artifact。
- Ledger 已结束的 run-final。

不恢复尚未提交的过程猜测。

### D2. Ledger is the only durable writer

`ai_agent_timeline_item` 只允许由 Ledger 写入边界创建或更新：

- create LLM invocation；
- finish LLM invocation；
- register tool invocation；
- finish tool invocation；
- record artifacts；
- finish run。

`AgentTimelineEventProjector` 不得再从 live SSE 帧写入时间线目录。

### D3. Timeline table remains a narrow materialized directory

保留 `ai_agent_timeline_item`，用于稳定身份、父子关系、状态、顺序和高效查询。

不得把以下内容复制进时间线表：

- 正文；
- reasoning；
- tool result；
- artifact 文件内容；
- tool output 业务载荷。

回放时按身份关联 Ledger 表组装 payload。

### D4. Artifact belongs to Tool

领域关系固定为：

```text
TOOL_CALL item
  └─ ARTIFACT item
```

`file` 只是实时 SSE 对 Tool 的补充展示，不是独立持久化时间线实体。

一个 Tool 可以产生多个 Artifact；每个 Artifact 都必须挂到产生它的 Tool。

### D5. Canonical timeline envelope

实时 SSE 和历史回放使用同一个 canonical 时间线信封，包含：

```text
protocolVersion
eventType
eventId
seq
runId
sessionId
itemId
parentItemId
agentId
kind
phase
itemStatus
orderKey
subOrder
delta
payload
```

实时事件额外带：

```text
transient=true
```

历史 committed item 永远带：

```text
transient=false
```

旧 `eventData` 协议最多保留在 HTTP/SSE 适配层，不进入领域模型和前端合并核心。

### D6. Stable identity keys

| Fact | Item ID | Parent | Source |
|---|---|---|---|
| LLM message | `llm:<llmInvocationId>` | optional tool/run context | `ai_agent_llm_invocation` |
| LLM reasoning | `llm:<llmInvocationId>:reasoning` | `llm:<llmInvocationId>` | `ai_agent_llm_invocation` |
| Tool call | `tool:<toolCallId>` | optional `tool:<parentToolCallId>` | `ai_agent_tool_invocation` |
| Artifact | `artifact:<artifactId>` | `tool:<toolCallId>` | `ai_agent_artifact` |
| Run final | `run:<requestId>:final` | none | `ai_agent_dialogue_run` |

禁止把以下字段作为持久化 item 身份 fallback：

- `messageId`；
- 临时 UUID；
- SSE `eventSeq`；
- 前端生成键。

### D7. Timeline order is allocated in Ledger transaction

- `order_key` 表示 session-scoped committed timeline order。
- `updated_seq` 表示传输层续流游标，不参与时间线排序。
- SSE `eventSeq` 与 `order_key` 分离。
- Artifact 的 `sub_order` 用于同一 Tool 下的多个文件排序。

### D8. Running timeline stream is server-owned

主 Agent 和子 Agent 使用同一个 server-owned stream：

```text
committed snapshot
  → live item upsert
  → run terminal
```

服务端负责处理快照与实时增量的接缝：

1. 先订阅 live bus。
2. 查询 committed snapshot 及 watermark。
3. 发送 snapshot。
4. flush snapshot 之后缓冲的 live item。
5. 持续发送 live item。

前端只按 `itemId` upsert，不自行拼接历史回放与实时帧。

### D9. One frontend timeline consumer

主 Agent 与子 Agent 共同使用：

```text
useSessionTimeline / useRunTimeline
  → TimelineStore
  → canonical chat projector
  → Dialogue
```

子 Agent 特有代码只允许负责：

- 选择 `childSessionId`；
- 获取 session/run 摘要；
- 渲染容器与标题。

禁止子 Agent 再拥有：

- 独立 replay 拉取策略；
- 独立 replay + live 合并；
- 独立 conclusion 判定；
- 独立 parent tag 剥离规则。

### D10. Run-final is the only conclusion

只有 `run:<requestId>:final` 可以映射为 `chat.conclusion`。

生成条件：

1. `DialogueRun` 进入终态；
2. `finalSummaryText` 或终态错误信息已确定；
3. Ledger run finish 事务成功。

`tool_call_count == 0` 不能作为最终答复判据。内部 WebFetch ask、压缩摘要、预算收尾文本都不能直接成为子 Agent 结论。

### D11. Legacy data policy

- 终态 run：从 Ledger 重建 canonical timeline directory。
- 未终态 run：不重建临时目录项。
- 旧 provisional 行：软删除。
- 历史回放保留只读兼容层，但新代码不得再产生 provisional 行。

### D12. Release model

- backend + frontend 锁步发布。
- 不做长期双写。
- 不保留第二套永久合并路径。
- 旧数据适配层只能读取旧格式，不能再写第二套身份。

## 3. Observed Failure Model

### 3.1 Data pollution exists for both single and multi-agent runs

已核实数据：

```text
run 2552, single main: artifact=20, ARTIFACT rows=34, orphans=14
run 2554, single main: artifact=10, ARTIFACT rows=16, orphans=6
run 2557, single main: artifact=0,  TOOL_CALL rows=66, provisional tools=33
run 2559, multi main:  artifact=14, ARTIFACT rows=28, orphans=14
run 2560, subagent:    artifact=4,  ARTIFACT rows=8,  orphans=4
```

结论：单 Agent 并非没有脏数据，而是主聊天实时链路绕过了运行中 replay 的脏目录项。

### 3.2 Why subagent preview exposes the problem

当前子会话预览会：

1. 调用 `getRunReplay()`，即使 run 仍在运行。
2. 优先消费 `timelineItems`。
3. 将 replay 与 live frames 合并。
4. 使用子会话专属 conclusion 规则。

因此 provisional artifact/tool 行、错误 result 投影和 run 未完成时的结论会先出现在子 Agent 面板。

### 3.3 Root causes

1. live SSE 事件被错误当作 durable fact 写入目录。
2. Timeline identity 从可空、可随机的 `messageId` 推导。
3. `TimelineItemProjection` 依赖多层 Map 嵌套猜测，契约不类型化。
4. SSE `eventSeq` 与 durable order 混用。
5. 子 Agent 预览拥有独立 replay/merge/conclusion 逻辑。
6. 最终答复通过“零工具 LLM = result”的启发式推断。

## 4. Target Architecture

```text
                    ┌─────────────────────────────┐
Agent runtime ──────┤ live SSE / in-memory buffer  │──> canonical live envelope
                    └─────────────────────────────┘

                    ┌─────────────────────────────┐
Agent runtime ──────┤ ToolLedgerRecorder          │
                    └──────────────┬──────────────┘
                                   │ one transaction
                                   ▼
                    ┌─────────────────────────────┐
                    │ Execution Ledger            │
                    │ run / llm / tool / artifact │
                    └──────────────┬──────────────┘
                                   │ TimelineFact
                                   ▼
                    ┌─────────────────────────────┐
                    │ TimelineProjectionWriter    │
                    │ narrow directory only       │
                    └──────────────┬──────────────┘
                                   │
                                   ▼
                    ┌─────────────────────────────┐
                    │ ai_agent_timeline_item      │
                    └──────────────┬──────────────┘
                                   │ join + payload assembly
                                   ▼
                    ┌─────────────────────────────┐
                    │ canonical TimelineItemEnvelope
                    └─────────────────────────────┘
                         │                 │
                    history API       live SSE
                         └────────┬────────┘
                                  ▼
                          useSessionTimeline
                                  ▼
                              Dialogue
```

## 5. Domain Model

### 5.1 TimelineItemKey

新增类型化身份，禁止字符串 fallback：

```java
sealed interface TimelineItemKey {

    record Llm(long invocationId) implements TimelineItemKey {}
    record LlmReasoning(long invocationId) implements TimelineItemKey {}
    record Tool(String toolCallId) implements TimelineItemKey {}
    record Artifact(long artifactId) implements TimelineItemKey {}
    record RunFinal(String requestId) implements TimelineItemKey {}

    String encode();
}
```

`encode()` 只允许输出 D6 定义的格式。

### 5.2 TimelineFact

新增 `sealed interface TimelineFact`：

```java
sealed interface TimelineFact permits
        LlmTimelineFact,
        ToolTimelineFact,
        ArtifactTimelineFact,
        RunTimelineFact {

    TimelineItemKey key();
    String sessionId();
    String runId();
    TimelineItemKind kind();
    TimelineItemPhase phase();
    TimelineItemStatus status();
    String parentItemId();
}
```

要求：

- `ArtifactTimelineFact` 构造时必须非空 `artifactId`；
- `ToolTimelineFact` 构造时必须非空 `toolCallId`；
- `LlmTimelineFact` 构造时必须非空 `llmInvocationId`；
- `RunTimelineFact` 构造时必须非空 `requestId` 和 terminal status；
- 所有 Fact 都在 Ledger 事务内创建。

### 5.3 TimelineProjectionWriter

唯一写入入口：

```java
interface TimelineProjectionWriter {

    void writeLlmStarted(LlmTimelineFact fact);

    void writeLlmFinished(LlmTimelineFact fact);

    void writeToolStarted(ToolTimelineFact fact);

    void writeToolFinished(ToolTimelineFact fact);

    void writeArtifacts(List<ArtifactTimelineFact> facts);

    void writeRunFinal(RunTimelineFact fact);
}
```

实现只能在 `AgentExecutionRecorderImpl` 的现有事务方法中调用。

### 5.4 TimelineFactAssembler

负责从 committed directory + Ledger join 组装 canonical payload：

- LLM：读取 invocation 的 response/reasoning/timing。
- Tool：读取 tool invocation 与 structured output。
- Artifact：读取 artifact 文件名、URL、大小、类型、父 Tool。
- Run final：读取 run `finalSummaryText`、status、时间。

assembler 不得依赖 `resultMap.resultMap.resultMap` 这种结构猜测。

## 6. Persistence and Schema Changes

### 6.1 `ai_agent_dialogue_session`

新增：

```sql
timeline_seq BIGINT NOT NULL DEFAULT 0
```

用途：

- 原子分配 session-scoped `order_key`；
- 与 `event_seq` 的 SSE 游标职责分离。

建议分配方式：

```sql
UPDATE ai_agent_dialogue_session
SET timeline_seq = LAST_INSERT_ID(timeline_seq + ?)
WHERE session_id = ?
```

实际实现必须通过现有 repository 端口，不允许 domain 直接操作 DAO。

### 6.2 `ai_agent_timeline_item`

继续使用现有列，但重定义语义：

| Column | Meaning |
|---|---|
| `item_id` | canonical TimelineItemKey |
| `order_key` | Ledger allocated timeline order |
| `sub_order` | sibling/artifact order |
| `updated_seq` | transport cursor / last observed event seq |
| `llm_invocation_id` | required for LLM source |
| `tool_invocation_id` | required for TOOL source |
| `artifact_id` | required for ARTIFACT source |
| `source_type` | LLM / TOOL / ARTIFACT / RUN |

必须增加应用层校验：

```text
ARTIFACT -> artifact_id != null && tool_invocation_id != null
TOOL     -> tool_invocation_id != null
LLM      -> llm_invocation_id != null
RUN      -> run_id != null
```

数据清洗完成后，再增加数据库 CHECK 约束或等价 schema guard。

建议索引：

```sql
(session_id, order_key, sub_order, item_id)
(run_id, order_key, sub_order, item_id)
(artifact_id)
(tool_invocation_id)
(llm_invocation_id)
```

### 6.3 Migration

新增：

```text
Cute-agent-app/src/main/resources/db/migrations/20261117_agent_timeline_consolidation.sql
```

迁移步骤：

1. `ai_agent_dialogue_session` 增加 `timeline_seq`。
2. 创建新索引。
3. 标记旧 provisional 行 `deleted=1`。
4. 对终态 run 重建 canonical directory。
5. 运行数据校验 SQL。
6. 校验通过后再添加 CHECK 约束。

同步更新：

```text
Cute-agent-app/src/main/resources/db/schema.sql
```

## 7. Backend Implementation Phases

### B0. Freeze current behavior with contract tests

目标：

- 先证明当前 live/history/child replay 的输入输出形状。
- 不改变业务行为。

测试：

- live file event 仍能显示完整文件名与 URL。
- history completed run 仍能显示 tool/artifact/final。
- child running run 能加载 committed facts + live delta。
- 内部 WebFetch ask 不能被当作最终 result。

### B1. Introduce typed timeline facts

新增：

- `TimelineItemKey`
- `TimelineFact`
- Fact subclasses
- `TimelineProjectionWriter`
- `TimelineFactAssembler`

修改：

- `AgentExecutionRecorderImpl`
- `ITimelineItemRepository`
- timeline DAO/mapper

验收：

- 每个 fact 都能导出唯一 item ID。
- 不存在 `messageId`/UUID fallback。
- Unit test 覆盖全部 key 格式和非法构造。

### B2. Make Ledger the only timeline writer

修改：

- `AgentExecutionRecorderImpl`
- `ToolLedgerRecorder`
- `AgentStreamProjection`
- `AgentTimelineEventProjector`

动作：

1. `AgentTimelineEventProjector` 删除 `persist()` 和对 timeline repository 的写依赖。
2. 重命名为 `AgentTimelineFrameEnricher`，只负责 transport sequence 和 canonical envelope 增强。
3. `AgentStreamProjection` 不再写 `ai_agent_timeline_item`。
4. `AgentExecutionRecorderImpl` 调用 `TimelineProjectionWriter`。
5. `file` live event 不产生 durable ARTIFACT。

验收：

- 跑一次 Tool 生成文件，`ai_agent_artifact` 数量与 ARTIFACT timeline 数一致。
- 不再出现 `item:` provisional tool 行。
- 不再出现 `artifact:<UUID>` 行。

### B3. Replace Map-based projection with typed assembly

修改：

- `TimelineItemProjection`
- `ReplayProjector`
- `ConversationHistoryReplayService`
- `BaseAgentStreamEventHandler`
- `AgentSessionPrinter`

动作：

1. 保留 `ReplayProjector` 作为 legacy data adapter，不再参与新 live 写入。
2. 删除从 `messageId` 推导持久化 item ID 的逻辑。
3. `BaseAgentStreamEventHandler` 不再构造多层 `resultMap` 让下游猜身份。
4. `AgentSessionPrinter` 输出 canonical metadata，阶段载荷只作为 payload。
5. `TimelineFactAssembler` 从 Ledger 生成 payload。

验收：

- 任意 file/tool/llm event 都不依赖三层 Map 才能读取 `toolCallId`。
- internal ask 的 payload 没有 run-final 身份。

### B4. Add run timeline query service

新增 case/domain query service：

```java
RunTimelineQueryService

TimelineSnapshot queryCommitted(String requestId, long afterSeq);
void subscribe(String sessionId, TimelineSink sink);
```

职责：

- 查询 committed timeline directory；
- 批量 join Ledger 内容；
- 输出 canonical item；
- 提供 running snapshot + live seam；
- terminal run 发送 snapshot 后收口。

### B5. Add canonical run timeline endpoint

建议端点：

```text
GET /api/agent/runs/{requestId}/timeline/stream?afterSeq={seq}
```

行为：

1. terminal run：发送 committed snapshot，然后 `run.completed|failed|stopped`。
2. running run：订阅 live bus，查询 snapshot watermark，发送 snapshot，再 flush live。
3. 重连：按 `afterSeq` 只补增量。

SSE 帧使用统一 `TimelineItemEnvelope`，不为子 Agent 增加第二套端点。

### B6. Remove subagent-specific backend behavior

检查并移除：

- 子 Agent 专属 timeline persistence；
- 子 Agent 专属 result inference；
- `toolCallCount == 0` 的 final result 推断；
- parent/session 不一致时的临时 fallback 身份。

`SubAgentSessionStreamPortAdapter` 仍可保留隔离流，但只负责创建标准 session projection，不拥有另一套时间线语义。

## 8. API Contract

### 8.1 Snapshot

SSE 首段发送 committed item，按 `order_key, sub_order, item_id` 排序：

```json
{
  "protocolVersion": "3",
  "eventType": "item.upserted",
  "itemId": "tool:call_123",
  "runId": "...",
  "sessionId": "...",
  "kind": "TOOL_CALL",
  "phase": "INTERMEDIATE",
  "itemStatus": "COMPLETED",
  "orderKey": 42,
  "subOrder": 0,
  "transient": false,
  "payload": {}
}
```

### 8.2 Live delta

```json
{
  "eventType": "item.delta",
  "itemId": "llm:17",
  "transient": true,
  "delta": "..."
}
```

### 8.3 Run final

```json
{
  "eventType": "item.completed",
  "itemId": "run:req-123:final",
  "kind": "ASSISTANT_MESSAGE",
  "phase": "FINAL",
  "itemStatus": "COMPLETED"
}
```

随后只发送一个 run terminal event：

```text
run.completed | run.failed | run.stopped
```

## 9. Frontend Refactor

### 9.1 Shared timeline store

新增：

```text
ui/src/utils/timeline/timelineStore.ts
ui/src/hooks/useRunTimeline.ts
ui/src/hooks/useSessionTimeline.ts
```

TimelineStore 行为：

- 以 `itemId` 为唯一 key；
- 按 `orderKey/subOrder/itemId` 排序；
- 新帧覆盖同一 item 的旧状态；
- `transient=true` 不进入 persistence cache；
- `phase=FINAL` 唯一决定 conclusion。

### 9.2 Shared chat projector

新增或收敛：

```text
timelineItemsToChat()
```

主 Agent 与子 Agent 都调用同一个 projector。

子 Agent 不再调用：

- `loadReplay(run.requestId)` 后再手动 merge；
- 自身 conclusion resolver；
- 自身 parent tag 剥离规则；
- fallback 到父卡 prompt 作为 conclusion。

### 9.3 AgentDetailPanel

修改：

```text
ui/src/components/Dialogue/AgentDetailPanel.tsx
```

职责缩小为：

1. 获取 child session/run summary。
2. 订阅 `useSessionTimeline(childSessionId)`。
3. 将共享 timeline projection 交给 `Dialogue`。
4. 保留子会话标题、状态和输入框。

### 9.4 Remove child replay merge

修改/删除：

```text
ui/src/utils/chat/subAgentChildSession.ts
ui/src/components/Dialogue/useSubAgentSession.ts
```

目标：

- 删除 running replay + live frame 双源手工合并。
- 删除 `buildChildSessionChat()` 内的子专属 conclusion 逻辑。
- 删除 replay 与 live 同时存在时的去重兜底。

### 9.5 Legacy read adapter

`timelineItems.ts` 保留旧目录兼容读取，但：

- 新历史 run 不再返回 `replayFrames` 优先路径；
- 旧 run 缺失 canonical item 时允许一次性 legacy 投影；
- 不允许新时代码根据旧 `messageId` 创建新 item。

## 10. Data Cleanup and Rebuild

### 10.1 Identify invalid rows

Soft-delete position:

```sql
kind = 'ARTIFACT'
AND artifact_id IS NULL
AND item_id LIKE 'artifact:%'
```

以及：

```sql
kind = 'TOOL_CALL'
AND tool_invocation_id IS NULL
AND item_id LIKE 'item:%'
```

### 10.2 Rebuild terminal runs

仅对 `ai_agent_dialogue_run.status` 已终态的 run：

1. 按 invocation_seq 重建 LLM items。
2. 按 tool dispatch 顺序重建 TOOL items。
3. 按 artifact ID 重建 ARTIFACT items。
4. 从 run finalSummary 重建 run-final。
5. 分配稳定 `order_key`。

### 10.3 Do not rebuild active runs

active run：

- 不读取 provisional directory；
- 由 live stream 补齐未结算部分；
- 终态后由正常 Ledger writer 写 canonical facts。

### 10.4 Verification SQL

新增数据必须满足：

```sql
SELECT COUNT(*)
FROM ai_agent_timeline_item
WHERE kind = 'ARTIFACT'
  AND (artifact_id IS NULL OR parent_item_id IS NULL);
```

结果必须为 0。

```sql
SELECT COUNT(*)
FROM ai_agent_timeline_item
WHERE item_id LIKE 'item:%'
   OR item_id LIKE 'artifact:%-%-%-%-%';
```

结果必须为 0。

```sql
SELECT r.request_id, r.artifact_count, COUNT(t.id)
FROM ai_agent_dialogue_run r
LEFT JOIN ai_agent_timeline_item t
  ON t.run_id = r.request_id
 AND t.kind = 'ARTIFACT'
 AND t.deleted = 0
WHERE r.deleted = 0
GROUP BY r.request_id, r.artifact_count
HAVING r.artifact_count <> COUNT(t.id);
```

结果必须为 0。

## 11. Test Strategy

### 11.1 Domain tests

- TimelineItemKey 编码固定。
- Artifact fact 无 artifactId 时构造失败。
- Tool fact 无 toolCallId 时构造失败。
- Run final 非终态时构造失败。
- `toolCallCount == 0` 不再生成 result。

### 11.2 Ledger integration tests

- 一个 Tool 写一个文件：Tool 1 条、Artifact 1 条。
- 一个 Tool 写多个文件：Tool 1 条、Artifact N 条。
- LLM 失败：不产生 run-final success。
- Run 成功：只产生一个 run-final。
- Ledger timeline 写失败：Ledger 事务回滚。

### 11.3 Replay tests

- running run 返回 committed snapshot + live delta。
- terminal run 返回 snapshot 后关闭。
- reconnect 按 afterSeq 只补缺失项。
- snapshot 与 live 重叠时按 itemId 幂等。
- artifact payload 从 artifact 表组装，不依赖 directory payload。

### 11.4 Frontend tests

- 主 Agent 和子 Agent 渲染同一组 canonical items 得到同一结构。
- 子 Agent 不再读取 `replayFrames` 优先路径。
- 内部 WebFetch ask 不生成 conclusion。
- 空 artifact_id 不会渲染 File card。
- run-final 是唯一 conclusion。
- fileListOnly 仍用于工作区文件聚合，不影响主时间线。

### 11.5 End-to-end acceptance

必须手工验证：

1. 单主 Agent 生成 1 个文件。
2. 单主 Agent 生成 3 个文件。
3. 单子 Agent 生成文件并保持运行。
4. 两个子 Agent 并行生成文件。
5. 子 Agent 内调用 WebFetch ask。
6. 运行中关闭并重新打开子 Agent 面板。
7. 运行中断网后重连。
8. 完成后刷新页面。

每种场景都核对：

- 工具卡数量；
- File 卡数量；
- artifact 表数量；
- timeline ARTIFACT 行数量；
- conclusion 来源；
- 顺序是否稳定。

## 12. Observability

新增日志与指标：

```text
timeline.invariant.violation
timeline.provisional.drop
timeline.snapshot.items
timeline.snapshot.watermark
timeline.live.buffer.flush
timeline.final.source
```

禁止记录：

- 用户完整 prompt；
- 文件内容；
- 工具敏感参数。

## 13. Rollout

### Pre-deploy

1. MySQL backup。
2. 执行 additive migration。
3. 运行 duplicate/orphan 数据报告。
4. 保留旧格式只读兼容能力。

### Deploy

1. 部署 backend canonical writer + stream。
2. 同窗口部署 frontend shared timeline consumer。
3. 关闭 live timeline persistence。
4. 清理 provisional rows。
5. 重建终态 run。

### Post-deploy

1. 检查 24 小时内新 run 的三个不变量 SQL。
2. 抽样单 Agent、单子 Agent、多子 Agent。
3. 对比真实 artifact 与 UI File 卡数量。

### Rollback

- 不恢复 live timeline 双写。
- 若 backend 有问题，回滚应用并使用数据库备份。
- 若 frontend 有问题，回滚 frontend；backend 的 committed timeline 数据仍保持 canonical。
- 禁止通过重新启用旧 provisional 写入来“修复”回滚。

## 14. File Impact Map

### Backend

```text
Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/
  TimelineItemKey.java
  TimelineFact.java
  TimelineProjectionWriter.java
  TimelineFactAssembler.java
  TimelineItemProjection.java                 (legacy adapter only)

Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/
  AgentExecutionRecorderImpl.java             (canonical writer calls)

Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/
  ConversationHistoryReplayService.java       (committed assembly only)
  ReplayProjector.java                        (legacy read fallback)

Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/handler/
  BaseAgentStreamEventHandler.java            (canonical payload)

Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/
  AgentSessionPrinter.java                    (canonical envelope)
  AgentStreamProjection.java                  (no timeline persistence)
  AgentTimelineEventProjector.java            (rename to frame enricher)
  SubAgentSessionStreamPortAdapter.java       (standard session projection)

Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/
  RunTimelineQueryService.java                (new)
```

### Frontend

```text
ui/src/utils/timeline/timelineStore.ts        (new)
ui/src/hooks/useRunTimeline.ts                (new)
ui/src/hooks/useSessionTimeline.ts            (new)
ui/src/utils/timelineItems.ts
ui/src/utils/conversationHistory.ts
ui/src/utils/chat/subAgentChildSession.ts
ui/src/components/Dialogue/useSubAgentSession.ts
ui/src/components/Dialogue/AgentDetailPanel.tsx
```

### Database

```text
Cute-agent-app/src/main/resources/db/migrations/20261117_agent_timeline_consolidation.sql
Cute-agent-app/src/main/resources/db/schema.sql
```

## 15. Execution Checklist

- [x] M0 捕获 live/history/child 三套现有行为快照测试。
- [x] M1 编写 `timeline_seq` 与索引迁移，并同步 `schema.sql`（尚未执行生产迁移）。
- [x] M1 增加 `TimelineItemKey`、`TimelineFact` 及单元测试。
- [x] M2 增加 `TimelineProjectionWriter`，接入 Ledger 事务。
- [x] M2 删除 live SSE 对 timeline directory 的持久化。
- [x] M2 确保 `file` 事件不生成 durable ARTIFACT 行。
- [x] M3 用 typed assembler 替换目录身份和 run-final 的内容猜测。
- [x] M3 确保 run-final 只来自 run terminal 事务。
- [x] M4 增加 run timeline snapshot + live stream 服务。
- [x] M4 增加 canonical `/timeline/stream` 端点。
- [x] M4 验证 snapshot/live 接缝与 afterSeq 重连（单元层）。
- [x] M5 增加前端共享 TimelineStore、`useRunTimeline` 与 `useSessionTimeline`。
- [x] M5 主 Agent 与子 Agent 统一走 canonical projector。
- [x] M5 删除子 Agent replay/live 双源合并与专属 conclusion。
- [x] M6 编写旧 provisional 行软删除迁移（尚未执行）。
- [ ] M6 重建终态 run 的 canonical directory（需备份/授权后单独执行）。
- [ ] M6 运行生产数据不变量 SQL（需连接目标库）。
- [x] M7 后端定向测试通过：domain 36、app 43。
- [x] M7 前端类型检查、生产构建通过；全量单测 1799 passed / 2 个既有基线失败。
- [x] M7 验证 run-final 快照项与 `run.completed` 控制帧分离，避免历史终答被吞。
- [x] M7 验证 `run.wake/run.wake_failed` 不触发终态，`WAITING_INPUT` 停驻后可按 revision 重订。
- [x] M7 验证 canonical `task_summary` 不会升级为 conclusion；只有 run-final 或终态 run summary 可兜底。
- [ ] M8 真实数据库 + 真实浏览器完成 8 个 E2E 场景。
- [ ] M8 检查生产日志、指标和 rollout 证据。

## 16. Acceptance Criteria

以下条件全部满足后，计划才算完成：

1. 新 run 不再产生 `item:*` provisional tool item。
2. 新 run 不再产生 `artifact:<UUID>`。
3. 所有 ARTIFACT item 都有非空 `artifact_id` 和父 Tool。
4. 所有持久化 ARTIFACT 都是 `COMPLETED`。
5. 一个真实 artifact 最多映射一个持久化 ARTIFACT item。
6. 实时 file event 仍能正常显示文件与工作区。
7. 历史回放中的 File 卡都带文件名、URL 和来源 Tool。
8. 子 Agent 运行中打开预览，不再出现提前 conclusion。
9. 内部 WebFetch ask 永远不是 conclusion。
10. 主 Agent 与子 Agent 使用同一时间线 projector。
11. running snapshot + live reconnect 不重复、不丢项。
12. artifact 数与 UI File 卡数一致。
13. 单 Agent、单子 Agent、多子 Agent 的数据与渲染规则一致。

## 17. Out of Scope

- token 级完整事件溯源；
- 把正文、reasoning、tool result 复制到 timeline 表；
- 修改聊天主面板视觉设计；
- 引入新的消息队列；
- 长期保留 backend/frontend 双时间线实现；
- 为未结算事件提供跨 JVM 崩溃恢复。
