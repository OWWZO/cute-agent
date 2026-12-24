---
title: US6 队列、FR-033 诊断与 FR-032 协议守卫实施计划
type: plan
status: active
owner: wwz
created: 2026-12-09
last_reviewed: 2026-12-09
scope: case + domain + infrastructure + trigger + ui + docs
---

# US6 队列、FR-033 诊断与 FR-032 协议守卫

> 2026-12-22 计划审计确认已完成，归档。

## 1. 结论与范围

本计划处理 032 Spec 剩余的三个边界，顺序按收益和风险排列：

1. **US6 队列展示**：把 `ai_agent_session_inbox` 的待投递消息投影成
   `ConversationSessionState.queue`，前端显示“排队中 / 正在接入 / 已暂停”，
   ACK 后自动移除，并支持取消。
2. **FR-032 协议版本守卫**：会话行协议只接受支持的主版本，不兼容时明确失败，
   不再让旧标签页静默按错误语义渲染。
3. **FR-033 可观测性**：增加会话诊断、live/cold diff 和前端连接诊断，
   让“重复、断档、恢复、陈旧响应”可以被定位，而不是靠猜。

同时做一个范围决定：

- **FR-036 的“工作区任务索引”从 032 裁掉**。032 只保留：
  - 会话 plan/todo 存在 `ConversationSessionState.plan`；
  - 任务不得以 `task` conversation row 进入执行轨迹。
- 如果以后确实需要跨会话的任务目录，单独立项，按独立 workspace 投影设计，
  不复用会话轨迹，也不成为第二套业务事实。

明确不做：

- 不新建队列表。`ai_agent_session_inbox` 已经是唯一事实源。
- 不把队列做成 conversation row，不新增 `queue` row kind。
- 不做前端本地队列的乐观增删；队列只认服务端 state。
- 不做轮询。队列变化通过会话状态失效事件 + `updateState` 增量推送。
- 不把 `ai_agent_conversation_row` 物化表重新引入。
- 不为了可观测性暴露用户正文；诊断只返回 id、状态、计数、哈希和耗时。

## 2. 当前事实基线

### 2.1 Inbox 已经是持久化事实

`ai_agent_session_inbox` 已有 `PENDING / CLAIMED / DELIVERED / HELD` 四个状态，
以 `(session_id, idempotency_key, deleted)` 做幂等，按 `id` 保证会话内顺序
（`Cute-agent-app/src/main/resources/db/schema.sql`）。

当前链路：

- 用户给运行中的 Agent 发消息：
  `AgentRunInjectApplicationService.injectThroughInbox` 调用
  `SessionInboxPort.offer(...)`，写入 `PENDING`。
- run 下一步：
  `SessionInboxPort.claimPending(...)` 原子认领，变成 `CLAIMED`。
- 消息进入工作记忆后：
  `ReactTurnCloseSupport` 调用 `ackDelivered(...)`，变成 `DELIVERED`。
- run 未成功收口：
  `releaseClaims(...)` 把未 ACK 的消息放回可投递状态。
- 用户 Stop：
  `holdPendingUserMessages(...)` 把用户消息变成 `HELD`。

### 2.2 当前 queue 是空壳

`ConversationSessionState.fromRows()` 里队列固定为空：

```java
.queue(Queue.builder()
        .items(List.of())
        .autoDrain(true)
        .pauseReason(null)
        .build())
```

原因不是漏写，而是 `fromRows` 只接收 conversation rows，看不到 Inbox 表。
它不应该为了队列去扫会话轨迹，也不应该把队列写成 row。

### 2.3 前端已有接收位置，但没有类型和 UI

- `ConversationSessionState.queue.items` 目前是
  `Record<string, unknown>[]`，没有稳定类型。
- `updateState` 已经是冻结的第五种增量，前端整体替换 state。
- 快照和实时状态走同一份 `ConversationSessionState`，刷新天然可以恢复。
- 队列不需要新的 SSE 通道，也不需要新的 BroadcastChannel 逻辑。

### 2.4 协议版本现状

- 会话行帧里已有 `protocolVersion: "1.0"`。
- 前端 `normalizeConversationFrame` 只做字符串兜底，不拒绝主版本。
- 服务端 rows/stream 没有校验客户端协议版本。
- 命令入口另有一套 `AgentIngressProtocol` 校验，和会话行协议不是同一件事。

## 3. 设计原则

1. **Inbox 是事实，state 是投影。**
   队列状态从数据库读，`ConversationSessionState.queue` 只是可删除的展示缓存。
2. **ACK 才移除，claim 不移除。**
   claim 可能失败并 release；只有消息真正进入工作记忆并 ACK，才算投递成功。
3. **队列不是行。**
   队列是会话级状态，不参与执行轨迹排序，不产生 assistant/tool 事实。
4. **服务端驱动，前端不猜。**
   前端不本地增删队列；发送后等待 state 出现，取消后等待 state 消失。
5. **队列和轨迹共用一个水位。**
   queue 变化也走 `updateState` 增量，使用同一个 `seq`，不能另开一条流。
6. **可观测性只读。**
   诊断和 diff 不允许修改投影、Inbox 或账本。

## 4. US6 队列详细设计

### 4.1 状态机

```text
                 offer
                   │
                   ▼
              ┌─────────┐
              │ PENDING │◄──────────────┐
              └────┬────┘               │
                   │ claim              │ releaseClaims
                   ▼                    │
              ┌─────────┐               │
              │ CLAIMED │───────────────┘
              └────┬────┘
                   │ ackDelivered
                   ▼
              ┌───────────┐
              │ DELIVERED │  不再展示
              └───────────┘

  PENDING/HELD ── cancel ──► CANCELLED（不再展示，保留审计）
  PENDING ── hold ──► HELD（Stop 后暂停）
  HELD ── release ──► PENDING
```

前端只展示 `PENDING / CLAIMED / HELD`：

| 状态 | 文案 | 可取消 | 可继续 |
|---|---|---:|---:|
| `PENDING` | 排队中 | 是 | 否 |
| `CLAIMED` | 正在接入 Agent | 否 | 否 |
| `HELD` | 已暂停，等待你确认 | 是 | 是 |
| `DELIVERED` | 不展示 | - | - |
| `CANCELLED` | 不展示 | - | - |

### 4.2 数据模型

新增一个展示 DTO，不复用完整 `SessionInboxItem`：

```text
QueueItem {
  itemId: string
  clientMessageId: string | null
  state: "PENDING" | "CLAIMED" | "HELD"
  preview: string           // 服务端截断，最多 80 字
  createdAt: string         // ISO-8601
  canCancel: boolean
  canResume: boolean
}
```

`Queue` 仍然是：

```text
Queue {
  items: QueueItem[]
  autoDrain: boolean
  pauseReason: string | null
}
```

约束：

- 只返回 `kind = USER_MESSAGE`、`visibility = ALL`、`deleted = 0` 的行。
- 后台通知不进用户队列；它仍然只影响模型上下文。
- 顺序固定按 `id ASC`，保证多入口/多标签页看到的顺序一致。
- `preview` 只用于展示，不能作为身份；身份只认 `itemId / clientMessageId`。

### 4.3 后端读模型

在 `SessionInboxPort` 增加只读方法：

```text
List<SessionInboxItem> listOutstanding(String sessionId, int limit)
```

SQL 语义：

```sql
WHERE session_id = ?
  AND kind = 'USER_MESSAGE'
  AND deleted = 0
  AND state IN ('PENDING', 'CLAIMED', 'HELD')
ORDER BY id ASC
LIMIT ?
```

不要直接复用 `countOutstanding`：它现在只统计 `PENDING / CLAIMED`，不包含
`HELD`，适合唤醒判断，不适合队列展示。

在 `SessionInboxPort` 增加取消方法：

```text
boolean cancelPending(String sessionId, long itemId)
```

SQL 只允许：

```sql
UPDATE ai_agent_session_inbox
SET state = 'CANCELLED'
WHERE id = ? AND session_id = ?
  AND state IN ('PENDING', 'HELD')
  AND deleted = 0
```

影响 0 行时再查一次：

- 已经是 `CANCELLED`：幂等返回成功；
- 已经是 `CLAIMED / DELIVERED`：返回“正在接入/已投递，无法取消”；
- 行不存在或不属于该会话：返回未找到。

`CANCELLED` 是新增状态。schema 的 `state` 列是 `VARCHAR(16)`，不需要改类型；
需要同步更新列注释、`SessionInboxItem` 常量和所有 `state IN (...)` 判断，
确保 `CANCELLED` 不会被 `countOutstanding / hasDeliverableKind` 当成待投递。

### 4.4 状态失效与投影刷新

新增一个轻量事件，例如 `SessionInboxChangedEvent(sessionId)`，在 Inbox 的
写操作完成后发布：

- `offer`
- `claimPending`
- `ackDelivered`
- `releaseClaims`
- `holdPendingUserMessages`
- `releaseHeldUserMessages`
- `cancelPending`

实现位置优先放在 `MyBatisSessionInboxPersistence` 内，用 Spring
`ApplicationEventPublisher` 发布；这是基础设施对应用层的失效通知，不是业务事实。
`releaseClaimsByIds` 目前没有 `sessionId` 参数，需要补上，否则无法发出带会话
身份的事件。

`SessionProjectionService` 监听该事件：

1. 失效该会话的 cold cache；
2. 如果存在活投影，读取 `listOutstanding(sessionId)`；
3. 映射成 `QueueItem`；
4. 调用 `SessionProjection.setQueue(items)`；
5. 如果 queue 真的变化，推一条 `updateState` 增量。

活投影不存在时不做任何推送：下次 `querySnapshot` 会重新构建冷快照，自然带上
最新队列。

### 4.5 SessionProjection 改动

`SessionProjection` 增加一个队列字段和三个入口：

```text
setQueue(List<QueueItem> queue) -> List<ConversationDelta>
snapshot()  // state 使用 fromRows(rows, status, queue)
syncState(applied) // state 使用当前 queue
```

规则：

- queue 变化不增加/删除行，只产生 `updateState`；
- `updateState` 使用同一个 `nextSeq()`，不能绕开行水位；
- `ConversationSessionState.equals` 必须包含 queue，否则 `syncState` 检测不到变化；
- `QueueItem` 用不可变值对象，保证 equals/hashCode 稳定；
- 旧分页快照（`queryOlderSnapshot`）的 state 不影响当前会话，前端
  `prependOlderRows` 也不会应用它的 state。

### 4.6 命令与 API

发送消息不需要新接口：`injectThroughInbox` 已经返回 `accepted / mode / queued /
held / clientMessageId`。需要补一个字段：

```text
inboxItemId
```

这样前端在 Inbox 落库后就能把乐观用户行和队列项关联起来，取消时能精确移除，
不用等下一次 state。

取消接口建议：

```text
POST /api/agent/sessions/{sessionId}/inbox/{itemId}/cancel
```

响应：

```text
{ accepted: boolean, state: "CANCELLED" | "CLAIMED" | "DELIVERED", message: string }
```

幂等：重复取消同一 item 返回成功；已 claim/delivered 返回明确失败。
鉴权：沿用 `ConversationSessionAuthorizationService`，只能操作自己的会话。

继续接口（已实现）：

```text
POST /api/agent/sessions/{sessionId}/inbox/resume
```

它先释放 `HELD` 用户消息（`HELD → PENDING`），再调用
`BackgroundTaskWakePort.resumeHeld(sessionId)` 强制唤醒一次；这次唤醒不能被
会话的 `STOPPED` 状态或 `HELD` 暂停标记挡回，否则用户点了“继续”也不会开新 run。
成功响应必须带 `released > 0`、`wakeScheduled=true`，并随后看到
`latestRequestId` 变化、`status=RUNNING`、队列项 `PENDING → CLAIMED → 消失`。

### 4.7 前端设计

类型：

- `ui/src/conversation/protocol/rows.ts` 把 `queue.items` 从
  `Record<string, unknown>[]` 改为 `QueueItem[]`；
- `normalizeConversationSessionState` 丢弃缺 `itemId` 或状态非法的项；
- 位置保留在 `state.queue`，不新增 row。

UI：

- 在 `ChatView` 输入区上方新增 `SessionQueueBar`，数据只读
  `sessionState.queue`，不自己维护队列。
- 折叠态：`排队中 N 条`；展开后逐条显示预览、状态和操作。
- `PENDING` 行显示“取消”；`HELD` 行显示“取消 / 继续”；
  `CLAIMED` 行只显示“正在接入”。
- `PENDING / HELD` 行还显示“编辑”：服务端取消原项并返回 Inbox payload 里的
  完整 `text`，前端回填同一条输入框。不能用截断的 `preview` 回填，否则会静默
  丢掉后半句。
- 取消后不要本地立刻删除；等服务端 `updateState` 回来再移除。
  如果 1 秒内没有回包，显示“取消中”，避免重复点击。
- 队列条不进入时间线，不参与轮次分组，不影响滚动锚点。
- 视觉沿用现有苹果风 token，不新增一套颜色/圆角/阴影。

乐观用户行：

- 用户发送时仍可乐观显示自己的消息，这是 FR-024 允许的；
- 该用户行必须带 `clientMessageId`，用于和 `QueueItem.clientMessageId` 对齐；
- 取消成功后，按 `clientMessageId` 移除尚未落账的乐观用户行；
- 如果消息已经 `DELIVERED`，取消失败，用户行保留。

刷新和多标签页：

- 队列来自快照 state，刷新后自动恢复；
- queue 变化通过 `updateState` 走现有 rows SSE；
- 跨标签页由现有 BroadcastChannel 水位收敛，不需要新增同步代码。

### 4.8 边界场景

| 场景 | 期望行为 |
|---|---|
| 重复发送同一 `clientMessageId` | Inbox 幂等，只出现一条队列项 |
| run 认领后失败并 release | 从“正在接入”回到“排队中” |
| 用户 Stop | 未投递项变 `HELD`，显示“已暂停” |
| 点“继续” | 释放 `HELD → PENDING` 并强制唤醒；必须开新 run，不能被 `STOPPED` 挡回 |
| 继续后刷新 | 新 run 的 `status/latestRequestId` 由活投影实时推进，刷新仍看到同一状态 |
| 编辑排队消息 | 取消原项，完整原文回到输入框；队列条消失，不重复发送 |
| 取消 `PENDING` | 变 `CANCELLED`，队列移除，乐观用户行移除 |
| 取消 `CLAIMED` | 拒绝，提示“正在接入，无法取消” |
| ACK 成功后刷新 | 队列不再出现该条，聊天记录保留 |
| 两个标签页同时打开 | 两边看到相同顺序；取消后两边同时消失 |
| 旧服务端没有 queue 字段 | 前端按空队列降级，不崩溃 |
| 队列超过 50 条 | 只返回前 50 条，并返回总数供 UI 显示“还有 N 条” |

## 5. FR-032 协议版本守卫

### 5.1 目标

会话行协议升级时，旧标签页必须明确失败，而不是静默按错误语义渲染。

### 5.2 规则

- 版本格式：`major.minor`；
- 主版本相同：兼容；未知字段忽略；未知 row kind 继续渲染
  `systemNotice`；
- 主版本不同：拒绝应用帧，进入明确错误态；
- 缺省版本按 `1.0` 处理，兼容旧服务端。

### 5.3 客户端

- 在 `sessionConnection` 解析帧后先校验 `protocolVersion`；
- 不兼容时：
  - 不调用 `applySnapshot / applyDelta`；
  - 设置 connection error；
  - 文案：“页面协议版本不兼容，请刷新或升级客户端”；
  - 不再按 1 秒自动重连，避免对不兼容服务端形成风暴。
- `buildConversationRowsStreamUrl` 增加 `protocolVersion=1.0` 查询参数；
- 记录一次 `protocol_mismatch` 日志/指标。

### 5.4 服务端

- rows / rows/stream 接受可选 `protocolVersion` 参数；
- 主版本不是 1 时：
  - REST 返回明确的业务错误；
  - SSE 在建流前返回错误，或发送一个 `error` 帧后 complete；
- 不能把不兼容客户端接进投影后再让它自己猜。

### 5.5 测试

- 客户端收到 `2.0` 帧：不落 store，connection 进入 error，文案正确；
- 客户端收到 `1.7` 帧：正常应用，未知字段忽略；
- 服务端收到 `2.0` 握手：拒绝，不创建 sink；
- 旧服务端不带版本：客户端按 1.0 正常工作。

## 6. FR-033 可观测性

### 6.1 会话诊断接口

```text
GET /api/agent/diagnostics/sessions/{sessionId}
```

返回：

```text
{
  sessionId, logEpoch, seq, watermark, status, rowCount,
  live: {
    active, sinks, startedAt, lastFrameAt, lastResyncReason,
    coldBuildMs, cacheHit
  },
  queue: { pending, claimed, held, cancelled, total },
  inconsistencies: {
    duplicateRowIds, missingOrderKeys, rowsWithoutIdentity
  }
}
```

普通用户只能看自己的会话；不返回正文。

### 6.2 live / cold diff

```text
GET /api/agent/diagnostics/sessions/{sessionId}/diff?tailRuns=8
```

同时构建：

- 冷回放：Execution Ledger；
- 活投影：当前 `SessionProjection`。

逐行比较：

```text
{
  same: boolean,
  comparedRows: number,
  missingInLive: string[],
  extraInLive: string[],
  fieldDiffs: [{ rowId, field, cold, live }]
}
```

字段只比较 `kind / status / orderKey / payloadHash`，不返回完整正文。
该接口仅管理员或开发态可用。

### 6.3 前端连接诊断

`sessionConnection` 暴露只读：

```text
getSessionConnectionDiagnostics(): Array<{
  sessionId, consumers, phase, attempt, tailRuns,
  lastFrameAt, keepWarm, controllerAborted
}>
```

只在开发态或管理员诊断面板展示，不进入普通用户界面。

### 6.4 指标与日志

项目已有 Actuator，优先用 Micrometer：

```text
conversation_rows_stream_opened_total{reason=open}
conversation_resync_total{reason=completed|empty_projection|explicit}
conversation_duplicate_row_total{reason=cold}
conversation_protocol_mismatch_total{reason=rows|stream}
```

已实现方式：case 层只发布 `ConversationProjectionTelemetryEvent`，app 层
`ConversationProjectionMetrics` 监听后写入 `MeterRegistry`，case 不依赖 Micrometer。
`conversation_delta_rejected_total` 不在服务端新增客户端遥测接口，仍通过
`getSessionConnectionDiagnostics()` 暴露拒绝原因。

日志只记录 `sessionId / logEpoch / seq / rowId / reason`，不记录正文。

### 6.5 验收

- 人为注入一条重复 row：诊断返回 `duplicateRowIds`；
- 人为让活投影少一行：diff 返回 `missingInLive`；
- 手动触发一次跳号：诊断能看到 `lastResyncReason=gap`；
- 两个标签页各一条 rows SSE：诊断能分别看到 consumers 和连接状态。

## 7. FR-036 范围决定

### 7.1 三个概念不要混

| 概念 | 内容 | 存放 |
|---|---|---|
| 执行轨迹 | 用户消息、助手回复、工具、子 Agent | conversation rows |
| 会话 plan/todo | 当前会话的执行计划 | `ConversationSessionState.plan` |
| 工作区任务索引 | 跨会话的 workspace 任务目录 | 独立 workspace 投影 |

### 7.2 决定

- 032 只保留前两项。
- “工作区任务索引”从 032 裁掉；如果产品确实需要，单独立项。
- 理由：当前产品模型是“一个会话就是一个任务”，侧栏“任务”本质上是会话列表；
  强行做索引会引入第三套导航事实，收益低、维护成本高。

### 7.3 文档同步

- 修改 `specs/032-agent-conversation-projection/spec.md` 的 FR-036，
  明确工作区任务索引不在本 feature 范围；
- 在现状文档的“已裁剪”段落登记；
- 不改现有侧栏标题，不把 `workspaceTaskList` 伪装成任务索引。

## 8. 任务拆分与工作量

### Phase A：队列后端读模型（1.5 天）

| ID | 任务 | 主要文件 |
|---|---|---|
| A1 | 增加 `CANCELLED` 常量与状态判断 | `SessionInboxItem`、mapper |
| A2 | 增加 `listOutstanding` / `cancelPending` | `SessionInboxPort`、`MyBatisSessionInboxPersistence`、`ISessionInboxDao`、`session_inbox_mapper.xml` |
| A3 | Inbox 写操作发布 `SessionInboxChangedEvent` | `MyBatisSessionInboxPersistence` |
| A4 | `QueueItem` + `ConversationSessionState.fromRows(..., queue)` | `ConversationSessionState` |
| A5 | `SessionProjection` 队列字段、snapshot、syncState | `SessionProjection` |
| A6 | `SessionProjectionService` 监听事件、刷新 queue、失效 cold cache | `SessionProjectionService` |
| A7 | `injectThroughInbox` 返回 `inboxItemId` | `AgentRunInjectApplicationService` |

### Phase B：队列 API 与前端（1.5 天）

| ID | 任务 | 主要文件 |
|---|---|---|
| B1 | 取消/继续接口 + 鉴权 | `AgentSessionInboxController`（新建） |
| B2 | 前端 `QueueItem` 类型与 normalize | `ui/src/conversation/protocol/rows.ts` |
| B3 | `SessionQueueBar` 组件 | `ui/src/components/ChatView/` |
| B4 | 取消/继续 service 与乐观行关联 | `ui/src/services/`、`ChatView` |
| B5 | 队列样式与苹果风 token 对齐 | `ui/src/components/ChatView/` |

### Phase C：FR-032 协议守卫（0.5 天）

| ID | 任务 | 主要文件 |
|---|---|---|
| C1 | 协议版本解析与兼容判断 | 新建 `ConversationProtocol` 或现有 protocol 包 |
| C2 | 客户端拒绝不兼容主版本 | `sessionConnection` |
| C3 | 服务端握手校验 | `AgentConversationProjectionController` |
| C4 | 错误文案、日志、指标 | 同上 |

### Phase D：FR-033 诊断（1.5 天）

| ID | 任务 | 主要文件 |
|---|---|---|
| D1 | 会话诊断 DTO + 接口 | `AgentConversationDiagnosticsController`（新建） |
| D2 | live/cold diff 服务 | `SessionProjectionService` 或新诊断服务 |
| D3 | 前端连接诊断导出 | `sessionConnection` |
| D4 | 开发态诊断面板 | `ui/src/components/ChatView/` |
| D5 | Micrometer 计数器与结构化日志 | case / trigger |

### Phase E：测试、文档与真实验收（1 天）

| ID | 任务 |
|---|---|
| E1 | 后端单测：Inbox、state、projection、controller |
| E2 | 前端单测：queue、protocol、diagnostics |
| E3 | 真实浏览器双标签验收 |
| E4 | 同步架构、schema、test-suite-map、现状文档 |

总计约 **6–7 人日**，其中 Phase A/B 是主路径，C 可以并行，D 可以后置。

## 9. 测试计划

### 9.1 后端

- `MyBatisSessionInboxPersistenceTest`
  - `listOutstanding` 包含 `PENDING/CLAIMED/HELD`，排除 `DELIVERED/CANCELLED`；
  - 取消幂等；取消 `CLAIMED` 失败；取消别的会话失败；
  - `ackDelivered` 后不再出现在 outstanding。
- `ConversationSessionStateTest`
  - queue overlay 参与 equals；
  - 空 queue 与旧服务端兼容；
  - 顺序稳定。
- `SessionProjectionServiceTest`
  - 快照带 queue；
  - queue 变化产生 `updateState`，seq 连续；
  - queue 变化不增加 row；
  - cold cache 失效后重新读到新 queue。
- `AgentRunInjectApplicationServiceTest`
  - `queued/held` 返回 `inboxItemId`；
  - 重复 `clientMessageId` 只产生一条。
- 控制器测试：取消/继续的鉴权、幂等、错误码。

### 9.2 前端

- `rows.test.ts`：queue normalize、非法状态丢弃、未知字段忽略。
- `SessionQueueBar.test.tsx`：
  - 三种状态文案；
  - 取消/继续按钮；
  - `CLAIMED` 不可取消；
  - 空队列不渲染。
- `sessionConnection.test.ts`：协议主版本不兼容不落 store、进入 error。
- `ChatView` 测试：取消后按 `clientMessageId` 移除乐观用户行。
- `conversationProjectionStore.test.ts`：queue 随 `updateState` 整体替换。

### 9.3 真实浏览器验收

1. 两个标签页打开同一会话；
2. A 在运行中连续发送两条消息；
3. 两个标签页都出现“排队中 2 条”，顺序一致；
4. 第一条变“正在接入”，ACK 后消失；第二条仍在；
5. 取消第二条，两个标签页同时消失，聊天区不留下重复用户行；
6. Stop 后发送一条，显示“已暂停”，继续后恢复投递；
7. 刷新任一标签页，剩余队列和聊天内容一致；
8. 全程重复助手行 0、重复用户行 0、重复工具行 0。

## 10. 文档同步

代码落地后必须同步：

- `docs/architecture/timeline-render-contract.md`
  - 队列是 session state，不是 row；
  - ACK 才移除；
  - 协议版本守卫。
- `docs/reference/database-schema.md`
  - `CANCELLED` 状态；
  - `listOutstanding` 查询语义。
- `docs/reference/test-suite-map.md`
  - 新增队列、协议、诊断测试。
- `docs/plans/active/2026-12-09-conversation-architecture-status.md`
  - US6 从“部分”更新；
  - FR-036 裁剪；
  - FR-032/033 状态。
- `specs/032-agent-conversation-projection/spec.md`
  - FR-036 范围调整；
  - 队列/协议/诊断的验收口径补清楚。

## 11. 完成标准

- [ ] 给运行中的 Agent 发消息，前端能看到队列；ACK 后自动减少一条。
- [ ] `PENDING` 可取消，`CLAIMED` 不可取消，`HELD` 可继续。
- [ ] 刷新、双标签页、Stop 后队列状态一致。
- [ ] 队列不产生任何 conversation row；重复行数量为 0。
- [ ] 不兼容协议主版本明确失败，不静默渲染。
- [ ] 诊断接口能回答“为什么多/少/重复了一行”。
- [ ] FR-036 的工作区任务索引已从 032 正式裁剪。
- [ ] 相关单测、tsc、eslint、docs check 全部通过。

## 12. 风险与回滚

| 风险 | 处理 |
|---|---|
| Inbox 事件风暴 | 只在写操作后发事件，不轮询；合并同一批 ACK |
| queue 与行状态竞态 | 共用 `seq`；queue 只产生 `updateState`，不碰 row |
| `CANCELLED` 影响唤醒 | 所有 `state IN (...)` 明确排除；补回归测试 |
| 预览泄露正文 | 服务端截断 80 字；诊断接口不返回正文 |
| 协议守卫误伤旧服务端 | 缺省按 1.0；只有明确主版本不同才拒绝 |
| 诊断接口被滥用 | 会话诊断走归属校验；diff 仅管理员/开发态 |
| 前端视觉回归 | 复用现有 token 和组件，不改时间线布局 |

回滚策略：

- 队列：前端隐藏 `SessionQueueBar` 即可回到“无队列展示”，后端 state 字段保留但为空；
- 协议守卫：回退客户端校验和服务端握手校验即可；
- 诊断：接口和面板独立，删除不影响主链。

## 13. 明确不做

- 不做物化 `ai_agent_conversation_row` 表；
- 不做 workspace 单连接 + topic 订阅；
- 不做独立 `WorkspaceFileProjection`；
- 不做外部编辑器 watcher / generation；
- 不做跨会话任务索引；
- 不做前端本地队列缓存或 localStorage 队列。

## 14. ZCode 对照与取舍

ZCode 的队列、协议和诊断不是“另一套架构”，但也不是逐行相同。对照结论：

### 14.1 相同的部分

- 队列是 **session state**，不是 conversation row。
  ZCode 的 `QueueState` 出现在 `snapshot` 和 `StatePatch.queue` 中，不进入
  `conversationRow`。
- 队列由服务端裁决，前端只消费。
  ZCode 的 `CommandInbox` 负责 admission、幂等、串行和 `queueItemId`；
  Renderer 只保留未提交草稿和 pending optimistic overlay。
- 队列项有稳定身份。
  ZCode 用 `queueItemId = queue_${commandId}`；本项目用 Inbox 自增 `id` +
  `clientMessageId`。
- 快照 + 增量共用一套状态。
  ZCode 是 `snapshot.queue` + `statePatch.queue`；本项目是
  `ConversationSnapshot.state.queue` + `updateState.queue`。
- 队列与执行轨迹分离。
  队列项不会变成 user/assistant/tool row，只有真正投递并进入 transcript 后才
  产生执行事实。

### 14.2 不同的部分

| 维度 | ZCode | 本项目计划 |
|---|---|---|
| 持久化 | `QueueState` **不持久化**；CLI 进程死亡即丢，客户端对账后由用户决定重发 | `ai_agent_session_inbox` 持久化；进程重启后仍可恢复 |
| 身份 | `queueItemId = queue_${commandId}` | Inbox `id` + `clientMessageId` |
| 状态 | `dispatch: admitted/queued/reserved/promoting/drained` + `delivery/steer` | `PENDING/CLAIMED/HELD/DELIVERED/CANCELLED` |
| 排序 | `admissionSeq + queuePosition` | Inbox 自增 `id` 就是 admission 顺序 |
| 操作 | delete / edit / sendNow / reorder / resume / setAutoDrain | 首版 cancel / resume；edit/sendNow/reorder 后置 |
| 协议 | wire 版本用 Zod literal 严格校验；projection 另有 `protocolVersion=1` | 首版对会话行投影做 major version guard |
| 诊断 | OpenTelemetry metrics/trace + SQLite `debugCounts` | 会话诊断接口 + live/cold diff + 前端连接诊断 |

### 14.3 应该借鉴的

1. **`delivery.requested/admitted` 的思路**：
   区分“用户想立即发 / 想排队 / 想引导”和“服务端实际裁决成什么”。
   本项目的 `inject` 返回值已经有 `injected/queued/held`，可以在 QueueItem 上
   保留 `delivery` 字段，避免前端按结果猜。
2. **`pauseReason` 枚举**：
   ZCode 用 `stopped / manual / error`，本计划已有 `pauseReason`；建议固定为
   同样的枚举，UI 文案不要靠自由字符串。
3. **暂停横幅 + resume**：
   ZCode 的 `ConversationQueuePanel` 在 `autoDrain=false` 时显示暂停原因和恢复
   按钮；本项目可以直接复用这个交互，不必另造一套。
4. **队列操作要等 ACK**：
   ZCode 的 edit/delete/sendNow 都是 command + ACK；本项目 cancel/resume 也应
   等服务端确认后再移除/恢复，不做本地立即删除。

### 14.4 不应该照抄的

1. **不照抄“队列不持久化”**：
   ZCode 是 CLI 单进程模型，队列丢了可以由客户端对账后让用户重发；
   本项目已经有 `ai_agent_session_inbox`，持久化是既得优势，退回内存队列是倒退。
2. **不照抄 `admissionSeq`**：
   ZCode 需要它是因为内存队列没有数据库自增 id；本项目的 Inbox `id` 已经单调，
   再维护一个 `admissionSeq` 会产生第二套顺序事实。
3. **不首版做 edit/sendNow/reorder**：
   这三个操作会牵涉“撤回草稿、停止当前 run、重排待投递项”，范围远大于
   “展示 + 取消”。先把 cancel/resume 跑稳，再按真实使用频率决定。
4. **不把 wire 版本和 projection 版本混成一个**：
   ZCode 明确区分物理 wire 版本和 projection `protocolVersion`；本项目如果未来
   改传输层，也应该分开，而不是让一个版本号同时承担两种兼容责任。

### 14.5 一句话总结

ZCode 验证了本计划的抽象是对的：**队列是会话状态，不是执行轨迹；服务端裁决，
前端只读；快照 + 状态增量收敛**。本项目与它的主要差异不是架构，而是
**我们把队列持久化了**，所以可以实现“进程重启后队列还在”，这是比 ZCode
当前实现更强的一侧；代价是 Inbox 写操作和状态失效事件必须做扎实。

## 15. 实施结果（2026-12-09）

Phase A–D 已落地：

- Inbox 新增 `CANCELLED`；`listOutstandingUserMessages` / `findItem` /
  `cancelPending` / `countCancelledUserMessages` 已接入端口、DAO 与 mapper。
- Inbox 写操作发布 `SessionInboxChangedEvent`；`SessionProjectionService`
  失效冷缓存并对活投影推 `updateState`，队列与轨迹共用同一水位。
- `ConversationSessionState.queue.items` 已改为 typed `QueueItem`；
  `SessionProjection.setQueue` 只发 state，不新增行。
- 新增 `POST /api/agent/sessions/{sessionId}/inbox/{itemId}/cancel` 与
  `POST /api/agent/sessions/{sessionId}/inbox/resume`，沿用会话归属鉴权。
- 前端新增 `SessionQueueBar`，只读 `state.queue`；取消/继续后等待服务端
  `updateState`，不做本地队列增删。
- 协议主版本守卫已在客户端 `sessionConnection` 与服务端 rows / rows/stream
  同时生效；不兼容时不落 store、停止自动重连。
- 新增 `/api/agent/diagnostics/sessions/{sessionId}` 与 `/diff`；前端导出
  `getSessionConnectionDiagnostics()`。
- 已补 Micrometer 指标：rows 流打开、活投影重同步、协议主版本不匹配、
  冷回放重复 rowId；指标只带低基数 `reason` 标签。
- HELD 继续已真实验收：`released=1`、`wakeScheduled=true`、新 run 启动、
  `latestRequestId` 切换、`HELD → PENDING → CLAIMED → 消失`，刷新后状态一致。
- 队列编辑已真实验收：服务端返回完整原文（非 preview），前端输入框收到同一文本，
  原队列项变 `CANCELLED` 并消失。

未做：队列 sendNow / reorder、`conversation_delta_rejected` 的服务端遥测接口
（保留在前端连接诊断）。
