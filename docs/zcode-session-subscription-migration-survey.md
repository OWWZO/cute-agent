# ZCode 式父子会话订阅迁移 — P0 勘察记录

> 任务书：`docs/plans/archive/2026-10/zcode-session-subscription-migration-plan.md`
> 日期：2026-10-16
> 状态：P0 完成。结论：**现有系统没有可查询的持久 session event 内容存储**，P1 必须新增 migration + DAO。

---

## 1. P0 必答七问

### Q1：当前 `event_seq` 是否只保存 high-water mark？

**是，只有高水位，没有事件内容。**

证据：

- `SessionEventClock`（`Reactor-agent-case/.../agent/stream/SessionEventClock.java`）：内存 `ConcurrentHashMap<String, AtomicLong>` 占号，`persist()` 只调 `IExecutionLedgerWriteRepository.bumpSessionEventSeq()`。
- `dialogue_session_ledger_mapper.xml:234`：`SET event_seq = GREATEST(IFNULL(event_seq, 0), #{eventSeq})`——纯粹的 max 合并，不回写任何帧内容。
- `ai_agent_dialogue_session.event_seq` 列注释：`会话内 SSE 高水位，delta 占号但不逐帧回写`（schema.sql:246）。
- MySQL 实测：库 `ai-agent-station` 无任何 `%event%` 表（只有 session/表 5 张）。

注意两个细节：

1. `SessionEventClock.persist` **不是**数据库原子递增——是「内存 AtomicLong 占号 + GREATEST 回写水位」。任务书 P1 禁止的 `localAtomicLong.incrementAndGet()` 正是当前实现；重启时靠 `loadWatermark` 从 session 表恢复起点，单实例下可用，多实例部署会互相覆盖（任务书 P1 的原子递增要求尚未满足，P1 需处理）。
2. `persistWatermark` 只对 `isDurable()` 帧调用（finished / result / tool / stream_settle / follow_idle），thought、reasoning、tool_call_delta 等增量帧占号但不回写水位。

### Q2：当前 replay buffer 是否进程重启即丢？

**是。**

- `AgentStreamProjection.replayBuffer` 是进程内 `ArrayDeque`，容量 512 帧（`REPLAY_BUFFER_SIZE`）。
- `replayAfter(lastEventSeq)` / `replayBufferedFrames()` 只读这个内存队列。
- 进程重启后投影整体消失，新 attach 走 `AgentRunFollowApplicationService.attachSession`：registry 无活投影 + `ActiveAgentRunRegistry` 无 run → `IDLE` → `follow_idle` 空包 → 前端转 `getRunReplay` 账本回放。

### Q3：是否已经有可按 `(session_id, event_seq)` 读取事件内容的表？

**没有。** 见 Q1/Q2。现有可查的是 Execution Ledger 的 run/tool_invocation 事实表（可按 requestId 重建终态），但不是按 session+seq 回放的帧事件表。

### Q4：父卡后台结算能否只靠 `getRunReplay` 从账本重建？

**能重建终态，但丢失时序/增量语义。**

证据链：

- `BackgroundSubAgentExecutor.persistLedgerSettlement` 在推送前已把后台终态写进账本：`ExecutionRecorder.finishToolInvocation(toolCallId=parentToolUseId, status, llmObservation=序列化的 data)`。
- `ConversationHistoryReplayService.queryRunReplay` → `ReplayFactBundle(run, llmInvocations, toolInvocations, artifacts)` → `ReplayProjector.projectHistoryFrames` → `toolInvocationProjectorRegistry.project(...)`，工具调用被投影成前端 `tool_result` 帧（含 toolCallId、status、observation）。
- 前端 `useSubAgentSession` / `useConversationStream.applyFollowIdleReplay` 已经在消费这条路径。

结论：账本已经满足「终态正确性」；缺的是 **服务端持久 session delta 帧**（带父 session 全局 eventSeq），用于在线订阅者的续传与断线 replay。这正是 ZCode `ConversationProjectionStore` 的 delta 通道，也是本迁移 P1 要补的东西。

### Q5：`AgentStreamProjection.complete()` 关闭的是 run 流、session 流，还是两者混在一起？

**两者混在一起，且 session 流被父 run 的 complete 连带关闭。**

证据：

- `complete()` → `detachRegistry()` → `SessionProjectionRegistry.unregister(sessionId, this, this::completeSessionObservers)` → `eventBus.completeSession(sessionId)`。
- `AgentSessionStreamHub.completeSession(sessionId)` 关闭该 sessionId 下 **所有** `Conn`（含独立 session 订阅连接）。即：一旦 run 投影 complete，整个 session 的 SSE 订阅全部断。
- 调用点：`GptQueryApplicationService.completeProjectionUnlessBackgroundRunning()`（dispatch 结束）、`AgentStreamProjection.sendRuntimeEvent` 中 `stream_settle` 帧、`AgentSessionPrinter.close()`、HITL resume 收口。
- registry 也按 sessionId 索引：unregister 后 `attachSession` 对父 session 返回 IDLE → follow_idle → 只能走账本冷回放（无法再收到后台增量）。

即任务书描述的默认语义：**run projection complete == session subscription close**。

### Q6：父流 `tool_result` 的唯一消费者有哪些？

后端无消费者（账本已在 `persistLedgerSettlement` 独立落库，父流 tool_result 只是广播帧）；前端 `useConversationStream.handleMessage` 是主要消费者：

- `patchChatByRequestId`（跨 requestId 帧分派）；
- `combineData` + `handleTaskData` 把 `tool_result` 合并进父卡（按 toolCallId 匹配 Agent 摘要卡）；
- `planRootResultLoading` settlement 分支收 loading；
- `stream_settle` → `finished=true` → 收流 + unbindLiveStream。

另有一个已删除生产消费的历史积木：`planBackgroundCardRefresh`（`5c7d2b4d` 引入、`66ad02b0` 移除生产消费），可作为全解耦 fallback，但任务书明确不得当作主路径。

### Q7：子流实时帧与终态 `getRunReplay` 是否仍然严格互斥？

**是，仍然严格互斥**（`useSubAgentSession.ts` 文件头注释 + 实现）：

- 先 `getSessionDetail(childSessionId)` 拿 run 状态；
- 运行中 run → `openLiveStream()`（`lastEventSeq=0` 起订，投影自带全量回放，晚订不丢帧）；
- 终态 run → 只拉 `getRunReplay`，**不建流**；
- 实时流一帧没拿到（follow_idle/断流）才退 `getRunReplay`（`loadReplayIfNoLiveFrames`，一次订阅只拉一次）。

迁移不得破坏该互斥（任务书 5.3/8 审查清单含此项）。

---

## 2. 当前代码路径 → 目标职责

| 当前代码路径 | 当前实际职责 | 目标职责（迁移后） |
|---|---|---|
| `AgentSessionStreamController.stream()` | 单一 session 端点，run 观察与子会话详情共用，无 scope 概念 | 增加 `scope=run` / `scope=session` 区分（P2） |
| `AgentSessionStreamHub.open()` | 建 Conn、心跳、按 sessionId 广播；`completeSession` 全关 | run 流与会话订阅生命周期分离；session 订阅不因 run complete 关闭 |
| `AgentStreamProjection` | 同时充当 run 投影与会话事件源；complete 即关 session 总线 | 仅代表 run；后台 delta 由独立 session event 通道投递 |
| `SessionEventClock` | 内存 AtomicLong 占号 + GREATEST 回写水位 | P1 换成 DB 原子递增的 session event seq 分配 |
| `AgentSessionEventBus` / Hub | 内存 pub/sub，重启即丢 | 继续做在线推送优化；正确性移到持久 event store |
| `SessionProjectionRegistry` | session → 活投影索引 | 保留（运行中 follow attach） |
| `BackgroundSubAgentExecutor.emitBackgroundSettlement` | 只走父 printer 发 `tool_result` + `stream_settle` | P3：账本→持久 session delta→在线推送→兼容帧四步 |
| `GptQueryApplicationService.completeProjectionUnlessBackgroundRunning` | 后台在飞则 defer projection complete（传输层挂起） | 新模式下 root result 即 complete；flag 保留灰度 |
| `useConversationStream` | 父 run 展示 + 后台父卡刷新 + follow 重连 + follow_idle 账本回放，一体的单流 | P4：拆出 `useSessionSubscription`（session scope 订阅 + delta reducer） |
| `useSubAgentSession` | 子会话详情订阅（互斥数据源） | 不变 |

---

## 3. 当前 eventSeq 能力（P1 设计输入）

- 分配：`SessionEventClock`（内存 AtomicLong，session 级，重启从 `ai_agent_dialogue_session.event_seq` 恢复）。
- 回写：`bumpSessionEventSeq` GREATEST 合并，仅 durable 帧触发。
- 投递：`AgentSessionEventBus.publish(sessionId, frame)` → Hub 按 sessionId 广播；Conn 内 `lastSeq` 去重。
- 续传：`lastEventSeq` / `Last-Event-ID`；投影内存 buffer 回放；无投影则 follow_idle + 账本回放。
- 缺口：**无帧内容持久化、无按 (session, seq) 查询能力、无 snapshot 端点、seq 分配非 DB 原子**。

## 4. 需要新增的持久化能力（P1 范围确认）

1. `db/migrations/20261017_agent_session_event.sql`（暂名）：`ai_agent_session_event` 表，字段按任务书 §5 P1（id, session_id, event_seq, event_type, request_id, run_id, task_id, parent_tool_use_id, child_session_id, payload_json, created_at），约束 `UNIQUE(session_id, event_seq)` + 两个索引。
2. DB 原子 seq 分配：`UPDATE ai_agent_dialogue_session SET event_seq = LAST_INSERT_ID(event_seq + 1) WHERE session_id = ?` 或等价 upsert-then-select；替换 `SessionEventClock` 内存占号（保留内存缓存读路径）。
3. DAO/mapper：`append`（幂等，冲突忽略）、`queryAfter(sessionId, eventSeq, limit)`、`queryLatest(sessionId)`。
4. session snapshot 读路径：以账本 + tool_invocation + session event 聚合（P5 实现，P1 只留数据层）。

## 5. 旧客户端依赖清单（兼容基准）

迁移期间必须保持消费者：

- `stream_settle` 帧（`packageType=stream_settle`，`reason=background_idle`）→ 前端 `finished` 收流；
- 父流 `tool_result`（`run_in_background=true`、`isFinal=true`、`toolCallId=parentToolUseId`）→ 父卡合并；
- root result 帧 `finish=true` → `planRootResultLoading` settle；
- `follow_idle` / `follow_pending` / `heartbeat` 控制包 → 前端空流回放与退避重连；
- `Last-Event-ID` header 与 `lastEventSeq` 查询参数；
- 子会话 `useSubAgentSession` 的「history 先行 / 互斥数据源」行为；
- `TaskStop` / `SendMessage` / `TaskOutput` 对后台任务的现有多后端语义不变。

## 6. 测试基线（已执行，结果全绿）

执行命令与结果（2026-10-16，HEAD=eaa4835a）：

```bash
# 后端编译 —— exit 0，通过
mvn -q -pl Reactor-agent-app -am -DskipTests compile

# 后端定向测试（SSE/流/子会话相关 5 个类）—— 33 tests, 0 failures, 0 errors, BUILD SUCCESS
mvn -pl Reactor-agent-app -am \
  -DskipTests=false \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtest='AgentSessionStreamHubTest,SessionEventClockTest,BackgroundStreamSettleTest,AgentSessionPrinterSubAgentFinishTest,SubAgentSessionPortAdapterTest' test
# AgentSessionStreamHubTest: 3 tests；其余四类合计 30 tests

# 前端类型检查 —— exit 0（注意：须用 ./node_modules/.bin/tsc -b 壳脚本入口，
# 用 node 直接跑 .bin/tsc 会因 sh 语法的 wrapper 报 SyntaxError）
cd ui && ./node_modules/.bin/tsc -b

# 前端单测 —— exit 0，55 files / 505 tests 全过
cd ui && ./node_modules/.bin/vitest run src/components/ChatView src/components/Dialogue src/utils
```

基线快照：后端 33 tests / 前端 505 tests 全绿；既有 UI 单测失败项（GeneralInput / WorkspaceMRag utils）不在本次跑测目录内，未涉及。eslint 基线本次未跑（P0 无生产代码改动，P4 改动时再按任务书比较）。

## 7. P0 出口结论

1. **没有** durable event store → P1 按 §4 新增 migration + DAO，不修改 `schema.sql` 作为唯一实现，迁移手工执行到本地库 `ai-agent-station` 并记录。
2. eventSeq 分配当前是内存 AtomicLong + GREATEST 回写 → P1 必须换成 DB 原子递增（任务书 §5 P1 明文禁止）。
3. 旧客户端兼容方式：保留 `stream_settle` 与父流 `tool_result` 广播作为兼容桥（灰度高优先级发送，新客户端可忽略），通过 `autobots.autoagent.session-subscription.enabled` 开关分流，不猜 UA。
4. 本阶段未改动任何生产行为。
