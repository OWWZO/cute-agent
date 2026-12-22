# 后台异步子 Agent 结果自动回传与主 Agent 自动续跑 · 计划书

> 2026-12-22 王确认免验收，直接归档。

> 日期：2026-11-03 ｜ 状态：**已实施（可靠版 + IM 终答直推）**
> 上游提案：`openspec/changes/async-subagent-result-auto-continuation/`（2026-10-16，未落地）
> 参照实现：ZCode `apps/zcode-cli/packages/core`（已核实源码）
> 本文档取代上游提案中与当前代码不一致的部分；评审通过后再同步 openspec 与 tasks。
>
> **v2（2026-11-02）**：改为 ZCode 式通知持久化；废除 `TaskOutput`；加入 500ms 窗口、收口复查、
> `stopped` 不唤醒、`notified` 收口后落库。
> **v3（2026-11-03）**：IM 推送改为「终答直推」，取消常驻观察者 / 投递表 / 渠道水位；
> 补齐 UI 标识、失败通知、LTM 过滤、`persistTurn` 返回值、唤醒轮 basePrompt 等已验证事实。

---

## 1. 背景与问题

### 1.1 现状是「拉」不是「推」

后台子 Agent（`Agent` 工具 `run_in_background=true`）完成后，当前只做四件事：

1. `RuntimeBackgroundTaskRegistry` 更新任务终态（内存 + `ai_agent_background_task`）；
2. `BackgroundSubAgentExecutor.persistLedgerSettlement` 写父账本 `tool_invocation` 终态；
3. `BackgroundSubAgentExecutor.emitBackgroundSettlement` 向父 SSE 推 `tool_result(isFinal)`；
4. 父回合已关闭且后台空闲时推 `stream_settle` 关流。

**主 Agent 的 LLM 上下文完全不知道子 Agent 已完成。** 它唯一的结果来源是主动调用 `TaskOutput` 拉取。模型没想起来调用，结果就永远躺在 registry/DB 里。

主 Agent 那一轮 run 结束时，`ActiveAgentRunRegistry` 已释放、`AgentStreamProjection` 已收口，**服务端没有任何路径再开新一轮**。

### 1.2 用户诉求与已确认决策

- 子 Agent 任务一旦完成，**主动把结果注入主 Agent 上下文**；
- 如果主 Agent 的 run 已经结束，**自动重新唤起一轮新的 run**；
- 参考 ZCode 的异步派发子 Agent 思路。

| 决策 | 选择 |
|---|---|
| 通知可见性 | 仅模型可见（model-only），用户只看卡片 + 助手回复 |
| 通知存储 | **可靠版**：随工作记忆持久化，`visibility=MODEL_ONLY` |
| 崩溃恢复 | 持久化 + `notified` 列兜底（补投只处理小窗口） |
| 唤醒时机 | 总是立即唤醒（即使用户不在页面） |
| 合并窗口 | C 态唤醒前 **500ms** 防抖 |
| 防失控上限 | **不加**，用户可随时停止 |
| 唤醒轮配置 | 跟随会话的 model / thinking / deepThink |
| 唤醒轮 UI | 显示轻量「后台任务已完成」系统条，不渲染用户气泡 |
| 提示词 | `PlanSolvePrompt` 与 ReAct 主链提示都补“结果自动回传、不要轮询” |
| `TaskOutput` | **废除工具**，结果只走推送；旧历史不主动过滤，列为实测项 |
| IM 渠道 | 也自动唤醒；**终答直推**，不使用投影/观察者 |
| IM 失败通知 | 失败推「任务失败：原因」；用户主动停止不推 |
| Feature flag | `auto-continuation` 默认开；IM 直推独立开关 `channel.terminal-push` 默认开 |

### 1.3 已有基础设施（不要重造）

| 能力 | 现成资产 | 位置 |
|---|---|---|
| 会话级单 run 仲裁 | `ActiveAgentRunRegistry.begin` / `findBySessionId` / `end` | `domain/.../runtime/cancel/ActiveAgentRunRegistry.java` |
| 运行中注入消息 | `pendingInjects` + `BaseAgent.drainPendingInjectsIntoMemory` | `ActiveAgentRunRegistry` / `BaseAgent.java:267,297` |
| 外部事件开新 run 模板 | `AskUserResumeApplicationService.resume` | `case/.../askuser/AskUserResumeApplicationService.java:67-162` |
| 延迟启动（等观察者） | `AgentRunLaunchGate.defer / launchBySession` | `case/.../run/AgentRunLaunchGate.java` |
| 会话 SSE 广播 | `AgentSessionEventBus.publish` + `AgentSessionStreamHub` | case / trigger |
| 多投影并存 | `SessionProjectionRegistry`（`CopyOnWriteArrayList`） | `case/.../stream/SessionProjectionRegistry.java` |
| 会话偏好（model/thinking） | `ai_agent_dialogue_session` 四列 | `DialogueSession` |
| 工作记忆持久化 | `SessionWorkingMemoryService.persistTurn` + `WorkingMemoryProjector` | domain / infrastructure |
| 工作记忆可见性列 | `ai_agent_working_memory_message.visibility`（当前固定 `ALL`） | schema.sql:672 |
| 后台任务持久化 | `TasklistPersistencePort` + `ai_agent_background_task` | domain / infrastructure |
| IM 出站能力 | `ChannelAdapter` / `ChannelArtifactResolver` / `ChannelAttachmentFormatter` | domain / case |
| 启动对账 | `BackgroundRunReconciler` | `domain/.../ledger/reconcile/BackgroundRunReconciler.java` |

---

## 2. 目标与非目标

### 2.1 目标

| # | 目标 | 验收 |
|---|---|---|
| P1 | 主 Agent 一轮结束后子 Agent 完成 → 自动开新一轮，用户零操作收到第二条回复 | 手工冒烟 + 集成测试 |
| P2 | 主 Agent 仍在跑时子 Agent 完成 → 下一步模型请求前注入，同一轮收尾包含结果 | A 态集成测试 |
| P3 | 通知持久化在 work memory，崩溃/重启后仍能被模型看到 | 重启测试 |
| P4 | 用户只看到后台任务卡片和助手回复，看不到通知原文 | 前端断言 + 截图 |
| P5 | 多个子 Agent 相继完成合并成一条通知、尽量只开一轮（500ms 窗口） | 批量 drain 测试 |
| P6 | HITL 挂起期间不唤醒，resume 轮第一步捎带 | B 态集成测试 |
| P7 | 用户 `/stop` 导致的子 Agent 停止不触发自动唤醒 | stopped 测试 |
| P8 | `TaskOutput` 工具彻底移除，模型无法主动查询 | 工具列表断言 |
| P9 | IM 渠道的每一轮成功终答直接推送；失败推简短原因；停止不推 | 渠道集成测试 |
| P10 | 唤醒轮在 Web 端有「后台任务已完成」标识，且不渲染用户气泡 | UI 测试 |

### 2.2 非目标

- 不改前台同步子 Agent 的行为（`run_in_background=false` 仍等 `Agent` 工具返回）。
- 不做定时补偿扫描。
- 不把通知原文写进用户可见 transcript / 前端时间线。
- 不把通知写进 ledger（它只进 working memory 投影）。
- 不做跨进程通知传递（多实例部署仍按单实例语义）。
- 不引入新的运行账本或事件表。
- 不做 branch generation 陈旧过滤。
- 不重建 IM 出站为常驻观察者；不引入渠道投递表 / 已推送水位。

---

## 3. ZCode 机制（已核实，作为设计依据）

### 3.1 通知生产

- 子 Agent 终态 → `formatLocalAgentTaskNotification` 生成 XML：
  `<task-notification>` 内含 `task-id` / `tool-use-id` / `status` / `summary` / `result` / `error` / `usage`。
- 通知持久化为 synthetic user message：`visibility: model-only`、`source: background_task`，UI 不展示原文。
- `notified` claim 防止重复入队。

### 3.2 忙时 / 闲时

- **忙**（主 Agent run 存活）：通知在下一个 model step 前 drain，作为 steering 注入，不打断当前模型请求和正在跑的工具。
- **闲**（run 已结束）：drain 到通知后开新 turn；通知在开 turn 之前已经进入同一个 `messageHistory`。
- 并发：drain 不可重入 + `beginActiveTurn` 仲裁。

### 3.3 批量合并

- 一次 drain 把队列里当前所有 `task-notification` 取出；
- 文本用空行拼接成**一条** synthetic user message，只开一个 model turn。

### 3.4 与本项目的差异

| 维度 | ZCode | 本项目 | 影响 |
|---|---|---|---|
| 运行时 | 常驻 `AgentRuntime` | 每轮一个 `AgentStreamProjection`，前端按 requestId 分派帧 | 唤醒轮是新 requestId，Web 前端必须靠 `run_wake` 接住 |
| 工作记忆 | 常驻 messageHistory | `ai_agent_working_memory_*` 投影 + 每轮 hydrate | 通知随投影持久化，hydrate 恢复 modelOnly |
| 会话订阅 | 物理连接多路复用 | run 级 SSE | 有唤醒时延迟 `stream_settle` |
| IM 出站 | 无对应概念 | 主链路统一出帧点 `AgentSessionPrinter` | 终答直推，不需要投影/观察者 |

---

## 4. 方案总览（可靠版 + 终答直推）

### 4.1 分层职责

```
domain（通知生产 + 持久化注入）
  RuntimeBackgroundTask.notified / notificationClaimed
  TaskNotification + SessionNotificationHub + BackgroundTaskNotificationFormatter
  BackgroundSubAgentExecutor.notifyCompletion()
  Message.modelOnly
  WorkingMemoryProjector：visibility=MODEL_ONLY / message_kind=background_notification
  BaseAgent step 边界 drain → 注入 model-only USER 消息 → 随工作记忆落库
  ReactTurnCloseSupport：成功收口后 markNotified
  LtmTurnSyncSupport / SessionSearchService：过滤 modelOnly
        │
        ▼ BackgroundTaskWakePort（domain 端口）
case（判活 + 500ms 唤醒 + IM 直推）
  BackgroundTaskWakeAdapter（A/B/C 三态 + debounce）
  BackgroundTaskAutoContinuationApplicationService（仿 AskUserResume）
  run_wake / run_wake_failed 会话控制帧
  ChannelTerminalPushService（新）：成功/失败终答直推 IM
        │
        ▼ AgentSessionEventBus / ChannelAdapter
trigger / ui（接住新 run）
  Web：收到 run_wake 创建占位 chat 并订阅新 requestId
  IM：终答产生时直接推送，不经过投影
```

### 4.2 四条时序

**A 态（主 Agent run 存活，steer）**

```
子 Agent 完成
  → claim / format / hub.offer
  → wakePort 判活：ActiveRun 存在且 !isTurnClosed() → 不派发
  → emitBackgroundSettlement 照常推 tool_result（不 settle）
  → 主 Agent 下一步 step 边界 drain → 注入 model-only USER 消息
  → 下一次 provider 请求看到结果 → 同一轮收尾
  → 成功收口：working memory 落库（含通知）→ markNotified
```

**B 态（HITL 挂起）**

```
子 Agent 完成
  → claim / format / hub.offer
  → 判活：hasOpenQuestion / hasOpenApproval / hasOpenBySessionId → 不派发
  → emitBackgroundSettlement 照常推 tool_result（不 settle）
  → 用户回答 / 批准 → resume continuation run 第一步 drain 捎带注入
  → 成功收口：working memory 落库 → markNotified
```

**C 态（主 Agent 已结束，唤醒）**

```
子 Agent 完成
  → claim / format / hub.offer
  → 判活：无活跃 run、无未决 HITL → 进入 500ms 合并窗口
  → 窗口到期后重新判活；仍空闲 → dispatchWake
      begin（session 级仲裁）→ 新建 AgentStreamProjection
      → launchGate.defer → 发 run_wake 控制帧 → 异步 dispatch
  → notifyCompletion 返回 true，emitBackgroundSettlement 不 settle
  → Web 前端收到 run_wake：建占位 chat + 订阅新 requestId
  → 唤醒轮第一步 drain 注入通知 → 生成第二条回复
  → 收口：working memory 落库 → markNotified
  → IM：终答产生时由 ChannelTerminalPushService 直接推送
```

**IM 终答直推（与 A/B/C 无关，所有轮次都适用）**

```
任一轮 run 产生主 Agent 终答
  → AgentSessionPrinter 的 result && !nestedSubAgent 分支
  → ChannelTerminalPushService.pushSuccess(sessionId, requestId, text)
  → 查 session.binding_id + chat_type + target_id
  → 取该 binding 的 ChannelAdapter → pushText
  → 附件复用 ChannelArtifactResolver.resolve(requestId)

失败路径（无 result 帧）
  → AgentExecuteStrategy.finishTerminal 的 failure != null && !isRunCancelled()
  → ChannelTerminalPushService.pushFailure(sessionId, requestId, reason)
  → "任务失败：<原因>"

用户主动停止
  → isRunCancelled() == true → 不推送
```

---

## 5. 详细设计

### 5.1 通知模型与 claim

**`RuntimeBackgroundTask` 新增两个字段**

```java
/** 进程内通知权：完成路径入队去重。 */
@ToString.Exclude
@JSONField(serialize = false)
private AtomicBoolean notificationClaimed;

/** 跨重启通知权：true 表示通知已成功随工作记忆持久化。 */
private Boolean notified;
```

- `notificationClaimed` 只用于“同一个任务不要重复入队”；
- `notified` 只用于“补投时跳过已经成功持久化的通知”；
- 两者语义不同，不能合并。

**新增 `RuntimeBackgroundTaskRegistry` 方法**

```java
public boolean claimNotification(String taskId);      // 内存 CAS，仅终态任务可 claim
public void markNotified(Collection<String> taskIds); // 工作记忆落库成功后调用，写 notified=true + persist
```

**`notified` 的落库时机**

- 完成路径 claim 成功时：**不写 DB**；
- `BaseAgent` drain 注入成功时：**不写 DB**；
- run **成功收口、工作记忆已持久化之后**：`ReactTurnCloseSupport` 调 `markNotified(taskIds)`，此时才写 `notified=1`；
- run 失败/取消：不 mark，`notified` 保持 0，下一轮补投；
- 语义是 **at-least-once**：可能重复一次，但不会丢。

**`TaskOutput` 废除后的 claim 路径**

- 只剩完成路径一个 claim 入口；
- `notificationClaimed` 不参与补投判断，补投只看 `notified`。

### 5.2 通知值对象与队列

**`TaskNotification`（新，`domain/.../runtime/tasklist/`）**

字段：`taskId / agentId / childSessionId / agentType / description / status / result / errorMsg / totalToolUseCount / totalDurationMs / parentToolUseId / createdAt`。

**`SessionNotificationHub`（新，同包）**

```java
public final class SessionNotificationHub {
    private static final ConcurrentHashMap<String, ConcurrentLinkedQueue<TaskNotification>> BY_SESSION;
    public static void offer(String sessionId, TaskNotification notification);
    public static List<TaskNotification> drain(String sessionId);
    public static boolean hasPending(String sessionId);
    public static void evict(String sessionId);
    public static void clearAll(); // 测试
}
```

- key 规则复用 `SessionBackgroundTaskHub.keyFor(sessionId, requestId)`；
- 跨 run 存活；进程内 FIFO；丢失的待投递通知由 `notified=0` 补投。

**`BackgroundTaskNotificationFormatter`（新，同包）**

- XML 形状对齐 ZCode；`escapeXml` 五字符；120,000 字符截断 + `[truncated]`；
- failed 时 summary 追加 error 原因；`formatBatch(List)` 用两个换行拼接。

### 5.3 注入与工作记忆持久化（可靠版核心）

**`Message` 新增 `Boolean modelOnly`**

- 静态工厂 `Message.modelOnlyUserMessage(String content)`；
- 不新增 role，仍用 USER。

**`BaseAgent` 新增 `drainBackgroundTaskNotificationsIntoMemory()`**

- 调用点：`BaseAgent.run()` 的 while 循环内，`drainPendingInjectsIntoMemory()` 之后、`step()` 之前；
- 每次 step 都执行；
- 逻辑：
  1. `SessionNotificationHub.drain(sessionKey)` 得到队列批次；
  2. **仅首次**（run 级局部布尔）从 `context.requireBackgroundTasks().listAll()` 筛「终态 + `notified != true` + 不在队列批次」的任务，claim 后格式化，作为补投批次；
  3. 两批合并、按 taskId 去重；
  4. 多条通知合并成一条 USER 消息，外层加 `<system-reminder>` 说明“这不是用户输入，是后台任务完成通知”；
  5. `updateMemory(USER, text, null, modelOnly=true)`；
  6. 把本批 taskId 写入 `context.control().addConsumedBackgroundNotifications(taskIds)`；
  7. `log.info` 记录 drain 条数。
- `context == null` 或 sessionKey 为空时跳过。

**`RunControl` 新增“本轮已消费通知”集合**

```java
private final Set<String> consumedBackgroundNotificationTaskIds = ConcurrentHashMap.newKeySet();
public void addConsumedBackgroundNotifications(Collection<String> taskIds);
public Set<String> drainConsumedBackgroundNotifications();
```

**`ReactTurnCloseSupport.closeSuccessfulTurn` 收口时 mark**

在 `persistWorkingMemory(...)` **成功之后**：

```java
Set<String> taskIds = agentContext.control().drainConsumedBackgroundNotifications();
if (!taskIds.isEmpty()) {
    agentContext.requireBackgroundTasks().markNotified(taskIds);
}
```

**`SessionWorkingMemoryService.persistTurn` 改为返回成功标志**

- 现状：实现内部吞异常只 `log.warn`，调用方无法知道是否真的落库；
- 改为返回 `boolean`（成功 true / 失败 false）；
- `ReactTurnCloseSupport` 只在返回 true 时 mark；
- 其余调用方（三个 yield 服务、`SubAgentRunner`）可以忽略返回值。

**工作记忆投影：复用现有 `visibility` 列**

`ai_agent_working_memory_message.visibility` 已存在，`selectByTurnIds` 是 `SELECT *`，无需 DDL：

- `WorkingMemoryProjector.project`：
  - `visibility = modelOnly ? "MODEL_ONLY" : "ALL"`；
  - `resolveMessageKind`：`modelOnly == true` → `background_notification`。
- `WorkingMemoryProjector.hydrate`：
  - 构建 `Message` 后，若 `visibility == "MODEL_ONLY"`，`message.setModelOnly(true)`。
- 前端不读 working memory，通知不会出现在用户时间线。

**`exportWorkingMemoryDelta` 不过滤 modelOnly**

- 通知必须随本轮 delta 落库；
- 后续每轮 hydrate 都会带回历史通知（ZCode 也是这个行为）；
- token 成本由现有 compact 兜底。

**LTM / 检索过滤（新增，必须）**

已验证：`LtmTurnSyncSupport` 直接读整个 `BaseAgent.memory`；review/flush 消费快照；`SessionSearchService` 直接查 working memory 表。现有代码没有 modelOnly 过滤。需要补：

- `LtmTurnSyncSupport.syncSuccessfulTurn`：在 `toMaps` 前过滤 `modelOnly` 消息；
- `SessionContextCompactionServiceImpl.applyLtmPreCompactHooks`：传给 `MemoryFlushService` 的快照过滤 `modelOnly`；
- `WorkingMemorySessionSearchService`：查询条件加 `visibility != 'MODEL_ONLY'`（或等价过滤）；
- 过滤后 long-term memory / 检索不会采集通知原文。

### 5.4 三态判活与 500ms 合并窗口

**`BackgroundTaskWakePort`（新，`domain/.../adapter/port/`）**

```java
public interface BackgroundTaskWakePort {
    /** @return true 表示已接管续跑（调用方不要发 stream_settle） */
    boolean onBackgroundTaskCompleted(BackgroundTaskCompletionEvent event);

    /** run 收口后复查：还有未投递通知且当前空闲时，补一次判活。 */
    void onRunSettled(String sessionId);
}
```

**`BackgroundTaskCompletionEvent`（新）**

`sessionId / requestId / taskId / agentId / childSessionId / status / summary`。

**`CuteRuntimeDependencies` 新增可选 port**

- 字段 `BackgroundTaskWakePort backgroundTaskWakePort`；
- `getOptionalBackgroundTaskWakePort()`；
- app 层 `CuteRuntimeAutoConfiguration` 用 `ObjectProvider` 装配，缺失时降级（仅 SSE，无自动回传）。

**`BackgroundTaskWakeAdapter`（新，`case/.../run/`）**

判活顺序：

1. flag 关 → false。
2. `STOPPED` 状态 → false（用户主动停止，不唤醒；完成路径也不会为 stopped 入队）。
3. `ActiveAgentRunRegistry.findBySessionId(sessionId)` 存在：
   - `AgentContext == null` → false（run 尚未绑定上下文，等下一步 drain）；
   - `!ctx.isTurnClosed()` → false（A 态，steer）；
   - `isTurnClosed()` → false（run 正在收尾；由 `onRunSettled` 复查）。
4. `SessionYieldGate.hasOpenYield(sessionId)` → false（B 态）。
5. 进入 500ms 合并窗口（按 session debounce）：
   - 取消该 session 已有的待唤醒任务；
   - 调度 500ms 后 `dispatchIfStillIdle(sessionId)`；
   - 返回 true（表示“已接管，不要 settle”）。
6. `dispatchIfStillIdle` 再跑一次 1-4 判定；仍为 C 态时调用 `dispatchWake`。

**`SessionYieldGate`（新，`case/.../run/`）**

- `hasOpenQuestion`：`AskUserQuestionApplicationService.hasOpenQuestion`
- `hasOpenApproval`：`PlanApprovalApplicationService.hasOpenApproval`
- desktop control：`IDesktopControlRepository.hasOpenBySessionId(sessionId)`（**必须用布尔方法**；`listOpenBySessionId` 的 SQL 把 COMPLETED 也算进来了）
- 任一为真即挂起。

**run 收口复查**

- 落点：本轮 ActiveRun 已 `end` 之后的收口方法：
  - `GptQueryApplicationService` 的 `completeProjectionUnlessBackgroundRunning` / `endRunUnlessBackground` 之后；
  - `AskUserResumeApplicationService.dispatchContinuation` 的 finally 末尾；
  - `PlanApprovalResume` / `DesktopControlResume` 同构收口。
- 逻辑：`backgroundTaskWakePort.onRunSettled(sessionId)` → `SessionNotificationHub.hasPending(sessionId)` 为真且当前空闲 → 走 500ms 窗口。
- 解决：A 态判活后主 Agent 恰好进入终答，通知没赶上 step 边界；run 收口时复查能接上下一轮。

**顺序不变量（必须守住）**

`onRunSettled` 必须在 `ActiveAgentRunRegistry.end` **之后**调用。如果在 end 之前调用，判活会看到“run 还活着”而返回 false；run 真正结束后又没有任何复查点，通知会滞留到下一次用户交互。落点统一在 `completeProjectionUnlessBackgroundRunning` / `endRunUnlessBackground` 之后。

**并发兜底**

- 成功、失败、停止、HITL resume 多条收口路径都可能调用 `onRunSettled`；
- 500ms 窗口按 session debounce，重复调用只保留最后一次调度；
- 窗口到期再判活 + `begin` 仲裁，最多开一个 run；
- 队列为空时直接返回，不做任何动作。

### 5.5 唤醒轮派发

**`BackgroundTaskAutoContinuationApplicationService`（新，`case/.../run/`）**

逐句仿 `AskUserResumeApplicationService.resume`：

1. `DialogueSession session = executionLedgerReadRepository.querySessionEntity(sessionId)`；
   - 不存在 → 记日志，返回 false；
   - 子会话（`sessionKind=subagent`）→ 拒绝。
2. 构建 `AgentExecutionCommand`：
   - `requestId = newRequestId()`（UUID）
   - `sessionId`
   - `userId = session.getUserId()`
   - `query = ""`（`BaseAgent.run` 不会添加空用户消息）
   - `model / thinking / thinkingEffort` 从 session 四列取
   - `agentType = deepThink ? PLAN_SOLVE : REACT`
   - `basePrompt`：非 PlanSolve 时取 `cuteConfig.getCuteBasePrompt()`；PlanSolve 时为 `""`（对齐 `AgentExecutionCommandMapper` 的普通轮语义）
   - `outputStyle`：**不设置**。`dataAgent` 轮的工具池里没有 `AgentDispatchTool`，不会产生后台子 Agent，因此不存在续跑 dataAgent 轮的场景
   - `isStream = true`
   - `triggerSource = "background_task"`（新增字段，仅观测用）
3. `activeAgentRunRegistry.begin(requestId, sessionId, userId)`
   - 抛 `AgentConcurrentRunException` → 返回 false。
4. `AgentStreamProjection projectingStream = new AgentStreamProjection(null, request, handlerMap, eventBus, eventClock).bindRegistry(sessionProjectionRegistry)`
5. 发 `run_wake` 控制帧（见 §5.6）。
6. `agentRunLaunchGate.defer(requestId, sessionId, () -> AgentExecutorSupport.execute(dispatchExecutor, "backgroundTaskWake", requestId, () -> dispatch(...)))`
7. `dispatch` 内：`agentDispatchService.dispatch(request, projectingStream)` → `GptQueryApplicationService.completeProjectionUnlessBackgroundRunning(...)`。
8. 失败：`projectingStream.completeWithError` + `endRunUnlessBackground` + `agentSessionEventBus.publish(run_wake_failed)`，返回 false。

**为什么不用 `submitSessionQuery`**

- 要求非空 query，依赖 `UserRequestContext.currentUserId()`（后台线程没有）；
- 会做交互鉴权，HITL 挂起时直接拒绝。

### 5.6 流生命周期与 Web 前端

**问题**

前端按 requestId 分派帧：`frameRequestId !== requestId` → `patchChatByRequestId` → 找不到该 chat 直接 return。唤醒轮是新 requestId，现有逻辑会丢弃所有帧。

**后端：`run_wake` 控制帧**

- 在 `dispatchWake` 中、`launchGate.defer` 之后发送；
- 帧形状：

```java
AgentSessionStreamFrame.builder()
    .reqId(requestId)
    .packageType("run_wake")
    .resultMap(Map.of(
        "requestId", requestId,
        "sessionId", sessionId,
        "triggerSource", "background_task",
        "taskId", event.taskId()))
    .build();
```

- 通过 `AgentSessionEventBus.publish(sessionId, frame)` 发给当前 session 的所有在线连接；
- 不参与 eventSeq（控制帧，不推进会话水位）。

**关键时序约束**

- 有唤醒接管时，`emitBackgroundSettlement` **不发 `stream_settle`**；
- 否则前端先收到 `stream_settle` → `unbindLiveStream` → 收不到 `run_wake`；
- 500ms 窗口期间同样不 settle；
- 唤醒轮收口时由 `completeProjectionUnlessBackgroundRunning` 按现有语义关流。

**前端改动（`ui/src/components/ChatView/useConversationStream.ts`）**

1. `SESSION_CONTROL_PACKAGES` 增加 `"run_wake"` 与 `"run_wake_failed"`。
2. 主对话 `handleMessage` 处理 `run_wake`：
   - 若当前已有该 requestId 的 chat，忽略（幂等）；
   - 否则用 `createRunningChat({ message: "", files: [] }, sessionId, requestId, deepThink)` 建占位 chat；
   - 新增 `backgroundWake: true` 标记；
   - `bindForegroundStream` + `saveActiveRun`；
   - 用 `querySSE` 订阅 session stream（复用 `sendMessage` 的订阅段落，抽公共函数）；
   - **不调用** `submitAgentQuery`（后端已 dispatch）。
3. `run_wake_failed`：移除对应占位 chat，恢复 loading。
4. `Dialogue` / `ChatItem`：`backgroundWake === true` 时**不渲染用户气泡**，只渲染助手回复；在回复上方显示一条轻量「后台任务已完成」系统条（Q1 决策）。
5. 刷新/冷恢复：唤醒轮在 working memory 中只有 assistant 消息、没有 user 消息；需确认 `ConversationHistoryReplayService` 不生成空 query 的异常卡片（见 §12）。

**为什么不用「前端重连 + 未知 requestId 自动建 chat」**

- `stream_settle` 已关流后，前端重连会立刻 `follow_idle`，等不到唤醒轮；
- `run_wake` 有明确时序，且能携带 requestId。

### 5.7 IM 终答直推（替代常驻观察者）

**原则**

QQ 只是接收/发送方，不需要投影、观察者、投递表或水位。终答产生的那一刻直接推送，天然按 run 归属，不会串答。

**成功推送**

- 触发点：`AgentSessionPrinter.send` 的 `messageType == "result" && !nestedSubAgent` 分支；
- 提取本轮终答文本（复用 `case "result"` 已构造的 `response.result` / `taskSummary`）；
- 空终答不推（避免只发一条附件/空消息）；
- 调用 `ChannelTerminalPushService.pushSuccess(sessionId, requestId, text)`。

**失败推送**

- 触发点：`AgentExecuteStrategy.finishTerminal` 的 `failure != null && !agentContext.isRunCancelled()` 分支；
- 文本：`"任务失败：" + failure.getMessage()`（为空时用 failureCode）；
- 调用 `ChannelTerminalPushService.pushFailure(sessionId, requestId, reason)`。

**停止不推**

- `agentContext.isRunCancelled() == true` → 直接返回，不推送。

**`ChannelTerminalPushService`（新，`case/.../channel/outbound/`）**

职责：

1. 幂等：`(sessionId, requestId)` 内存 Set / `AtomicBoolean`；成功与失败共用，同一 requestId 只推一次；超过上限按 LRU 清理（参考现有 `settledRequestIds` 的有界做法）。
2. 判断是否 IM 会话：查 `DialogueSession.bindingId`；为空 → 直接返回。
3. 解析推送目标：`bindingId + channelChatType + channelTargetId`（session 表新增两列）。
4. 取 adapter：按 bindingId 从 QQ 连接管理器 / `ChannelAdapter` 注册表获取；取不到 → 记日志返回。
5. 附件：成功推送时用 `ChannelArtifactResolver.resolve(requestId)` + `ChannelAttachmentFormatter` 拼接；失败推送不带附件。
6. 推送：异步执行（复用现有 `dispatchExecutor` 或轻量线程池），失败只记日志，不阻塞 Agent 收口，不影响账本终态。

**目标持久化**

`ai_agent_dialogue_session` 新增：

- `channel_chat_type VARCHAR(16) NULL`
- `channel_target_id VARCHAR(128) NULL`

入站时由 `ChannelInboundDispatchService` / `ChannelSessionBinder` 写入（`ChannelTarget` 已含 chatType/targetId）；唤醒轮从 session 表恢复，重启后也能推送。

**移除旧 observer 路径**

- `ChannelInboundDispatchService.dispatch` 删除 `observerAttacher.attach(...)` 调用；
- `ChannelObserverAttacher` / `ChannelObserverStream` / `ChannelFrameAggregator` 不再被主链路使用；实施时按引用清理（保留 `ChannelArtifactResolver`）；
- 这样不会出现“printer 直推 + observer 监听”双推。

**为什么不会串答**

- 每条推送都由“当前 run 的终答”触发，携带自己的 requestId 与文本；
- 不订阅其他 run 的投影，不存在“拿 A 的终答回 C”；
- 用户问 C 时，C 的终答到达就推 C；A 的唤醒轮终答到达就推 A，两条各自独立、顺序可交错但语义正确。

### 5.8 崩溃补投（兜底，不是主路径）

**主路径**

- 通知随工作记忆持久化：已成功收口的 run，通知在 `ai_agent_working_memory_message`，下一轮 hydrate 可见；
- 不需要从 ledger 重建通知。

**HITL 挂起期间的通知存储（两层）**

- 通知本体只在内存队列 `SessionNotificationHub`，尚未注入，也尚未写工作记忆；
- 持久化兜底是 `ai_agent_background_task` 的「终态 + `notified=0`」：挂起期间进程重启，内存队列丢失，用户回答后 resume 轮首次 drain 会从 registry hydrate 出该任务并补投，按任务字段重新格式化通知；
- 因此不会丢，但恢复必须等下一次 run（用户回答、发新消息或别的唤醒）。本期不做「重启后无人交互也主动唤醒」的启动扫描。

**兜底窗口**

1. 完成事件已入队，但 `BaseAgent` 还没 drain，进程崩溃；
2. 已 drain 注入，但 run 在成功收口/工作记忆落库前崩溃。

**补投实现**

- `RuntimeBackgroundTaskRegistry.hydrate` 从 `ai_agent_background_task.notified` 恢复 `notified`；
- `BaseAgent` 首次 drain 时，从 `context.requireBackgroundTasks().listAll()` 筛「终态 + `notified != true` + 不在本轮队列批次」的任务，直接格式化（不再看内存 claim，避免上一轮 drain 后落库失败导致永久丢通知）；
- 补投批次与队列批次合并注入；补投没有实时 `parentToolUseId`，通知里该标签可缺省；
- 子 Agent 与父会话共享 registry，但补投只归主会话，避免父会话通知混入子 Agent 上下文；
- 成功收口后统一 markNotified；失败/取消不 mark，下次继续补投；
- 语义是 at-least-once。

**迁移**

- `ai_agent_background_task` 新增 `notified TINYINT NOT NULL DEFAULT 0`；
- 迁移时回填历史终态行：`UPDATE ai_agent_background_task SET notified = 1 WHERE status <> 'running'`；
- 避免升级后把历史任务全部补投一遍。

**`STOPPED` 不补投、不通知**

- 完成路径对 `STATUS_STOPPED` 直接跳过 `notifyCompletion`；
- 补投筛选也排除 `STATUS_STOPPED`；
- `emitBackgroundSettlement` 仍推 `tool_result`，父卡显示“已停止”。

### 5.9 Feature flag

**后端**

```java
@Value("${autobots.agent.background.auto-continuation:true}")
private Boolean backgroundAutoContinuation;

@Value("${autobots.agent.background.auto-continuation-delay-ms:500}")
private long backgroundAutoContinuationDelayMs;

@Value("${autobots.agent.channel.terminal-push:true}")
private Boolean channelTerminalPush;
```

- `CuteConfig` 新增；`CuteRuntimeDependencies` 转发；
- `BackgroundSubAgentExecutor.notifyCompletion` 与 `BackgroundTaskWakeAdapter` 双检查 `auto-continuation`；
- `ChannelTerminalPushService` 首行检查 `channel.terminal-push`：关闭时不推成功、不推失败；由于 observer 路径已移除，关闭等于「IM 不推送，仅 Web 可用」；
- 两个开关相互独立：自动续跑关掉时，普通对话轮的 IM 终答直推仍然工作；
- `auto-continuation` 关闭：不注入、不唤醒、不补投；完成路径仍更新 registry / ledger / SSE；
- yml：dev/prod 显式 `true`，test 写 `false` 保持测试基线（测试类单独覆盖 true）。

**前端**

- 不需要独立 flag：后端关闭时不会发 `run_wake`。

### 5.10 `TaskOutput` 废除清单

**删除**

| 文件 | 动作 |
|---|---|
| `runtime/tool/common/planmode/TaskOutputTool.java` | 删除 |
| `runtime/tool/factory/AgentToolCollectionFactory.java` | 移除 import 与注册 |
| `runtime/planmode/PlanModeToolPolicy.java` | 移除 `TASK_OUTPUT` |
| `runtime/subagent/SubAgentToolFilter.java` | 移除 `TASK_OUTPUT` 剔除项 |
| `runtime/agent/ToolBatchRunner.java` | 删除 `containsTaskOutput` 与超时豁免 |
| `app/src/test/.../TaskOutputToolTest.java` | 删除 |
| `app/src/test/.../AgentToolCollectionFactoryTest.java` | 删除“工具列表包含 TaskOutput”的断言 |
| `CuteConfig` / `application-dev.yml` / `application-prod.yml` | 从 `plan-solve-main-tool-list` 移除 `TaskOutput` |
| `PlanSolvePrompt` | 删除 TaskOutput 相关提示 |
| `AgentDispatchTool` / `BackgroundSubAgentExecutor` / `SendMessageTool` / `SubAgentRunner` | 文案改为“结果自动回传” |

**保留但不再注册**

- `TaskToolNames.TASK_OUTPUT` 常量；
- `ToolObservationFormatter.projectTaskOutput`。

原因：旧会话账本里已有 `TaskOutput` 工具调用，历史回放按工具名找投影；彻底删会让旧历史退化成原始 JSON。

**旧历史兼容**

- 已核实：出站装配不校验历史 toolCalls 是否仍在当前工具列表；项目历史删除工具（genui 等）也未清理旧历史，未出问题。
- 决策：**不主动过滤旧历史**；列为上线前实测项。若实测 provider 报错，再在 hydrate 层做“去结构保内容”的降级。

### 5.11 工具契约与提示词

- `AgentDispatchTool` / `BackgroundSubAgentExecutor.submit` 的后台 ACK：
  - 新：`任务完成结果会自动回传主 Agent；SendMessage(...) 中途指导，TaskStop(...) 取消`
  - 不再提 `TaskOutput`；
  - **顺带修正**：工具描述承诺“返回 task_id”，真实回包只有 `agentId`；统一改为只承诺 `agentId`。
- `SendMessageTool.getDescription()`：去掉“再用 TaskOutput 取结果”。
- `PlanSolvePrompt`：删除 TaskOutput 说明，加入“后台结果会自动回传；派发后可继续做别的工作，不要轮询；需要中途指导用 SendMessage”。
- ReAct 主链系统提示：补同样 3-5 行引导。

### 5.12 其他已验证的技术必然项

| 项 | 结论 |
|---|---|
| desktop control 判活 | 用 `IDesktopControlRepository.hasOpenBySessionId`；`listOpenBySessionId` 的 SQL 误含 COMPLETED |
| hydrate 读 visibility | `selectByTurnIds` 是 `SELECT *`，`visibility` 已在结果里；只需改 `WorkingMemoryProjector.hydrate` |
| compact 行为 | 最新注入的 user 消息会被保留；middle 的通知会被摘要化，可接受 |
| 失败/取消轮持久化 | 不写 working memory；正好符合“不 mark、下轮补投” |
| `persistTurn` 吞异常 | 改为返回 boolean，避免“没落库却 mark”的误判 |
| LTM 采集 | 三路（sync / review+flush / session_search）都必须过滤 modelOnly |
| 唤醒轮 basePrompt | 必须补，否则系统提示里的 `{{basePrompt}}` 变空串 |
| 唤醒轮 outputStyle | 不设置；dataAgent 轮没有 AgentDispatchTool，不会产生后台派发 |
| IM 目标恢复 | session 表新增 `channel_chat_type` / `channel_target_id` |

---

## 6. 关键竞态与不变量

| 竞态 | 处理 | 结果 |
|---|---|---|
| 唤醒 vs 用户新消息 | 用户先 `begin` → 唤醒判活看到 ActiveRun → A 态不派发 | 通知由用户轮 drain |
| 唤醒 vs HITL resume | resume CAS 后 question 仍 RESUME_PENDING/RESUMING → `hasOpenYield` 为真 → B 态 | 通知由 resume 轮 drain |
| 唤醒 vs 唤醒 | 500ms 窗口按 session 合并；窗口后 `begin` 仲裁，第二个抛异常 → 返回 false | 通知由第一个唤醒轮批量 drain |
| 收尾窗口 | `turnClosed` 时判活返回 false；run `end` 后由 `onRunSettled` 复查 | 不靠固定重试 |
| 终答中到达 | 注入只在 step 边界；终答没有下一步 → run 收口复查触发下一轮 | 用户看到连续两条回复 |
| 完成路径 vs 补投 | 队列批次先 drain；补投筛 `notified != true` 且排除本批 taskId | 同一轮不重复 |
| 进程崩溃（入队后/drain 前） | `notified=0` → 下轮补投 | 不丢 |
| 进程崩溃（drain 后/收口前） | `notified=0` → 下轮补投 | 不丢，可能重复 |
| 进程崩溃（收口后/mark 前） | 工作记忆已有通知；`notified=0` → 再补投一次 | 重复但可接受 |
| 用户 `/stop` 级联停止子 Agent | `STOPPED` 不入队、不唤醒 | 用户停止后不会再自动跑 |
| 唤醒轮派发失败 | `run_wake_failed` + `completeWithError` + `endRunUnlessBackground` | 前端清占位；通知留 hub |
| 多投影并存 | `SessionProjectionRegistry` 是 `CopyOnWriteArrayList` | 旧投影注销不会关新投影 |
| 旧投影 settle | 有唤醒接管（含 500ms 窗口）时 `settleAllowed=false` | 前端连接保持到唤醒轮收口 |
| IM 成功/失败双推 | `(sessionId, requestId)` 幂等集合，成功与失败共用 | 同一轮只推一条 |
| IM 自动唤醒轮推送 | 终答产生点直推，携带自己的 requestId | 不会串答 |
| IM 用户停止 | `isRunCancelled()` → 不推 | 停止后无消息 |
| IM 推送失败 | 异步、只记日志，不影响账本/SSE | Agent 收口不被阻塞 |
| `onRunSettled` 早于 `end` | 判活看到活跃 run → 放弃，且之后无人复查 | 通知滞留；必须强制在 `end` 之后调用 |
| 多条收口路径重复复查 | 500ms 按 session debounce + `begin` 仲裁 | 最多开一个 run |

**不变量**

1. 同一 session 同时最多一个活跃 run（`ActiveAgentRunRegistry.begin` 仲裁）。
2. 通知只对 `completed / failed / lost` 产生；`running` 不产生，`stopped` 不产生。
3. 通知对模型可见、对用户不可见；随工作记忆持久化，`visibility=MODEL_ONLY`。
4. 唤醒轮不修改父 run 的账本；它是独立 run。
5. `notified=1` 表示通知已成功进入持久化工作记忆，而不是“已入队”。
6. `TaskOutput` 不再是工具，模型无法主动查询。
7. IM 推送由终答产生点触发，不依赖投影、观察者或渠道水位。
8. 同一 `(sessionId, requestId)` 的 IM 推送只发生一次。

---

## 7. 文件改动清单

### 7.1 domain

| 文件 | 改动 |
|---|---|
| `runtime/tasklist/RuntimeBackgroundTask.java` | 新增 `notificationClaimed`、`notified` |
| `runtime/tasklist/RuntimeBackgroundTaskRegistry.java` | 新增 `claimNotification`、`markNotified`；hydrate 映射 `notified` |
| `runtime/tasklist/TaskNotification.java` | 新增 |
| `runtime/tasklist/SessionNotificationHub.java` | 新增 |
| `runtime/tasklist/BackgroundTaskNotificationFormatter.java` | 新增 |
| `adapter/port/BackgroundTaskWakePort.java` | 新增 |
| `adapter/port/BackgroundTaskCompletionEvent.java` | 新增 |
| `runtime/CuteRuntimeDependencies.java` | 新增可选 port + flag 访问器 |
| `runtime/subagent/BackgroundSubAgentExecutor.java` | 完成路径 `notifyCompletion`；`stopped` 跳过；`emitBackgroundSettlement` 增加 `settleAllowed`；文案 |
| `runtime/tool/common/planmode/TaskOutputTool.java` | **删除** |
| `runtime/tool/factory/AgentToolCollectionFactory.java` | 移除注册 |
| `runtime/planmode/PlanModeToolPolicy.java` | 移除 `TASK_OUTPUT` |
| `runtime/subagent/SubAgentToolFilter.java` | 移除 `TASK_OUTPUT` |
| `runtime/agent/ToolBatchRunner.java` | 删除 `containsTaskOutput` |
| `runtime/dto/Message.java` | 新增 `modelOnly` + 工厂 |
| `runtime/agent/BaseAgent.java` | 新增 drain、调用点、补投 |
| `runtime/cancel/RunControl.java` | 新增“本轮已消费通知”集合 |
| `runtime/command/AgentExecutionCommand.java` | 新增 `triggerSource` |
| `memory/SessionWorkingMemoryService.java` | `persistTurn` 返回 boolean |
| `memory/WorkingMemoryProjector.java` | `visibility=MODEL_ONLY` / `message_kind=background_notification` / hydrate 恢复 |
| `memory/ltm/LtmTurnSyncSupport.java` | 过滤 modelOnly |
| `service/execute/support/ReactTurnCloseSupport.java` | 成功收口后 `markNotified` |
| `prompt/PlanSolvePrompt.java` | 删除 TaskOutput 提示，加自动回传引导 |
| `runtime/tool/common/planmode/SendMessageTool.java` | 文案 |
| `runtime/tool/common/AgentDispatchTool.java` | 文案 + 修正 task_id 描述 |
| `cute/config/CuteConfig.java` | 新增 `auto-continuation` / `delay-ms` / `channel.terminal-push` 开关 |

### 7.2 case

| 文件 | 改动 |
|---|---|
| `run/SessionYieldGate.java` | 新增 |
| `run/BackgroundTaskWakeAdapter.java` | 新增（三态 + 500ms debounce + onRunSettled） |
| `run/BackgroundTaskAutoContinuationApplicationService.java` | 新增 |
| `channel/outbound/ChannelTerminalPushService.java` | 新增（成功/失败直推 + 幂等） |
| `stream/AgentSessionPrinter.java` | 终答点调用 `pushSuccess` |
| `execute/AgentExecuteStrategy.java` | 失败路径调用 `pushFailure`；收口复查 |
| `channel/inbound/ChannelInboundDispatchService.java` | 移除 `observerAttacher.attach` |
| `channel/outbound/ChannelObserverAttacher.java` / `ChannelObserverStream.java` / `ChannelFrameAggregator.java` | 主链路不再使用，按引用清理 |
| `query/GptQueryApplicationService.java` | 收口后调用 `onRunSettled` |
| `askuser/AskUserResumeApplicationService.java` | finally 调用 `onRunSettled` |
| `planmode/PlanApprovalResumeApplicationService.java` | 同上 |
| `desktopcontrol/DesktopControlResumeApplicationService.java` | 同上 |
| `execute/WorkingMemoryHydration.java` | 无需改（hydrate 已带 visibility 列） |

### 7.3 app / infrastructure / DB

| 文件 | 改动 |
|---|---|
| `config/cute/CuteRuntimeAutoConfiguration.java` | 装配可选 `BackgroundTaskWakePort` |
| `infrastructure/.../po/BackgroundTaskPO.java` | 新增 `notified` |
| `infrastructure/.../tasklist/MyBatisTasklistPersistence.java` | 映射 `notified` |
| `infrastructure/.../memory/SessionWorkingMemoryServiceImpl.java` | `persistTurn` 返回 boolean；session_search 过滤 modelOnly |
| `infrastructure/.../memory/SessionContextCompactionServiceImpl.java` | LTM 快照过滤 modelOnly |
| `app/src/main/resources/mybatis/mapper/background_task_mapper.xml` | resultMap + insert + update |
| `app/src/main/resources/mybatis/mapper/dialogue_session_ledger_mapper.xml` | 新增 `channel_chat_type` / `channel_target_id` 映射 |
| `app/src/main/resources/mybatis/mapper/working_memory_message_mapper.xml` | 可选：session_search 查询加 visibility 条件 |
| `app/src/main/resources/db/schema.sql` | 新增 `notified`、`channel_chat_type`、`channel_target_id`；更新 `visibility` 注释 |
| `db/migrations/20261103_async_subagent_result.sql` | 新增列 + `notified` 历史回填 |

### 7.4 前端

| 文件 | 改动 |
|---|---|
| `ui/src/components/ChatView/useConversationStream.ts` | `run_wake` / `run_wake_failed`；订阅逻辑抽取；`backgroundWake` 占位 |
| `ui/src/types/chat.ts` | `ChatItem.backgroundWake?: boolean` |
| `ui/src/components/Dialogue/index.tsx` | 无用户 query 的唤醒轮不渲染用户气泡；显示「后台任务已完成」系统条 |
| 新增测试 | `run_wake` 帧、占位 chat、幂等、UI 标识 |

---

## 8. 分阶段实施与验收

### Phase 0 · 基线留底

- 后端：
  `mvn -pl Cute-agent-app test -Dtest='SubAgent*Test,SessionKindTest,BackgroundAgentTaskTest,BackgroundStreamSettleTest,TaskOutputToolTest,AgentRunInjectDegradeTest,SendMessageResumeTest' -DskipTests=false`
- 前端：`useConversationStream` / `subagent` / `AgentDetailPanel` 相关测试。
- 出口：基线数字记录在案，后续对比不得变差。

### Phase 1 · 通知基础设施（domain）

- `RuntimeBackgroundTask` 双标记；
- `TaskNotification` / `SessionNotificationHub` / `BackgroundTaskNotificationFormatter`；
- `BackgroundTaskWakePort` / `BackgroundTaskCompletionEvent`；
- 单测：claim CAS、FIFO、批量、evict、XML 转义、120k 截断、usage 裁剪。

### Phase 2 · 发射侧接入（domain）

- `BackgroundSubAgentExecutor` 完成/失败/异常路径 `notifyCompletion`；`stopped` 跳过；
- `emitBackgroundSettlement` 的 `settleAllowed`；
- flag 接线；
- 单测：完成路径入队、stopped 不入队、flag 关不入队。

### Phase 3 · 注入与持久化（domain）

- `Message.modelOnly`；
- `BaseAgent` drain + 补投；
- `RunControl` 消费集合；
- `WorkingMemoryProjector` 的 `visibility=MODEL_ONLY` / `message_kind` / hydrate 恢复；
- `persistTurn` 返回 boolean；
- `ReactTurnCloseSupport` 成功收口 mark；
- LTM 三路过滤；
- 单测：A 态下一步请求包含通知、工作记忆行 `visibility=MODEL_ONLY`、hydrate 恢复、成功收口 mark、失败不 mark、LTM 不含通知。

### Phase 4 · 唤醒（case + app）

- `SessionYieldGate` / `BackgroundTaskWakeAdapter` / `BackgroundTaskAutoContinuationApplicationService`；
- 500ms debounce；
- `triggerSource`；
- 收口复查接线；
- 单测：A/B/C 三态、begin 冲突回落、500ms 合并、onRunSettled、stopped 不唤醒。

### Phase 5 · Web 流与前端

- `run_wake` / `run_wake_failed` 控制帧；
- 前端占位 chat + 订阅 + 幂等 + 不渲染用户气泡 + 系统条；
- 集成测试：C 态用户零操作收到第二条回复；A 态同一轮收尾；SSE 不被提前关闭。

### Phase 6 · IM 终答直推

- `ChannelTerminalPushService` + 成功/失败触发点 + 幂等；
- session 表两列 + 入站写入；
- 移除 `observerAttacher.attach`，清理 observer 旧类；
- 渠道集成测试：成功推、失败推、停止不推、自动唤醒轮推、不串答、不双推。

### Phase 7 · 废除 TaskOutput

- 按 §5.10 清单删除/改文案；
- `AgentToolCollectionFactoryTest` 断言工具列表不含 TaskOutput；
- `TaskOutputToolTest` 删除；
- 手工验证模型工具列表与 PlanSolve 提示。

### Phase 8 · 崩溃补投 + 收尾

- `notified` 列五件套 + 迁移回填；
- 补投逻辑；
- 更新 `CLAUDE.md` / `AGENTS.md`；
- 全量编译 + 定向回归 + UI 测试；
- 更新 openspec change 状态与 tasks 勾选。

---

## 9. 测试矩阵

### 9.1 后端

| 场景 | 断言 |
|---|---|
| 完成路径入队 | 通知入队；ledger / SSE 照常 |
| stopped 路径 | 不入队、不唤醒、tool_result 照常 |
| 通知超 120k | 截断 + `[truncated]` |
| 多条通知 | 合并为一条消息，只注入一次 |
| A 态 | 不派发；下一步 provider 请求包含通知 |
| A 态无下一步（终答） | 通知留队列；run 收口复查触发 C 态 |
| B 态 | 不派发；resume 轮第一步注入 |
| C 态 | 500ms 后新 run 被 dispatch；用户零操作收到回复 |
| 500ms 窗口内多任务 | 合并成一批，只开一轮 |
| 窗口内用户发消息 | 取消唤醒；通知由用户轮 drain |
| 唤醒 vs 用户消息 | begin 冲突方回落，不双跑 |
| 唤醒 vs 唤醒 | 第二个失败，通知由第一轮 drain |
| 工作记忆持久化 | 通知行 `visibility=MODEL_ONLY`、`message_kind=background_notification` |
| hydrate | 通知恢复 `modelOnly=true`，模型可见 |
| 成功收口 | `notified=1` 落库 |
| 失败收口 | `notified` 保持 0 |
| LTM 过滤 | sync / review / flush / session_search 不含通知原文 |
| 重启补投 | 未持久化的终态任务被补投；`notified=1` 不补投 |
| 历史回填 | 升级前的终态任务不被补投 |
| TaskOutput 移除 | 工具集合不含 TaskOutput；PlanSolve 提示无 TaskOutput |
| IM 成功推送 | 主 Agent result 到达后推一次；附件正确 |
| IM 失败推送 | 失败路径推“任务失败：原因” |
| IM 停止 | 不推送 |
| IM 幂等 | 同一 requestId 成功/失败只推一次 |
| IM 唤醒轮 | 自动唤醒轮终答正常推送 |
| IM 不串答 | A 的唤醒轮终答不会被当作 C 的回复 |
| IM 目标恢复 | 进程重启后从 session 表恢复 chatType/targetId |

### 9.2 前端

| 场景 | 断言 |
|---|---|
| 收到 `run_wake` | 创建占位 chat、订阅新 requestId |
| 重复 `run_wake` | 幂等，不重复建 chat |
| `run_wake_failed` | 移除占位、恢复 loading |
| 唤醒轮回复 | 不渲染用户气泡，显示「后台任务已完成」系统条 |
| A 态 | 不新建 chat，通知驱动父卡更新 |
| 刷新 | 唤醒轮 replay 不产生异常卡片 |

---

## 10. 风险与回滚

| 风险 | 影响 | 缓解 |
|---|---|---|
| 自动唤醒消耗 token（用户不在页面） | 成本 | flag 可一键关；不设上限是用户明确决策 |
| 多任务相继完成产生多轮回复 | 体验 | 500ms 合并窗口 |
| 唤醒轮与用户输入撞车 | 并发 | `begin` 仲裁；用户先到则通知由用户轮 drain |
| 前端 `run_wake` 未及时到达 | 用户看不到回复 | 2s 后 `launchGate` 仍会启动；结果落工作记忆，刷新可见 |
| 旧投影 `stream_settle` 提前关流 | 唤醒轮丢帧 | `settleAllowed=false` |
| 崩溃丢通知 | 结果不达模型 | 工作记忆持久化 + `notified=0` 补投 |
| 补投重复 | 模型看到两条相同通知 | at-least-once，可接受 |
| 工作记忆里旧通知反复出现 | token 成本 | 现有 compact 兜底 |
| 迁移把历史任务全部补投 | 噪声 | 迁移脚本回填 `notified=1` |
| IM 推送失败 | 用户收不到回复 | 异步推送、日志告警；后续可加重试 |
| IM 目标列缺失（老会话） | 无法推送 | 首次入站时补齐；缺失时跳过并记日志 |
| 多实例部署 | 补投/唤醒错乱 | 仍按单实例语义；多实例需关闭 `auto-continuation` |
| 旧历史残留 TaskOutput 引用 | provider 可能报错 | 列为上线前实测项；若报错，hydrate 层降级 |

**回滚**

- 后端 flag 置 `false`：回到改造前行为（无通知、无唤醒），无需改码；
- `TaskOutput` 删除不可逆；Phase 7 前确认；
- IM 直推可通过临时开关关闭（建议 `autobots.agent.channel.terminal-push` 默认 true）；
- DB 新增列可保留，不回滚数据。

---

## 11. 与 ZCode 的既定差异

| 差异 | 原因 |
|---|---|
| 通知按 turn 投影持久化，不是常驻 messageHistory | 本项目每轮 hydrate working memory |
| 使用现有 `visibility=MODEL_ONLY` 标记 | 复用已有列，无需 DDL |
| 不使用独立 runtime command queue | 策略树 + `begin` 仲裁 + launchGate 已是调度器 |
| 无 branch generation 陈旧过滤 | 任务按 session 归属，无分支回退概念 |
| `subagent_tokens` 可能缺省 | `SubAgentResult` 暂无 token 统计 |
| 唤醒轮走新 `AgentStreamProjection` | 本项目 run 级流模型 |
| 前端需要 `run_wake` 控制帧 | 前端按 requestId 分派帧 |
| 有 500ms 合并窗口 | ZCode 无时间窗；本项目为减少回复碎片化而加 |
| IM 终答直推 | ZCode 无对应概念；本项目渠道是独立出站通道 |

---

## 12. 待验证项（实施前/中必须确认）

1. `BaseAgent.run()` 在 `query=""` 时不会添加空用户消息（已核实 `:240` 条件判断，需测试固化）。
2. 唤醒轮从 working memory hydrate 后，模型能看到上一轮历史与通知。
3. 唤醒轮在 `ConversationHistoryReplayService` 中的投影形状：无用户 query 时前端不产生空卡片。
4. `SessionProjectionRegistry` 多投影并存时，`AgentSessionStreamController.open` 的回放顺序与去重。
5. `AgentRunLaunchGate` 在 2s 超时后启动且无观察者时，帧进入投影缓冲，迟到订阅可回放。
6. `AgentSessionPrinter` 的 `result` 分支能否直接拿到完整终答文本与 requestId；附件解析是否在此时已可读到。
7. `AgentExecuteStrategy.finishTerminal` 失败路径能否拿到 sessionId/requestId 与失败原因。
8. QQ `ChannelAdapter` 是否能按 bindingId 从连接管理器获取；取不到时的降级。
9. `ChannelObserver*` 删除后是否有其他引用（测试、后台任务、管理接口）。
10. `working_memory_message_mapper.xml` 的 session_search 查询如何加 `visibility` 条件。
11. `exportWorkingMemoryDelta` 在失败/取消路径是否也会 persist（已验证：失败路径不 persist）。
12. `ReactTurnCloseSupport.persistWorkingMemory` 的返回值改造对三个 yield 服务与 `SubAgentRunner` 的影响。
13. 通知注入后、下一步前的 `compactWorkingMemoryIfNeeded` 是否保留最新通知（已验证：最新 user 保留；middle 会被摘要）。
14. 旧历史残留 TaskOutput 引用是否触发 provider 报错（上线前实测；若报错，hydrate 层降级）。
15. `onRunSettled` 的每个调用点是否确实在 `ActiveAgentRunRegistry.end` 之后；成功、失败、停止、HITL resume 四条收口路径逐一核对。
16. HITL 挂起期间重启：resume 轮首次 drain 是否把 `notified=0` 的任务补投出来。
17. `channel.terminal-push` 关闭时，旧 observer 路径是否仍可用（若已删除 observer，则关闭等于“IM 不推送”，需要在开关语义里写清楚）。

---

## 13. 评审要点

请重点确认：

1. 通知持久化：复用 `visibility=MODEL_ONLY`（无 DDL），`message_kind=background_notification`，hydrate 恢复 `modelOnly`；LTM 三路过滤。
2. `notified` 采用“成功收口、工作记忆落库后才置 1”的 at-least-once 语义；崩溃可能重复补投一次，但不丢。
3. C 态唤醒加 500ms 合并窗口；窗口期内 `stream_settle` 延迟发送。
4. run 收口复查（`onRunSettled`）替代固定重试，解决“终答中到达的通知滞留”。
5. `stopped` 不产生通知、不唤醒。
6. IM 终答直推：成功在 `AgentSessionPrinter`，失败在 `finishTerminal`，停止不推；`(sessionId, requestId)` 幂等；不保留 observer 兜底；独立开关 `channel.terminal-push` 默认开，关闭时 IM 不推送（仅 Web 可用）。
7. `TaskOutput` 删除后，旧历史不主动过滤，列为上线前实测项。
8. 唤醒轮跟随会话 model/thinking/deepThink，并补 `basePrompt`；不设置 `outputStyle`。
