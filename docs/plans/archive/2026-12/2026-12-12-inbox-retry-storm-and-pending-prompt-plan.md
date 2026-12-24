---
title: Session Inbox 重试风暴与前台提示词闪回修复计划
type: plan
status: active
owner: wwz
created: 2026-12-12
last_reviewed: 2026-12-12
scope: Cute-agent / Session Inbox 投递状态机、后台唤醒、前端乐观用户行
supersedes:
superseded_by:
---

# Session Inbox 重试风暴与前台提示词闪回修复计划

> 2026-12-22 王确认免验收，直接归档。

## 1. 结论

本轮修两个独立问题，但按风险顺序实施：

1. **P0：Inbox 重试风暴**。用户消息在 run 失败前没有被真正消费，收口时被放回
   `PENDING`；唤醒器又把 `PENDING` 当成“新消息”，于是每约 3 秒开一轮新 run，
   直到用户手动停止。数据库已证实同一会话连续产生 26 轮 `user_inbox` run。
2. **P1：前台提示词闪回**。发送后乐观用户行已经进入 `conversation.chatList`，
   但 ChatView 的占位行从 canonical 投影派生的 `activeChat.query` 取文本；新 run
   的行还没到投影时，`activeChat` 仍是上一轮，所以先显示上一轮提示词。

第一个是后端状态机缺“尝试次数 / 退避 / 失败终态”；第二个是前端同一个“当前轮”
混用了乐观层和 canonical 层两个数据源。两者都不能靠加一个 if 或改一条 SQL
长期兜住。

## 2. 现象与证据

### 2.1 重试风暴

现场会话：`session-1797074280147-956`。

- Inbox 只有一条用户消息：`你用codemode批量操作`。
- 该消息创建于 `2026-12-12 19:33:46`，长期保持 `PENDING`。
- 从 `20:24:59` 开始，后端以约 3.2 秒间隔连续创建 26 轮 `trigger_source=user_inbox`
  的 run。
- 26 轮全部以 `LLM_THINK_FAILED` 结束，单轮耗时约 0.4 秒。
- 用户在 `20:26:17` 手动停止，最后一轮 `USER_STOP`，Inbox 项随后变为 `CANCELLED`。

结论：截图里的重复不是前端渲染重复，而是后端真的开了 26 轮 run。每一轮都写入
了真实的用户消息、失败结果和 run 边界，所以时间线如实展示出了 26 轮。

### 2.2 提示词闪回

发送新提示词后，前端在 `conversation.chatList` 末尾创建了正确的乐观 chat，
`query` 就是本次输入。但主区渲染的 `activeChat` 来自 canonical 投影派生的
`visibleChatList`；新 run 的 `userInput` 行还没进入投影时，最后一条仍是上一轮。

占位行和最后一轮 fallback 都读取 `activeChat?.query`，于是先显示上一轮提示词；
等新 run 的行进入投影后，占位行退场，才显示本次输入。

## 3. 根因

### 3.1 Inbox 重试风暴

当前链路：

1. `AgentRunInjectApplicationService.injectThroughInbox` 只把消息 `offer` 成
   `PENDING`，然后返回“已作为指导发送”。
2. 运行中的 Agent 只有在下一个 step 边界才会 `claimPending` 并 drain 这条消息。
3. 如果当前 run 在下一个 step 之前失败，消息仍然没有被 claim，也没有 ACK。
4. 收口时 `DefaultRunSettlementService.releaseInboxClaims` 把该 run 的 claim
   释放回 `PENDING`。
5. `BackgroundTaskWakeAdapter.onRunSettled` 看到 `PENDING`，安排下一次唤醒。
6. 唤醒 run 再次 claim 同一条消息，但模型在 drain 之前就失败；失败路径
   `releaseAllClaims` 又把它放回 `PENDING`。
7. 回到第 5 步，无限循环。

核心缺陷：

- `PENDING` 同时表示“新消息从未尝试”和“消息尝试过但 run 失败”，唤醒器无法区分。
- 没有 `attempt_count`，所以没有“最多重试几次”的边界。
- 没有 `next_attempt_at_ms`，所以失败后立即重新排队，没有退避。
- 没有 `FAILED` 终态，重试耗尽后也没有停止条件。
- `releaseClaims` 对所有终态无条件回到 `PENDING`，包括模型不可用、用户停止等
  不应该自动重试的场景。
- 前端“已作为指导发送”只代表入队成功，不代表 Agent 已经取走；用户看到的
  语义和实际投递语义不一致。

次要问题：

- `countDeliverableKindExceptRun` 当前把“被另一个 run 有效 claim 的消息”也算作
  可投递，只按 `claimed_by_run_id <> runId` 判断，没有要求 lease 过期。这与
  `hasDeliverableKind`、`claimPending` 的判定不一致，可能在多 run/子 Agent
  场景制造重复唤醒。

### 3.2 提示词闪回

发送时：

- `useConversationStream.createRunningChat` 使用 `inputInfo.message` 创建乐观 chat。
- 该 chat 被 append 到 `conversation.chatList`，内容是正确的本次输入。

渲染时：

- `ChatView` 的 `visibleChatList` 来自 `mainProjection.turns`，不是
  `conversation.chatList`。
- `activeChat = visibleChatList[last]`，所以在投影追上之前它仍是上一轮。
- `pendingRowTurn` 使用 `activeChat?.query`。
- `rowTranscriptTurns` 的最后一轮 fallback 和 `fallbackUserText` 也使用
  `activeChat?.query`。

结果就是：乐观层有正确文本，但占位行读了 canonical 层的旧文本。

## 4. 设计原则

1. **Inbox 是投递事实源，队列只是投影。**
   不新建第二套队列表，不把队列做成 conversation row。
2. **重试必须是显式状态机。**
   每次 claim 都记录尝试；失败按策略退避或进入 `FAILED`，不能无限回到 `PENDING`。
3. **只有真正可投递的消息才能触发唤醒。**
   `CLAIMED` 未过期、`FAILED`、`HELD`、`DELIVERED`、`CANCELLED` 都不能触发自动唤醒。
4. **用户停止优先于自动重试。**
   `STOPPED` 产生的未消费消息进入 `HELD`，不能回到 `PENDING` 自动开新 run。
5. **前端“当前轮文本”只认提交快照。**
   新 run 的占位行必须使用本次提交的文本，不能从 canonical 的上一轮推导。
6. **入队成功和投递成功分开表达。**
   前端不能把 `offer` 成功显示成“Agent 已收到并处理”。

## 5. Inbox 状态机

### 5.1 目标状态

```text
                 offer
                   │
                   ▼
              ┌─────────┐
              │ PENDING │◄────────────────────┐
              └────┬────┘                     │
                   │ claim（attempt_count+1）  │
                   ▼                          │
              ┌─────────┐                     │
              │ CLAIMED │                     │
              └────┬────┘                     │
                   │ ackDelivered             │
                   ▼                          │
              ┌───────────┐                   │
              │ DELIVERED │                   │
              └───────────┘                   │

  CLAIMED ── run 失败且未超上限 ──► PENDING（next_attempt_at_ms 退避）
  CLAIMED ── run 失败且超上限 ────► FAILED
  CLAIMED ── 用户 Stop ───────────► HELD
  PENDING/HELD ── 用户取消 ───────► CANCELLED
  FAILED ── 用户重试 ─────────────► PENDING（attempt_count 清零）
```

### 5.2 状态与展示

| 状态 | 含义 | 自动唤醒 | 队列展示 | 用户操作 |
|---|---|---:|---|---|
| `PENDING` | 等待投递，且已到重试时间 | 是 | 排队中 | 取消、编辑 |
| `CLAIMED` | 某个 run 正在投递，租约未过期 | 否 | 正在接入 Agent | 不可取消 |
| `DELIVERED` | 已进入工作记忆并 ACK | 否 | 不展示 | 无 |
| `HELD` | 用户 Stop 后暂停 | 否 | 已暂停 | 继续、取消、编辑 |
| `FAILED` | 重试耗尽或不可重试 | 否 | 投递失败 | 重试、取消 |
| `CANCELLED` | 用户取消 | 否 | 不展示 | 无 |

### 5.3 重试预算

默认值先落在 `CuteConfig`，不要求新增环境变量：

- `USER_MESSAGE` 最多 3 次投递尝试。
- `BACKGROUND_NOTIFICATION` 最多 5 次投递尝试。
- 退避序列：`3s / 10s / 30s`；超过序列长度后使用最后一档。
- 用户手动“重试”视为一次新的用户动作，`attempt_count` 清零，重新开始预算。

重试只针对可重试的 run 失败（如 Provider 短暂不可用、网络错误、模型超时）。
以下情况直接 `HELD` 或 `FAILED`，不自动重试：

- 用户主动 Stop
- 用户取消
- 输入为空或 payload 非法
- 明确的不可重试业务错误

## 6. 数据模型

### 6.1 新增列

迁移文件：`db/migrations/20261212_session_inbox_retry_state.sql`

同步：`Cute-agent-app/src/main/resources/db/schema.sql`

```sql
ALTER TABLE ai_agent_session_inbox
    ADD COLUMN attempt_count INT NOT NULL DEFAULT 0
        COMMENT '已尝试投递次数' AFTER lease_until_ms,
    ADD COLUMN next_attempt_at_ms BIGINT NULL
        COMMENT '下一次允许投递的 epoch ms；NULL 表示立即可投' AFTER attempt_count,
    ADD COLUMN last_attempt_at_ms BIGINT NULL
        COMMENT '最近一次 claim 的 epoch ms' AFTER next_attempt_at_ms,
    ADD COLUMN last_error_code VARCHAR(64) NULL
        COMMENT '最近一次失败错误码' AFTER last_attempt_at_ms,
    ADD COLUMN last_error_msg VARCHAR(512) NULL
        COMMENT '最近一次失败摘要' AFTER last_error_code;
```

索引调整：

```sql
ALTER TABLE ai_agent_session_inbox
    ADD KEY idx_session_inbox_retry (session_id, kind, state, next_attempt_at_ms, id, deleted);
```

不新增表；`ai_agent_session_inbox` 仍是唯一事实源。

### 6.2 领域对象

更新：

- `SessionInboxItem`
  - `attemptCount`
  - `nextAttemptAtMs`
  - `lastAttemptAtMs`
  - `lastErrorCode`
  - `lastErrorMsg`
  - `STATE_FAILED`
- `SessionInboxPO`
- `MyBatisSessionInboxPersistence`
- `ISessionInboxDao`
- `session_inbox_mapper.xml`

### 6.3 可投递判定

所有“是否可投递”的查询统一为：

```sql
state = 'PENDING'
AND (next_attempt_at_ms IS NULL OR next_attempt_at_ms <= #{nowMs})
```

过期 claim 的恢复统一为：

```sql
state = 'CLAIMED'
AND lease_until_ms < #{nowMs}
```

`CLAIMED` 未过期时，无论 `claimed_by_run_id` 是不是当前 run，都不算可投递。
这同时修正 `countDeliverableKindExceptRun` 与 `claimPending` 的判定不一致。

## 7. 后端改动

### 7.1 认领与 ACK

`MyBatisSessionInboxPersistence` / `session_inbox_mapper.xml`：

- `claimPending` 只选择 due 的 `PENDING` 或过期 `CLAIMED`。
- `markClaimed` 原子执行：
  - `state = 'CLAIMED'`
  - `claimed_by_run_id = runId`
  - `lease_until_ms = now + lease`
  - `attempt_count = attempt_count + 1`
  - `last_attempt_at_ms = now`
- `ackDelivered` 保持只接受 `CLAIMED + claimed_by_run_id = runId`，成功后将
  `next_attempt_at_ms`、错误字段清空。
- 新增 `releaseClaimsForRetry(sessionId, runId, itemIds, errorCode, errorMsg)`：
  - 未超上限：`PENDING`，写 `next_attempt_at_ms` 和错误摘要。
  - 已超上限：`FAILED`，写错误摘要，不再自动唤醒。
- 新增 `releaseClaimsForStop(sessionId, runId, itemIds)`：
  - `HELD`，清空 claim 和租约。
- 新增 `retryFailed(sessionId, itemId)`：
  - 仅允许 `FAILED -> PENDING`。
  - `attempt_count = 0`，清空错误和 `next_attempt_at_ms`。

### 7.2 收口

`DefaultRunSettlementService`：

- 不再无条件 `releaseClaims` 回 `PENDING`。
- 根据 run 终态选择：
  - `STOPPED`：`releaseClaimsForStop`
  - `FAILED` / `TIMEOUT`：`releaseClaimsForRetry`
  - `SUCCESS` 但仍有未消费 claim：按可重试失败处理，走同一预算
- `FAILED` 项不参与 `hasOutstanding`，避免后台任务收口被永久拖住。

`ReactTurnCloseSupport`：

- 成功路径仍然只在工作记忆持久化成功后 `ackDelivered`。
- 失败路径不再直接 `releaseAllClaims` 回 `PENDING`，而是把失败原因交给收口层，
  由收口层按统一策略决定 `PENDING` / `FAILED` / `HELD`。

### 7.3 唤醒

`BackgroundTaskWakeAdapter`：

- `onRunSettled` 只查询“当前是否还有 due 的 PENDING”，不再负责把 claim 无条件
  释放回 `PENDING`。
- `hasWakeablePending` 只认 due 的 `PENDING`：
  - 不认 `CLAIMED`
  - 不认 `FAILED`
  - 不认 `HELD`
- `scheduleWake` 增加会话级连续失败保护：
  - 同一会话连续唤醒失败达到阈值后，暂停自动唤醒并保留 `FAILED` 项。
  - 用户发送新消息或点击重试时解除暂停。

`BackgroundTaskAutoContinuationApplicationService`：

- `claimWakeInboxItems` 返回空时不再启动空 run。
- 启动前再次检查 item 是否 due；不 due 直接返回 false。

### 7.4 注入语义

`AgentRunInjectApplicationService`：

- Inbox 路径的返回语义改为：
  - `mode=queued`：已入队，等待 Agent 下一步处理。
  - `mode=delivered`：已在本次调用中确认 ACK。
- 不再把“offer 成功”直接返回成“已作为指导发送”。
- 如果当前有活跃 run，可以继续 `notifyInjected` 作为即时提示，但消息事实仍以
  Inbox 的 claim/ACK 为准。
- `inboxItemId`、`clientMessageId` 继续返回，供前端队列和乐观行关联。

### 7.5 队列投影

`ConversationSessionState.QueueItem` 增加：

- `attemptCount`
- `lastErrorCode`
- `lastErrorMsg`
- `canRetry`

`SessionProjectionService.queueItems`：

- 展示 `PENDING / CLAIMED / HELD / FAILED`。
- `FAILED` 项的 `canRetry=true`、`canCancel=true`。
- `listOutstandingUserMessages` 包含 `FAILED`，但 `hasOutstanding` 不包含
  `FAILED`。

## 8. 前端改动

### 8.1 当前轮占位文本

在 `useConversationStream` 内维护按 `requestId` 的提交快照：

```ts
type PendingSubmission = {
  requestId: string;
  text: string;
  createdAt: number;
};
```

- `sendMessage` 创建乐观 chat 时同时写入 `pendingSubmissionByRequestId`。
- 收到该 requestId 的终态、首个 canonical `userInput` 行或提交失败回滚时清理。
- `ChatView` 通过返回值或回调拿到 `pendingSubmissionText(requestId)`。

`ChatView`：

- `pendingRowTurn.query` 使用 `pendingSubmissionText(activeMainRequestId)`。
- `rowTranscriptTurns` 最后一轮 fallback 使用同一份提交快照。
- `fallbackUserText` 使用同一份提交快照。
- 不再用 `activeChat?.query` 作为新 run 的占位文本。

去重规则：

- 投影中出现同一 `requestId` / `turnId` 的 `userInput` 行后，占位行立即退场。
- 不允许按文本相等去重，避免用户连续发送同一句话时误删。

### 8.2 队列 UI

`SessionQueueBar`：

- 增加 `FAILED` 状态文案：“投递失败”。
- 汇总增加“失败 N 条”。
- `FAILED` 项显示错误摘要和“重试”按钮。
- 重试调用新的 Inbox retry API，成功后等待 `updateState` 移除/变更，不本地删除。

`ui/src/conversation/protocol/rows.ts`：

- `CONVERSATION_QUEUE_ITEM_STATES` 增加 `"FAILED"`。
- 解析 `attemptCount / lastErrorCode / lastErrorMsg / canRetry`。

`ui/src/services/sessionInbox.ts`：

- 增加 `retry(sessionId, itemId)`。

### 8.3 Toast 语义

- 入队成功：`已加入队列，Agent 将在下一步处理`
- 确认 ACK：`已送达 Agent`
- 失败：`消息投递失败，可在队列中重试`

## 9. 兼容与迁移

- 旧数据迁移后 `attempt_count=0`、`next_attempt_at_ms=NULL`，行为等同于立即可投。
- 现有 `PENDING` 项不需要回填；下一次 claim 时开始计数。
- 现有 `CLAIMED` 项继续按 lease 规则恢复；过期后 claim 会递增 attempt。
- `FAILED` 是新增队列状态。旧前端解析时会忽略未知状态，不会崩溃；新前端完整展示。
- 不升 `CONVERSATION_PROTOCOL_VERSION` 主版本；这是队列状态的增量字段。
- 后台通知和用户消息共用状态机，但使用不同的默认最大尝试次数。

## 10. 实施顺序

### Phase 0：先写失败用例

1. Inbox Mapper 测试：
   - claim 后 `attempt_count=1`
   - 失败释放后按退避回 `PENDING`
   - 超过上限进入 `FAILED`
   - `FAILED` 不再被 claim / 不再触发唤醒
2. 唤醒测试：
   - 模拟 LLM 在 drain 前连续失败，断言最多 3 轮 `user_inbox` run。
   - 断言第 4 次不再调度唤醒。
3. 前端测试：
   - 发送后投影未到，占位行文本必须是新提示词。
   - 投影到达后只有一条用户行，文本仍是新提示词。

### Phase 1：数据库与持久化

1. 加迁移和 `schema.sql`。
2. 更新 PO / DAO / mapper / `SessionInboxItem` / `SessionInboxPort`。
3. 统一 `claimPending`、`hasDeliverableKind`、`countDeliverableKindExceptRun`
   的 due / lease 判定。

### Phase 2：收口与唤醒

1. 实现 `releaseClaimsForRetry`、`releaseClaimsForStop`、`retryFailed`。
2. 改 `DefaultRunSettlementService` 按终态选择释放策略。
3. 改 `ReactTurnCloseSupport` 失败路径，不再直接回 `PENDING`。
4. 改 `BackgroundTaskWakeAdapter` 只认 due PENDING，并加会话级失败保护。
5. 改 `BackgroundTaskAutoContinuationApplicationService` 空 claim 不启动 run。

### Phase 3：注入与队列投影

1. 改 `AgentRunInjectApplicationService` 返回 `queued / delivered`。
2. 队列投影增加 `FAILED`、尝试次数和错误摘要。
3. 增加 retry API。

### Phase 4：前端

1. 增加 pending submission 快照，修占位行文本。
2. 队列 UI 增加失败态和重试。
3. 修改 toast 文案。

### Phase 5：文档与验收

1. 更新 `docs/architecture/background-wake-and-session-inbox.md` 的状态机和重试预算。
2. 更新 `docs/reference/database-schema.md`。
3. 更新 `docs/architecture/timeline-render-contract.md` 的 queue 状态。
4. 更新 `docs/architecture/frontend-architecture.md` 的乐观行来源。
5. 更新 `docs/reference/test-suite-map.md`。
6. 跑 `scripts/check-docs.ps1`。

## 11. 回归测试清单

### 后端

- `SessionInboxMapperWakeTest`
  - claim 递增 attempt
  - 未超上限按退避回 PENDING
  - 超上限进入 FAILED
  - FAILED 不参与可投递
  - 过期 claim 可恢复
- `SessionInboxMapperIntegrationTest`
  - 并发 claim 只有一个成功
  - ACK 后不再可投递
  - release 不覆盖 DELIVERED
- `SessionInboxWakeAdapterTest`
  - 失败 run 最多唤醒 N 次
  - FAILED 后不再 scheduleWake
  - STOPPED 后 HELD，不自动唤醒
- `BackgroundTaskAutoContinuationSettlementTest`
  - 空 claim 不启动 run
  - 后台通知仍可正常唤醒
- `ReactTurnCloseSupportTest`
  - 成功 ACK
  - 失败不直接回 PENDING

### 前端

- `pendingTurn` 单元测试：
  - 新 run 投影未到时使用提交快照文本
  - 投影到达后按 requestId 去重
  - 连续发送相同文本不会误删
- `SessionQueueBar` 测试：
  - FAILED 展示错误和重试按钮
  - 重试后等待服务端 state，不本地删除

### 真实 E2E

1. Agent 运行中插话，然后让模型在下一步前失败：
   - 最多 3 轮 `user_inbox` run
   - 队列出现“投递失败”
   - 不再自动开新 run
   - 点击重试后重新开始预算
2. Agent 正常运行中插话：
   - 一轮内被 drain
   - ACK 后队列消失
3. 用户 Stop：
   - 未消费消息进入 HELD
   - 不自动唤醒
   - 点击继续后恢复
4. 前台连续发送：
   - 新提示词立即显示，不闪上一轮
   - 投影到达后只有一条用户行

## 12. 验收标准

- 复现会话不再出现 26 轮 `user_inbox` 循环。
- 同一 Inbox 项在失败场景下最多尝试配置次数，之后进入 `FAILED`。
- `FAILED` 项不会触发自动唤醒；用户可重试或取消。
- 用户 Stop 后消息进入 `HELD`，不会自动开新 run。
- 正常投递仍然只 ACK 一次，队列项 ACK 后消失。
- 发送新提示词后，占位行从第一帧起就是本次输入，不再闪上一轮。
- 投影到达后用户行只出现一次，连续发送相同文本也不会误删。
- `scripts/check-docs.ps1`：`failures: 0`、`broken links: 0`、`broken code anchors: 0`。

## 13. 风险与边界

- 重试策略会影响后台通知唤醒；必须保留“后台任务完成仍能唤醒”的现有行为。
- `FAILED` 不能计入 `hasOutstanding`，否则后台任务收口可能被永久拖住。
- 不能把用户 Stop 的 `HELD` 再被收口释放成 `PENDING`。
- 不能按文本相等去重乐观行；必须按 `requestId` / `turnId`。
- 不改 Execution Ledger 业务事实，不新建队列表，不把队列做成 conversation row。
- 本轮不处理远程 workspace、文件同步、工具卡视觉等无关问题。

## 14. 实施记录（2026-12-12）

已完成：

- 数据库迁移 `db/migrations/20261212_session_inbox_retry_state.sql` 已在本地
  `ai-agent-station` 执行；`attempt_count`、`next_attempt_at_ms`、
  `last_attempt_at_ms`、`last_error_code`、`last_error_msg` 和
  `idx_session_inbox_retry` 均已确认存在。
- Inbox 状态机、收口策略、唤醒判定、队列投影、retry API、前端提交快照与
  队列失败态均已落地。
- 补充边界：用户对 `HELD` 点“继续”时，与 `FAILED` 重试一样清零尝试次数、
  清空旧退避和错误摘要，避免 Stop 时刚好用尽预算的消息永久卡在“排队中”。
- 前端占位轮判断抽到 `ui/src/components/ChatView/pendingTurn.ts`，并新增
  `pendingTurn.test.ts` 覆盖提交快照优先、同 requestId 退场、运行中同文本
  去重和续跑不新开占位轮。

验证：

- `SessionInboxMapperWakeTest`、`ReactTurnCloseSupportTest`、
  `SessionProjectionTest`、`SessionInboxQueueEditTest`、
  `SessionInboxWakeAdapterTest`、`SessionInboxInjectReliabilityTest`、
  `SessionInboxMapperIntegrationTest` 全部通过。
- 前端 4 个定向测试文件 53 个用例通过；`tsc -b` 通过。
- `scripts/check-docs.ps1`：`failures: 0`、`broken links: 0`、
  `broken code anchors: 0`。
- 后端已用新代码重启，`/actuator/health` 返回 200；历史风暴会话在重启后
  没有继续产生新的 `user_inbox` run。

尚未覆盖：

- 没有刻意构造真实模型持续失败来跑完整 E2E；重试上限、退避和 `FAILED`
  终态目前由 Mapper/唤醒层自动化测试保护。
- 真实浏览器里的“发送新提示词不闪上一轮”仍建议在正常使用中观察一次。
