# 设计：后台异步子 Agent 结果自动回传与主 Agent 自动续跑

对齐 ZCode（`apps/zcode-cli/packages/core`）的异步结果回传机制，移植到 Reactor-agent。

## 1. 目标：ZCode 使用效果逐条对照

| # | ZCode 效果 | 现状 | 移植方案 | 阶段 |
|---|---|---|---|---|
| P1 | 主 Agent 收尾后子 Agent 完成 → 自动第 2 轮呈现结果，用户零操作 | 无 | 三态判活 → C 态 dispatch 续跑轮 | Phase 4 |
| P2 | 主 Agent 轮次中完成 → steer 进下一 provider 请求，同一轮收尾含结果 | 无 | 步进边界 drain 注入 model-only 用户消息 | Phase 3 |
| P3 | 用户面看到后台结果卡片（GUI 由 originMeta 渲染） | `BackgroundAgentsPanel` 已存在，已对齐 ZCode 1280px 阈值 | 零改动，仅验证 | Phase 5 |
| P4 | 通知 model-only：用户看不到原文，只看卡片 + 助手回复 | 注入即进 transcript | `Message.modelOnly` + `exportWorkingMemoryDelta` 过滤 | Phase 3 |
| P5 | 不双投：tool result 与通知二选一 | 只有 tool result | claim 双向防护（完成路径 + TaskOutput） | Phase 2 |
| P6 | 多条通知合并为一轮一次请求 | 无 | hub drain 批量 join | Phase 3 |
| P7 | 通知 120k 截断 | 无 | formatter 统一截断 | Phase 1 |
| P8 | 崩溃不丢（ledger 收口） | ledger 已有 tool_invocation 终态 | 对账补投 | Phase 5 |
| P9 | HITL 挂起期间完成 → 不唤醒，resume 轮捎带注入 | 无 | B 态：只入队；resume 轮第一步 drain 拿到 | Phase 4 |
| P10 | 同 session 不双跑 | `begin()` 已抛 `AgentConcurrentRunException` | begin 即仲裁器，无需新锁 | Phase 4 |

## 2. 架构映射：ZCode → Reactor-agent

| ZCode | Reactor-agent 对应物 | 说明 |
|---|---|---|
| `runtimeCommandQueue`（task-notification 命令） | `SessionNotificationHub`（新，按 session 的 FIFO 队列） | 策略树 + `AgentExecutorSupport.execute` 即调度器，不建命令队列 |
| `drainRuntimeCommandQueue`（事件驱动消费） | 完成事件 → `BackgroundTaskWakePort` 回调 | 发射侧只 offer，消费侧三态分发 |
| `turn-loop` step 边界 drain（steer） | `BaseAgent.run()` 步进边界 `drainPendingInjectsIntoMemory()` 旁新增 drain | 现成注入点 |
| `runTaskNotificationBatch` + `executeTurnCommand` 开新轮 | `AskUserResumeApplicationService` 同款：begin → projection → launchGate → execute → dispatch | 第 4 个同构 resume 入口 |
| `runtimeTaskRegistry` | `RuntimeBackgroundTaskRegistry`（经 `SessionBackgroundTaskHub` 按 session 共享，跨 run 存活） | 现成 |
| `notified` claim | `RuntimeBackgroundTask.claimNotification()`（新） | 双路径 CAS |
| `formatTaskNotification` | `BackgroundTaskNotificationFormatter`（新） | XML 形状逐字节对齐 |
| `enqueueBackgroundTaskNotification` 落 ledger | 不落（通知瞬态）；`persistLedgerSettlement` 已有终态供对账 | 差异记录 |
| model-only 合成消息 | `Message.modelOnly` + delta 过滤 | 见 §5 |
| HITL（ZCode 无对应概念） | `user_question` / plan approval / desktop control PENDING 落库 | B 态判活谓词 |

## 3. 核心组件设计

### 3.1 `TaskNotification`（新，runtime/tasklist）

```
taskId, agentId, childSessionId, agentType, description,
status(COMPLETED|FAILED|STOPPED), result, errorMsg,
totalToolUseCount, totalDurationMs, parentToolUseId, createdAt
```

字段全部来自 `RuntimeBackgroundTask` / `SubAgentResult`（`BackgroundSubAgentExecutor.buildObservationData` 已有同名字段），**自包含内联**——不靠 taskId 回查（registry 虽跨 run 存活，但内联更简单且对齐 ZCode result-in-notification 语义）。

### 3.2 `SessionNotificationHub`（新，runtime/tasklist）

```java
public final class SessionNotificationHub {
    private static final ConcurrentHashMap<String, ConcurrentLinkedQueue<TaskNotification>> BY_SESSION = ...;
    public static void offer(String sessionId, TaskNotification n);
    public static List<TaskNotification> drain(String sessionId);  // FIFO 取出并清空
    public static void evict(String sessionId);                    // 会话清理
}
```

静态按 session，完全仿 `SessionBackgroundTaskHub`（含 `keyFor` 的 sessionId 回退规则：空则 requestId，再空则 "default"）。跨 run 存活是 B 态（HITL resume 捎带）成立的前提。

### 3.3 `BackgroundTaskNotificationFormatter`（新，runtime/tasklist）

`format(TaskNotification)` → String，**对齐 ZCode `formatLocalAgentTaskNotification` 逐字节形状**：

```
<task-notification>
  <task-id>...</task-id>
  <tool-use-id>...</tool-use-id>
  <status>completed|failed|stopped</status>
  <summary>Agent {agentType} task "{description}" {status}.</summary>
  <result>...</result>        <!-- 可选 -->
  <error>...</error>          <!-- 可选 -->
  <usage><subagent_tokens>..</subagent_tokens><tool_uses>..</tool_uses><duration_ms>..</duration_ms></usage>  <!-- 可选，tokens 缺失时省略该段 -->
</task-notification>
```

- 字段值 `escapeXml`（`<>&'"` 五字符，对齐 ZCode `escapeXml`）
- 整体超 120_000 字符截断并追加 `\n[truncated]`（对齐 `TASK_NOTIFICATION_MAX_CHARS`）
- failed 时 summary 追加 error 原因（对齐 ZCode `formatLocalAgentNotificationSummary`）
- 纯模块，无 Spring 依赖；`totalTokens` 字段 SubAgentResult 暂无，usage 段按可用字段裁剪

### 3.4 claim 双向防护

`RuntimeBackgroundTask` 增加 `AtomicBoolean notificationClaimed` + `boolean claimNotification()`：

- **完成路径**（`BackgroundSubAgentExecutor` 收口处）：claim 成功才 format + offer
- **TaskOutput 路径**：读到终态（COMPLETED/FAILED/STOPPED）时先 claim——claim 失败说明已自动投递过（照常返回结果，不重复处理）；claim 成功则完成路径不会再投

两路径互斥，保证模型不会同时收到 tool result 和通知（对齐 ZCode claim-on-both-paths）。

### 3.5 发射侧收口（`BackgroundSubAgentExecutor`）

现有四条路径（cancelled/stopped、completed、failed、异常）各自结算后，统一调用新私有方法 `notifyCompletion(parent, task)`：

```
claim → format → hub.offer(sessionId) → wakePort.onBackgroundTaskCompleted(event)
```

顺序保证：offer 先于唤醒 dispatch，唤醒轮第一步 drain 必然拿到通知。`emitBackgroundSettlement`（SSE + stream_settle + runRegistry.end）保持现状不动——SSE 与主 Agent 状态无关，三态都推。

### 3.6 `BackgroundTaskWakePort`（新，domain adapter/port）

```java
public interface BackgroundTaskWakePort {
    void onBackgroundTaskCompleted(TaskCompletionEvent event);
    // event: sessionId, parentToolUseId, taskId, status, summary
}
```

经 `ReactorRuntimeDependencies.getOptionalBackgroundTaskWakePort()` 暴露（仿 `getOptionalSubAgentSessionPort` 现成模式）；端口缺失时降级放行并告警（仅 SSE，无自动回传——与子会话端口降级策略一致）。

### 3.7 steer 注入（`BaseAgent`）

步进边界（`drainPendingInjectsIntoMemory()` 之后、`step()` 之前）新增：

```java
protected void drainBackgroundTaskNotificationsIntoMemory() {
    List<TaskNotification> pending = SessionNotificationHub.drain(sessionId);
    if (pending.isEmpty()) return;
    String text = BackgroundTaskNotificationFormatter.formatBatch(pending); // 多条 join("\n\n")
    updateMemory(RoleType.USER, text, null, MODEL_ONLY_MARKER);
    log.info("... drained {} background notification(s)", pending.size());
}
```

- 每个 step 边界执行（含第一步）→ 三态统一：A 态 steer 进下一请求；B 态 resume 轮第一步注入；C 态唤醒轮第一步注入
- model-only 标记见 §5
- 批量 join 对齐 ZCode 同批合并（省 provider 请求）

### 3.8 model-only 交付（`Message` + `BaseAgent.exportWorkingMemoryDelta`）

`Message` 增加 `Boolean modelOnly` + 工厂 `modelOnlyUserMessage(content)`。`exportWorkingMemoryDelta()` 过滤 `modelOnly` 消息——通知不进 working_memory 持久化投影，冷恢复不回放（瞬态信息，当轮已消费）。当前轮的 provider 请求仍包含它（memory 未过滤），模型可见。

与 ZCode 的差异：ZCode 持久化合成消息但标 `visibility: "model-only"`（冷恢复以 model-only 回放）；本方案 v1 不持久化（冷恢复丢通知，但唤醒轮本身不跨崩溃——崩溃后走 §6 对账补投）。后续可升级为持久化 + 投影标记，列为非目标。

### 3.9 三态判活与唤醒（case 层）

`SessionYieldGate`（新，case/application/agent/run/）：统一门面，复用 GptQuery 入口现成谓词——

- `askUserQuestionApplicationService.hasOpenQuestion(sessionId)`
- `planApprovalApplicationService.hasOpenApproval(sessionId)`
- desktop control 对应谓词（实现时确认存在，否则按 repository 状态查）

`BackgroundTaskWakeAdapter`（新，case/application/agent/run/）实现 port，`onBackgroundTaskCompleted` 判活：

```
ActiveRun active = activeAgentRunRegistry.findBySessionId(sessionId);
if (active != null) {
    AgentContext ctx = active.getAgentContext();
    if (ctx == null || !ctx.isTurnClosed()) return;        // A 态：run 存活，steer 交付
    // 边界：run 正在收尾（markTurnClosed 已执行、end 未到）→ 有界重试
    retryWake(300ms, 3) 后仍收尾中 → return;                // 回落：等下一轮第一步 drain
}
if (sessionYieldGate.hasOpenYield(sessionId)) return;       // B 态：HITL 挂起，resume 轮捎带
dispatchWake(sessionId, event);                             // C 态：唤醒
```

`dispatchWake` 逐句仿 `AskUserResumeApplicationService:108-162`：

1. 构建 `AgentExecutionCommand`：新 requestId（uuid）、sessionId、userId、`query("")`、agentType/model/thinking 从 `IExecutionLedgerReadRepository` 取该 session 最近 dialogue_run（字段可用性为验证项，不可用则退默认值）、`triggerSource="background_task"`
2. `activeAgentRunRegistry.begin(...)`——**begin 即 session 级仲裁**：抛 `AgentConcurrentRunException` 说明并发期间已有 run 抢先 → 记日志后 return（通知留在 hub，由该 run 或其后继轮交付）
3. `new AgentStreamProjection(...).bindRegistry(sessionProjectionRegistry)`（观察者经 session SSE / `/run/follow` 收到；无观察者入投影缓冲，迟到挂载回放——`AgentRunFollowApplicationService` 现成机制）
4. `agentRunLaunchGate.defer(...)` + `AgentExecutorSupport.execute(dispatchExecutor, "backgroundTaskWake", ...)` → `agentDispatchService.dispatch(agentRequest, projectingStream)`
5. 完成后 `GptQueryApplicationService.completeProjectionUnlessBackgroundRunning(...)`（若仍有后台任务在跑则保持投影存活）

**竞态分析（为何不需要额外互斥锁）**：

- 唤醒 vs 用户新消息：`submitAgentQuery` 的 `begin()` 同步先于 defer，唤醒判活看到 registry 条目 → A 态，不派发
- 唤醒 vs HITL resume：CAS 翻状态后 question 处于 RESUME_PENDING/RESUMING，`hasOpenQuestion` 仍为真 → B 态不派发；resume `begin()` 成功后 registry 有条目 → A 态。窗口闭合
- 唤醒 vs 唤醒（两个后台任务相继完成）：第一个 begin 成功派发，第二个 begin 抛异常 → 回落，通知由第一个唤醒轮的 step 边界批量 drain（P6）
- 唤醒 vs 收尾窗口：markTurnClosed 与 end 之间 registry 条目仍在 → 有界重试（§3.9 流程图），或最坏回落等下一轮——后果仅为延迟一轮，非正确性错误

## 4. 关键时序

**A 态（run 存活，steer）**：
```
子Agent完成 → claim → format → hub.offer ─┐
                                          ├─ 判活: registry 有条目 & !turnClosed → 不派发
主Agent run 循环 → 工具执行完 → 下一迭代 step 边界 drain → 通知注入 memory → 下一 provider 请求 → 同一轮收尾含结果
```

**B 态（HITL 挂起，resume 捎带）**：
```
子Agent完成 → claim → format → hub.offer ─┐
                                          ├─ 判活: hasOpenYield → 不派发（SSE 卡片照常推给用户）
用户回答问题 → AskUserResume CAS → begin → dispatch Run B
Run B 第一步 drainPendingInjects 旁的新 drain → 通知注入 → 模型同时看到答案与子Agent结果
用户不答（30min 过期/取消）→ 通知滞留 hub → 下一个 run（新消息/唤醒）第一步 drain 交付。不做定时扫描（对齐 ask-user 既定立场）
```

**C 态（真结束，唤醒）**：
```
子Agent完成 → claim → format → hub.offer ─┐
                                          ├─ 判活: registry 空 & 无 open yield → begin + dispatch 唤醒轮
唤醒轮 Run B（query=""）→ prepare 按 session 加载 working_memory 投影（普通多轮路径，验证项）→ 第一步 drain → 通知注入 → 模型基于历史+通知生成第 2 条回复 → SSE 推给观察者
```

## 5. 文件改动清单

**domain**（Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/）：
- `runtime/tasklist/RuntimeBackgroundTask.java`：+ notified claim
- `runtime/tasklist/TaskNotification.java`（新）
- `runtime/tasklist/SessionNotificationHub.java`（新）
- `runtime/tasklist/BackgroundTaskNotificationFormatter.java`（新）
- `adapter/port/BackgroundTaskWakePort.java`（新）
- `runtime/ReactorRuntimeDependencies.java`：+ `getOptionalBackgroundTaskWakePort()`
- `runtime/subagent/BackgroundSubAgentExecutor.java`：四路径收口 `notifyCompletion`
- `runtime/tool/common/planmode/TaskOutputTool.java`：终态 claim
- `runtime/tool/common/AgentDispatchTool.java`：后台回包文案
- `runtime/dto/Message.java`：+ modelOnly
- `runtime/agent/BaseAgent.java`：+ drain hook、export 过滤

**case**（Reactor-agent-case/src/main/java/org/wwz/ai/application/agent/）：
- `run/SessionYieldGate.java`（新）
- `run/BackgroundTaskWakeAdapter.java`（新，实现 port）
- `run/BackgroundTaskAutoContinuationApplicationService.java`（新，dispatchWake 主体）
- `runtime/command/AgentExecutionCommand.java`：+ triggerSource（验证字段机制）

**前端**：无代码改动。验证项：`BackgroundAgentsPanel` 对 `isFinal` 后台 tool_result 的渲染在唤醒轮场景下正常（卡片 + 第二条回复不冲突）。

**DB**：无 schema 变更。

## 6. 崩溃兜底（Phase 5）

进程重启后内存 hub 丢失，但：

- `RuntimeBackgroundTaskRegistry` 经 `TasklistPersistencePort` 可恢复（`SessionBackgroundTaskHub.getOrCreate(sid, persistence)` 现成接线）
- ledger `tool_invocation` 终态已由 `persistLedgerSettlement` 落库

对账补投：新 run 的 prepare 阶段，从恢复的 registry 中筛出「终态 + 未 claim」任务 → format → offer → 该轮第一步 drain 交付。持久化字段覆盖度为验证项（若不覆盖 notified，则退化为「终态即补投」+ TaskOutput claim 事后去重）。

## 7. 与 ZCode 的既定差异（记录在案）

| 差异 | 原因 |
|---|---|
| 通知不持久化（ZCode 落 ledger session_input 且可收口为 discarded） | 通知为瞬态；崩溃靠 §6 对账补投；v1 从简 |
| 无 branch generation 陈旧过滤 | 任务按 session 归属，无分支回退概念 |
| 通知不经独立 runtime command queue | 策略树 + begin 仲裁 + launchGate 即调度器 |
| subagent_tokens 可能缺省 | SubAgentResult 暂无 token 统计，usage 段按可用字段裁剪 |
