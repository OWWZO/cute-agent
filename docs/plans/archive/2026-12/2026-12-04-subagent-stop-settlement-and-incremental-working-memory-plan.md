---
title: 子 Agent 停止收口与工作记忆增量投影修复计划
type: plan
status: implemented
owner: wwz
created: 2026-12-04
last_reviewed: 2026-12-06
scope: Cute-agent / TaskStop · run 终态结算 · 工作记忆增量投影 · 停止原因码 · 孤儿看门狗
supersedes:
superseded_by:
---

# 子 Agent 停止收口与工作记忆增量投影修复计划

> 2026-12-22 计划审计确认已完成，归档。

给实现 Agent 使用。目标是把“停止”从“杀线程、让死者自己写遗书”，改成
“立即杀线程、由没被杀的结算方写死亡证明”，同时把工作记忆从“run 结束时一次性快照”
改成“每步增量投影”，让中途停止最多只丢当前一步。

## 0. 一页结论

| 优先级 | 问题 | 修复方向 | 验收信号 |
| --- | --- | --- | --- |
| P0 | `TaskStop` 用 `future.cancel(true)` 中断子线程，收尾的 JDBC 写入被一起打断 | 停止改为“喊话 + 关资源 + 结算方记账”，不再中断 Agent 线程 | `TaskStop` 后 run 在秒级内必达终态 |
| P0 | 工作记忆只在 run 结束时 `persistTurn` 一次性写入 | 每个 ReAct step 边界增量 append，靠唯一键幂等 | 中途强杀后，前 N 步仍在库里 |
| P0 | `STOPPED` 的 `error_code` 为 NULL，前端只能显示“已暂停” | 终态必须带原因码：`TASK_STOP` / `USER_STOP` / `PARENT_CANCELLED` / `SERVER_RESTART` | 树形图能显示“被谁停的” |
| P0 | 用户 stop 和 `TaskStop` 是两套实现，行为不一致 | 收敛为 `RunCanceller.cancel(scope, reason)`，只有参数不同 | 两条入口共用同一套测试 |
| P1 | 停止后立刻发消息，被旧 run 吞成 guidance 或冻结 | `begin()` 忽略已取消 run；显式新消息永远开新 run | 停止后立刻发消息能立即开跑 |
| P1 | 父侧 `Agent` 工具行、`llm_invocation` 行可能永远停在 running | 结算时按 run_id 关闭该 run 名下所有未终态行 | 不存在 `run` 已终态但子行仍 running |
| P1 | 增量写失败或历史脏数据没有工作记忆 | 结算时兜底：从账本重放重建 | 只有账本也能恢复上下文 |
| P2 | 进程被杀后孤儿 run 无人收敛（启动对账已关闭） | 窄看门狗只扫“任务已终态、run 还 RUNNING” | 同 bootId 补结算，跨 bootId 标 `SERVER_RESTART` |
| P2 | 并发配额撞上限时模型只能靠 `TaskStop` 腾名额 | 配额拒绝时明确提示“等待现有子 Agent 结束”是合法出路 | 不再出现 `Agent → TaskStop → Agent` 抖动 |

## 1. 背景与问题

### 1.1 现场证据（2026-12-02 会话）

根会话 `session-1796213226380-7794`，父级子 Agent `sub_17a0f9bc3a6b429e`（run 3048，
20:07:41 → 20:30:01，201 次 LLM 调用 / 159 次工具调用）连续派发子 Agent，撞上
`MAX_ALIVE_AGENTS_PER_TREE = 8` 后开始用 `TaskStop` 回收名额。

| run | session | 结果 | 关键事实 |
| --- | --- | --- | --- |
| 3048 | `sub_17a0f9bc3a6b429e` | SUCCESS | 20:13:43 / 20:13:51 / 20:14:01 三次 `Agent` 均被拒：“单树同时存活子 Agent 已达上限 8” |
| 3054 | `sub_69ab151239c94712` | **status=0 RUNNING，finished_at=NULL** | 20:13:53.162 被 `TaskStop`；第 41 次 LLM 调用 20:13:53.188 `CANCELLED / BEFORE_FIRST_TOKEN` |
| 3055 | `sub_34a41923fa384894` | **status=0 RUNNING，finished_at=NULL** | 20:14:06.836 被 `TaskStop`；第 3 次 LLM 调用 20:14:06.850 `CANCELLED / BEFORE_FIRST_TOKEN` |
| 3057 | `sub_1296fef1ca6c461e` | status=4 STOPPED，**error_code=NULL** | 20:29:43.459 被 `TaskStop`；父侧 `Agent` 工具行 29746 至今 `status=0` |
| 3059 | `sub_f2a9f2d2545644b2` | SUCCESS | 3057 的孙 Agent，父被停后继续跑到 20:30:56，成为孤儿 |
| 3062 | `sub_34a41923fa384894` | SUCCESS | 20:21:28 用户手动重新进入子会话，`trigger_source=user`，83 次 LLM / 85 次工具 |

工作记忆侧：

- `sub_34a41923fa384894` 只有 turn 5096（run 3062，138 条消息）；
  **run 3055 没有任何 working memory 行**。
- `sub_1296fef1ca6c461e` 有 turn 5097（run 3057，18 条消息），写入时间 20:29:43.491，
  比 run 被标 STOPPED（20:29:43.532）早 41ms——属于“刚好赶上”，不是设计保证。

### 1.2 日志证据

run 3055 的死亡链（`data/log/log_info.log` 与 `log_error.log`）：

```text
20:14:06.836  TaskStop(agent_id=34a41923fa384894)
20:14:06.850  invocation 21976 CANCELLED / BEFORE_FIRST_TOKEN
20:14:06.858  ReactImplAgent - react think cancelled
20:14:06.859  SocketException: Closed by interrupt
20:14:06.860  MainHikariPool - Interrupted during connection acquisition
20:14:06.860  SessionWorkingMemoryServiceImpl - persistTurn failed
20:14:06.873  ExecutionLedgerRunSupport - finish run ledger failed, retrying without timeline
20:14:06.873  ExecutionLedgerRunSupport - finish run fallback failed
20:14:06.876  BackgroundSubAgentExecutor - background sub-agent ledger settle failed
20:14:06.877  BackgroundSubAgentExecutor - background sub-agent ledger fallback failed
20:14:06.877  persist session inbox background notification failed
```

run 3054 在 20:13:53 复现同一套链路。

### 1.3 当前代码状态

- `RuntimeBackgroundTaskRegistry.stop()`（`RuntimeBackgroundTaskRegistry.java:617`）：
  置 `STOPPED` → `cancellation.cancel(REASON_TASK_STOP)` → `future.cancel(true)` → `persist(task)`。
- `SubAgentRunner` finally（`SubAgentRunner.java:687`）：
  `ExecutionLedgerRunSupport.finishRun(childContext, status, summary, null, null)`，
  **errorCode / errorMsg 恒为 null**。
- `ExecutionLedgerRunSupport.finishRun()`（`ExecutionLedgerRunSupport.java:88`）：
  主写入失败后走 `compensateAfterRollback` → `finishRunWithoutTimeline`，
  **仍在同一线程执行，中断标记未清**，Hikari 取连接直接抛 `InterruptedException`。
- `SubAgentRunner.persistSubWorkingMemory()`（`SubAgentRunner.java:1088`）：
  只在终态路径调用，落库的是 `exportWorkingMemoryDelta()` 的累计增量。
- `BaseAgent.exportWorkingMemoryDelta()`（`BaseAgent.java:966`）：
  用 `context.getWorkingMemoryMessages().size()` 作为前缀边界，**非破坏性**。
- `SessionWorkingMemoryServiceImpl.persistTurn()`（`SessionWorkingMemoryServiceImpl.java:103`）：
  按 `request_id` 幂等；turn 不存在才插入。
- `SessionWorkingMemoryServiceImpl.replaceReadyProjection()`（`:157`）：
  会把该 session+scope 下所有 READY turn 置为 status=2，再插入新的 compaction turn。
- 表结构已支持增量：`uk_wm_msg_turn_seq (turn_id, seq_no, deleted)` 唯一键，
  `origin_message_key` 去重键。**不需要新增列。**
- `BackgroundRunReconcileConfiguration` 的 `reconcile-on-start=false` 已开启，
  孤儿 run 目前不会被自动收敛。

## 2. 根因

### 2.1 终态写入挂在 worker 线程上

`stop()` 用线程中断实现“立即停止”。中断是无差别打击：worker 线程上任何阻塞中的
`Socket.read`、`SynchronousQueue.poll`、JDBC 读都会被打断。收尾写入恰好也在同一个线程，
于是“主写入失败 + 兜底也失败”，run 永久停在 RUNNING。

这不是偶发：只要停止动作发生在收尾窗口内，就必然复现。

### 2.2 工作记忆只在 run 结束时快照

一个跑 10 分钟、50 步的子 Agent，这 50 步的完整上下文只存在于 JVM 堆里，
数据库一行都没有。线程一死，整轮记忆归零。

这是与账本不一致的地方：账本每步都写（llm/tool invocation 先写后做），
工作记忆却是最后一次性抄写。

### 2.3 停止原因码缺失

`SubAgentRunner` 的 finally 恒传 `null, null`，所以 STOPPED 无法区分
`TASK_STOP`（父 Agent 停的）、`USER_STOP`（用户停的）、`PARENT_CANCELLED`（父 run 连带）。
前端和树形图只能显示笼统的“已暂停”。

### 2.4 并发配额把模型逼向 TaskStop

`SubAgentTreeLimits`：`MAX_ALIVE_AGENTS_PER_TREE=8`、`MAX_DIRECT_CHILDREN=5`、
`MAX_AGENTS_PER_TREE=20`、`MAX_DELEGATION_DEPTH=3`。

`Agent` 工具撞上限是硬失败，没有“排队等名额”的选项，于是模型只能
`Agent → 被拒 → AgentList → TaskStop → Agent`。159 次工具调用里有相当一部分消耗在这上面，
而每一次 `TaskStop` 都在触发 2.1 的缺陷。

## 3. 目标与非目标

### 3.1 目标

- **G1 终态必达。** 任何停止方式（TaskStop / 用户 stop / 父 run 连带 / 进程死亡）
  在有限时间内都能得到确定终态，不再出现永久 RUNNING。
- **G2 原因可查。** 终态必须带 `error_code`，前端与树形图能显示停止来源。
- **G3 记忆有界丢失。** 中途停止最多丢“当前正在执行的那一步”，已完成步骤不丢。
- **G4 停止不变慢。** 用户点停止仍然毫秒级生效，结算异步补记录。
- **G5 幂等可重入。** 正常收尾、停止结算、看门狗三条线可以重复执行同一套逻辑，
  不产生重复行、不互相覆盖。
- **G6 兜底可恢复。** 增量写彻底失败时，能从账本重放恢复工作记忆。

### 3.2 非目标

- 不做“协作式取消等待”：停止按钮不允许等待 ReAct 到达下一个检查点。
- 不重开全量启动对账：只做窄不变式扫描。
- 不保证内存中瞬时状态可恢复（未完成 token、半个工具参数、写一半的文件）。
- 不改变 `MAX_ALIVE_AGENTS_PER_TREE` 等配额数值。

## 4. 设计契约

### C1：执行与记账分离

worker 只负责执行，不再作为终态的唯一写入者。终态由“拥有该 run 的结算方”写。

### C2：账本是唯一事实来源

跨线程需要的信息必须在副作用之前落库。现有账本已满足；工作记忆需要补齐。

### C3：工作记忆是增量投影，不是结束时快照

- 一个逻辑 run 对应一个可读 turn（compaction 会接管当前 turn，见 Step 1.4）。
- 每个 step 结束追加该步新增消息。
- 幂等由 `uk_wm_msg_turn_seq (turn_id, seq_no, deleted)` 保证。

### C4：结算幂等

所有终态写入使用条件更新（`WHERE status=0 AND finished_at IS NULL`），
重复执行不改变结果。

### C5：停止是三个动作，不是“杀线程”

停止不是对线程执行动作，而是三个彼此独立的动作：

1. **喊一声**：置取消信号（`RUNNING → CANCELLING` + reason），
   循环在检查点看到后不再发起新工作。
2. **关火**：撤销它正在占用的资源（LLM 流 / HTTP 连接 / 沙箱进程），
   阻塞中的调用立刻失败返回，线程自然醒来。
3. **记账**：由结算方立刻写入终态，不等 worker。

**逻辑线程永远不被中断。** 中断只允许出现在“资源句柄”上，
不允许出现在 Agent 线程上。

### C6：三个插头

| 插头 | 拔不拔 | 原因 |
| --- | --- | --- |
| 逻辑线程（Agent 线程） | ❌ 永远不拔 | 它正在写账本，拔了就数据不一致 |
| 资源（流 / 连接 / 进程） | ✅ 立即拔 | 这才是“停止”真正生效的地方 |
| 等待（等它退出） | ✅ 到点就不等 | 但不砸机器，结果作废即可 |

### C7：停止速度与记录完整性解耦

- 用户可见的“已停止”：取消路径广播事件，毫秒级。
- worker 唤醒：资源一断立刻返回，毫秒级，不依赖检查点。
- 数据库终态：结算线程写，与 worker 是否退出无关。

## 5. 实施步骤

### Step 1：工作记忆每步增量投影（主链路）

#### 1.1 新增增量接口

在 `SessionWorkingMemoryService` 增加：

```java
boolean appendTurnMessages(String sessionId,
                           String memoryScope,
                           String requestId,
                           Long runId,
                           String entryAgent,
                           List<Message> messages);
```

实现规则：

1. 查 `(sessionId, memoryScope)` 下 `status=1` 且 `turn_seq` 最大的 turn；
   没有则创建（`turn_seq = max+1`）。
2. `seq_no` 从该 turn 的 `message_count` 开始递增。
3. 调 `batchInsertMessages`；把 mapper 改成 `INSERT IGNORE`
   （或 `ON DUPLICATE KEY UPDATE id = id`），保证重试安全。
4. 成功后更新 `message_count`、`token_estimate`、`finished_at`。

> turn 创建时直接置 `STATUS_READY(1)`，不要用 `STATUS_BUILDING(0)`。
> 原因：`selectReadyBySessionIdAndScope` 只读 `status=1`，如果增量 turn 长期是 BUILDING，
> 中途崩溃后 resume 反而读不到已落库的部分记忆。语义上“可读”比“已完成”更重要。

> 为什么用“最新 READY turn”而不是“本 run 自己的 turn”：
> mid-run compaction 会调用 `replaceReadyProjection`，把当前 run 的 turn 置为 status=2，
> 并新建一个 `compaction` turn。用“最新 READY”规则，后续追加自然落到新 turn，
> 不需要在 agent 里维护 turn 身份。

#### 1.2 在 step 边界调用

`BaseAgent.run()`（`BaseAgent.java:354`）在 `results.add(step())` 之后追加：

```java
persistStepWorkingMemory(currentStep);
```

实现要点：

- 取 `exportWorkingMemoryDelta()`；为空直接返回。
- 调 `appendTurnMessages(...)`。
- 成功后执行 `context.setWorkingMemoryMessages(new ArrayList<>(memory.getMessages()))`，
  把“已持久化前缀”推进到当前位置；这样下一 step 的 delta 只包含新增消息。
- 失败只 `log.warn`，**不阻断 ReAct 循环**；当前步由结算兜底补写。
- `LtmMemoryGuard.isSideEffectsDisabled(context)` 为 true 时跳过（与现有 guard 一致）。

#### 1.3 run 结束不再整轮重写

- `ReactTurnCloseSupport.persistWorkingMemory()`（`ReactTurnCloseSupport.java:130`）
  改为调用同一个 `appendTurnMessages`，保留其后的 inbox ack 逻辑。
- `SubAgentRunner.persistSubWorkingMemory()`（`SubAgentRunner.java:1088`）
  同样改为调用 `appendTurnMessages`；保留 `settleConsumedInboxItems` 与
  `releaseInboxClaims` 的现有行为。
- 因为 `appendTurnMessages` 幂等，正常结束时通常是一次空操作（最后一步已在 step 边界写入）。

#### 1.4 compact 后的行为

`compactWorkingMemoryIfNeeded()`（`BaseAgent.java:990`）已经把
`context.setWorkingMemoryMessages(compacted)`（`:1030`），前缀水位线天然重置。
`replaceReadyProjection` 会新建 `compaction` turn，后续追加按“最新 READY”规则落到它上面。

需要补一条测试锁住这个行为：compact 之后继续追加，`loadReadyMessages` 仍能读到
“压缩快照 + 后续新增”，不出现旧 turn 复活或重复。

#### 1.5 不新增字段

复用 `context.getWorkingMemoryMessages()` 作为“已持久化前缀”水位线，
与 `exportWorkingMemoryDelta()` 现有语义一致，不需要新增 `AgentContext` 字段。

### Step 2：统一取消原语与结算方写终态

#### 2.1 为什么必须统一

用户 stop 和 `TaskStop` 语义相同，只是三个参数不同：

| 参数 | 用户 stop | `TaskStop` |
| --- | --- | --- |
| 谁触发 | 人 | 父 Agent |
| 停多大范围 | 整棵 run 树 | 一个子 Agent（或它的子树） |
| 原因码 | `USER_STOP` | `TASK_STOP` |

现在分叉的唯一实质原因是：一个手里只有 `requestId`（只能发信号），
另一个手里有 `Future`（顺手 `cancel(true)` 拔了插头）。

统一后只有一份实现，差异全在参数。

#### 2.2 统一入口

```java
public interface RunCanceller {
    CancelResult cancel(CancelRequest request);
}

public record CancelRequest(CancelScope scope,
                            CancelReason reason,
                            String sessionId,
                            String requestId,
                            String agentId) {}

public enum CancelScope { ROOT, AGENT, SUBTREE }
public enum CancelReason { USER_STOP, TASK_STOP, PARENT_CANCELLED }
```

三个调用点：

```java
// 前端 /stop
canceller.cancel(new CancelRequest(ROOT, USER_STOP, sessionId, requestId, null));

// TaskStopTool
canceller.cancel(new CancelRequest(AGENT, TASK_STOP, null, null, agentId));

// 父 run 收尾
canceller.cancel(new CancelRequest(ROOT, PARENT_CANCELLED, sessionId, requestId, null));
```

`cancel()` 内部只做三件事，然后立即返回：

1. **喊一声**：`scope.cancel(reason)`，`RUNNING → CANCELLING`，按 scope 传播。
2. **关火**：遍历该 scope 下注册的资源句柄，逐个 `abort()`。
3. **记账**：`settlementExecutor.submit(runId, outcome)`。

**不调用 `future.cancel(true)`。**

#### 2.3 资源句柄

```java
public interface AbortHandle {
    void abort();   // 必须非阻塞
}
```

注册点：

| 资源 | 注册位置 | abort 动作 |
| --- | --- | --- |
| LLM 流 | `StreamResponseHandler.armStream`（已存在） | `completeExceptionally(LlmCancelledException)` + `streamCall.cancel()` |
| 非流式 LLM | `LLM.abortOnRunCancel`（已存在） | `future.cancel(true)`（作用于 LLM 请求 future，不是 Agent 线程） |
| 工具 HTTP | 新增 | `request.abort()` |
| 沙箱命令 | 新增 | `kill(processId)` |

> `LLM.abortOnRunCancel` 里的 `cancel(true)` 作用于 **LLM 请求的 future**，
> 不是 Agent 线程，属于合法的资源级中断，保留。

#### 2.4 结算服务

```java
public interface RunSettlementService {
    void settle(long runId, SettlementOutcome outcome);
}

public record SettlementOutcome(int status, String errorCode, String errorMsg, String summary) {}
```

`settle` 按顺序执行，每步独立幂等：

1. 条件更新 run：`WHERE id=? AND status=0` → 目标状态 + `finished_at` + `error_code` + `error_msg`。
2. 关闭该 run 名下所有 `status=0` 的 `ai_agent_tool_invocation` 与
   `ai_agent_llm_invocation` 行。
3. 按 task 行的 `parent_tool_use_id` 关闭父侧 `Agent` 工具行。
4. 确认工作记忆（有就跳过；没有则走 Step 3 重放）。
5. 释放 inbox claim（`releaseClaims`）。
6. 更新 `ai_agent_dialogue_session` 状态与计数。
7. 发终态通知（复用 `BackgroundSubAgentExecutor.notifyCompletion` 的现有路径）。

#### 2.5 结算执行器

独立线程池，**不接受外部中断**：

- 固定大小（建议 2），`ThreadPoolExecutor` + 有界队列。
- 提交的 `Runnable` 在执行前显式 `Thread.interrupted()` 清标记，
  保证任何上游残留的中断状态不影响 JDBC。
- 拒绝策略：`CallerRuns`，保证不会静默丢弃结算任务。

#### 2.6 停不下来怎么办

不是中断，而是“不等了”：

1. 到 deadline（建议 2s）worker 仍未退出。
2. `future.cancel(false)`（**不中断**）。
3. 标记 `abandoned`，计数 + 告警。
4. 它将来返回的结果，由 2.7 的围栏丢弃。

#### 2.7 结果围栏（完整版，可后置）

每个 run 持有单调递增的 `epoch`；所有回写携带 epoch：

```java
if (writeEpoch != run.currentEpoch || run.isTerminal()) {
    drop();
}
```

有围栏之后，“线程还在跑”就不再是正确性问题，只是一个资源问题。

#### 2.8 改完之后的完整流程

```text
入口 A：前端 POST /stop
入口 B：父 Agent 的 TaskStop 工具
                    │
                    ▼
        RunCanceller.cancel(scope, reason)
                    │
      ┌─────────────┴─────────────┐
      │ 1. 喊一声：置取消信号        │
      │ 2. 关火：撤销资源句柄        │
      │ 3. 记账：提交结算任务        │
      │ 4. 立即返回，不等 worker     │
      └─────────────┬─────────────┘
                    │
        ┌───────────┴───────────┐
        ▼                       ▼
   结算线程                   worker 线程
   （独立、不被中断）          （不被中断）
        │                       │
   写 run 终态              被资源撤销唤醒
   关未终态行               检查点退出
   确认工作记忆             finally 尝试写
   释放 inbox               → 条件更新挡住
   发通知                  → epoch 挡住
        │                       │
        └───────────┬───────────┘
                    ▼
            前端 / 树形图读终态
```

两个入口只有参数不同，之后完全一致。

#### 2.9 worker finally 降级

`SubAgentRunner` 的 finally 改为：

- 调 `settlement.settle(...)`（同步或提交均可），传入明确原因码：
  `childContext.isRunCancelled()` 时按 `getRunCancelReason()` 映射
  `task_stop` → `TASK_STOP`、用户 stop → `USER_STOP`、父 run 取消 → `PARENT_CANCELLED`。
- 保留 best-effort 语义：失败只 warn，不再视为唯一写入路径。

#### 2.10 取消后立刻发消息的竞态

**现状**：

- `ActiveAgentRunRegistry.begin()` 在 `bySessionId` 里看到另一个 requestId 且
  `byRequestId` 仍存在时，抛 `AgentConcurrentRunException`。
- `AgentIngressApplicationService.submitNewTurn` 捕获后，同会话同协议的新 turn
  会被转成 guidance inject。
- `AgentRunInjectApplicationService.injectThroughInbox` 在
  `isAutoWakePaused=true`（session.status=STOPPED 或存在 HELD 消息）时把消息标 HELD，
  返回“消息已保留，需你确认后继续”。
- 结果：停止后立刻发消息，旧 run 还没退出时，新消息被吞成 guidance 并冻结；
  旧 run 若永久卡住（如 3055），之后每条消息都会被吞。

**改法**：

1. `ActiveAgentRunRegistry.begin()`：若 `bySessionId` 指向的 run 的
   `cancellation.isCancelled()` 为 true，视为不活跃，允许新 requestId 接管 session 映射。
   旧 run 的 `end()` 使用 `bySessionId.remove(sid, rid)`，不会误删新映射。
2. `AgentIngressApplicationService`：显式用户新消息（`type=NEW_TURN`）遇到已取消的
   活跃 run 时，**不走 guidance 转换**，直接允许开新 run。
3. 冻结规则收窄：`holdPendingUserMessages` 只作用于“停止前已排队的消息”和
   “后台通知”；用户停止后显式发送的新消息不冻结。

**不变式**：同一 session 同时最多一个“未取消”的 run；已取消的 run 可以与新 run 并存，
但它的写入会被 epoch 围栏丢弃。

**明确的产品规则**：

| 消息来源 | 停止后怎么处理 |
| --- | --- |
| 停止之前就排队的消息 | 冻结，等用户确认 |
| 停止之后用户显式发送的新消息 | **立刻开新 run**，不冻结、不转 guidance |
| 后台子 Agent 的完成通知 | 冻结，等用户确认 |

### Step 3：兜底重放（只在必要时）

结算时判断：该 run 是否存在任何 `working_memory_turn`（`run_id = ?`）。

- **存在** → 跳过，增量写已经覆盖。
- **不存在** → 从账本重放：
  1. 读 `ai_agent_dialogue_run.query_text` 作为首条 user 消息。
  2. 按 `invocation_seq` 读 `ai_agent_llm_invocation`，取 `response_text`、
     `reasoning_content`、`tool_call_count` 重建 assistant 消息。
  3. 按 `dispatch_index` 读 `ai_agent_tool_invocation`，取 `tool_call_id`、
     `tool_name`、`input_json`、`tool_result`、`status` 重建 tool 消息。
  4. 调 `appendTurnMessages` 写入；轮次键用 `requestId + ":run:" + runId`，
     与 `SubAgentRunner.memoryTurnRequestId()` 保持一致。

重放是**推导**，只用于历史脏数据和增量写彻底失败的场景，不作为主链路。

### Step 4：窄看门狗

定时任务（建议 60s），只扫一条不变式：

```sql
SELECT r.id, r.request_id, t.status AS task_status
FROM ai_agent_dialogue_run r
JOIN ai_agent_background_task t ON t.child_request_id = r.request_id
WHERE r.status = 0
  AND t.status IN ('completed', 'failed', 'stopped', 'lost')
```

> 注意 `ai_agent_background_task.status` 是字符串列（`running` / `completed` /
> `failed` / `stopped` / `lost`），不是数字状态码，不要和 `dialogue_run.status` 混用。

处理规则：

- `r.boot_id = currentBootId` → 说明是本进程漏结算，调 `settle(...)` 补一次。
- `r.boot_id <> currentBootId` → 进程死过，标 `SERVER_RESTART`。

需要新增列 `ai_agent_dialogue_run.boot_id varchar(64)`，在 `initializeRun` 时写入当前启动标识。

> 这条看门狗**只补“任务已终态但 run 还 RUNNING”**，不做全量启动扫描，
> 避免重蹈“所有孤儿一律 SERVER_RESTART”的覆辙。

### Step 5：存量数据清理（一次性，不自动执行）

- run 3054、3055：按 Step 3 重放工作记忆 → 结算为 `STOPPED / TASK_STOP`。
- 工具行 29746（`run_id=3057`，`Agent`）：结算为 `STOPPED`。
- 清理脚本先备份相关行，执行前后各查一次计数。

## 6. 验证方式

### 6.1 单元 / 集成测试

| 测试 | 断言 |
| --- | --- |
| `WorkingMemoryIncrementalAppendTest` | 每步 append 后行数递增；重复调用不产生重复行 |
| `WorkingMemoryCompactRewriteTest` | compact 后追加落到新 turn；`loadReadyMessages` 读到压缩快照 + 新增 |
| `RunSettlementOnTaskStopTest` | `TaskStop` 后 run 终态为 STOPPED、`error_code=TASK_STOP`、`finished_at` 非空 |
| `RunSettlementIdempotentTest` | 连续调用 `settle` 两次，结果一致、无重复行 |
| `RunSettlementClosesChildRowsTest` | 结算后该 run 名下 tool/llm 行不再有 `status=0` |
| `CancelDoesNotInterruptAgentThreadTest` | 停止后 Agent 线程的中断标记仍为 false；账本写入成功 |
| `CancelScopeTest` | `ROOT` 传播到孙；`AGENT` 只停目标，不影响孙 |
| `CancelledRunDoesNotBlockBeginTest` | 已取消的 run 不阻止同 session 的新 run 注册 |
| `CancelThenImmediateNewTurnTest` | 停止后立刻提交新 turn，新 run 创建成功，旧 run 终态为 STOPPED |
| `ExplicitNewTurnNotHeldTest` | 停止后显式新消息不被冻结、不转 guidance |
| `WorkingMemoryReplayTest` | 只有账本、没有 WM 行时，能重建出等价消息序列 |
| `WatchdogBootIdTest` | 同 bootId 补结算；跨 bootId 标 `SERVER_RESTART` |

### 6.2 手工验收

1. 启动一个会派发多个子 Agent 的会话，触发并发上限。
2. 在子 Agent 运行中调用 `TaskStop`。
3. 立即查三张表：

```sql
SELECT id, status, finished_at, error_code FROM ai_agent_dialogue_run WHERE id = ?;
SELECT id, status, finished_at FROM ai_agent_tool_invocation WHERE run_id = ? AND status = 0;
SELECT id, request_id, message_count FROM ai_agent_working_memory_turn WHERE run_id = ?;
```

期望：run 已终态、无残留 running 行、工作记忆有前 N 步。

4. 用 `SendMessage` 唤醒该子 Agent，确认它能读到停止前的上下文继续工作。

### 6.3 数据库断言

```sql
-- 不应存在：run 已终态但子行仍 running
SELECT r.id, ti.id
FROM ai_agent_dialogue_run r
JOIN ai_agent_tool_invocation ti ON ti.run_id = r.id AND ti.status = 0
WHERE r.status <> 0;

-- 不应存在：同 bootId 内 run 永久 RUNNING 且 task 已终态
SELECT r.id
FROM ai_agent_dialogue_run r
JOIN ai_agent_background_task t ON t.child_request_id = r.request_id
WHERE r.status = 0
  AND t.status IN ('completed', 'failed', 'stopped', 'lost')
  AND r.boot_id = :currentBootId;
```

## 7. 风险与回滚

| 风险 | 影响 | 缓解 |
| --- | --- | --- |
| 每步写增加 DB 压力 | 高频 step 会话写入变多 | 只写 delta、批量插入、单步 1–3ms |
| “最新 READY turn”规则依赖 compaction 行为 | compaction 改动会让追加落到错误 turn | 用 `WorkingMemoryCompactRewriteTest` 锁住 |
| 结算线程与 worker 并发写同一 run | 互相覆盖 | 条件更新 + 唯一键，先到先得 |
| 结算线程池被打满 | 停止后记录延迟 | 有界队列 + `CallerRuns`，不丢任务 |
| 工具不响应 abort 句柄 | 线程迟迟不退出 | deadline 后 `cancel(false)` + 标记 `abandoned` + 告警；不中断 Agent 线程 |
| 取消后新旧 run 短暂并存 | 两个 run 同时写同一 session | 旧 run 已被取消，写入由 epoch 围栏丢弃；新 run 使用新的 turn |
| `boot_id` 列新增 | 需要迁移 | 允许 NULL，历史行按“未知 boot”处理，不误判 |

回滚开关：

- `autobots.agent.working-memory.incremental-enabled=false` → 退回“结束时一次性快照”。
- `autobots.agent.run-settlement.async-enabled=false` → 结算回到 worker 线程同步执行。

两个开关独立，便于分批灰度。

## 8. 文档影响

代码落地后需要同步更新：

- `CLAUDE.md` 中关于 Execution Ledger 与 working memory 的契约描述。
- `docs/AGENT-DOC-ENTRY.md` 的文档索引（如果新增了运行态文档）。
- 本文件状态从 `planned` 改为 `implemented`，并在文末追加“实施记录”。

## 9. 明确不做

- 不把 `TaskStop` 改成“等 ReAct 到下一个检查点再退出”。
- **不中断 Agent 逻辑线程。** 中断只允许作用于资源句柄（LLM 请求 future、
  HTTP 连接、沙箱进程），不允许作用于正在写账本的 Agent 线程。
- 不在 worker 的 finally 里清中断标记后重试——线程可能根本没有 finally。
- 不重开全量启动对账。
- 不让“正常收尾”和“停止结算”走两套独立实现。
- 不为工作记忆新增表或新增列。

## 10. 实施记录

### 2026-12-05 第一批：2.10 取消后立刻发消息

已完成：

- `ActiveAgentRunRegistry.begin()`：`bySessionId` 指向的 run 若
  `cancellation.isCancelled()`，视为不活跃，允许新 requestId 接管 session 映射；
  旧 run 的 `end()` 仍用 `bySessionId.remove(sid, rid)`，不会误删新映射。
- `AgentIngressApplicationService.submitNewTurn()`：遇到 `AgentConcurrentRunException`
  且被指向的活跃 run 已取消时，重试一次提交（`retriedAfterCancelled` 保证只重试一次），
  不再转成 guidance inject；仍活跃的并发 run 保持原有 guidance/409 行为不变。

验证：

- `ActiveAgentRunRegistryTest#cancelledRunReleasesSessionForNewRun`（domain，通过）
- `AgentIngressApplicationServiceTest#newTurnAfterCancelledRunStartsNewRunInsteadOfGuidance`（case，通过）

行为变化：用户点停止后立刻发消息，不再被吞成 guidance 冻结，会直接开新 run；
旧 run 的终态写入由 run 行自身的终态守卫挡住，不会覆盖新 run 的会话状态。

### 2026-12-05 第二批：Step 1 工作记忆每步增量

已完成：

- `SessionWorkingMemoryService.appendTurnMessages(...)`：追加到
  `(sessionId, memoryScope)` 下 `turn_seq` 最大的 READY turn；不存在则创建，
  创建即 `STATUS_READY`。`seq_no` 从 `MAX(seq_no)+1` 续写，不依赖可能滞后的
  `message_count`。
- `working_memory_message_mapper.xml` 改为 `INSERT IGNORE`，重试同一段消息
  不会产生重复行；turn 统计用 `GREATEST` 更新，重试不会把计数改小。
- 同一 `(sessionId, memoryScope)` 的追加与压缩替换共用 64 段固定锁，
  避免旧 run 收尾与新 run 并发追加时把两段消息算到同一段 `seq` 上。
- `BaseAgent.run()` 在 `results.add(step())` 之后调用 `persistStepWorkingMemory()`；
  成功后把 `context.workingMemoryMessages` 推进到当前位置，下一 step 只写增量。
- `ReactTurnCloseSupport.persistWorkingMemory()` 与
  `SubAgentRunner.persistSubWorkingMemory()` 改走同一个 `appendTurnMessages`，
  run 结束时的写入退化为幂等空操作。
- `CuteRuntimeDependencies` 增加可选的 `SessionWorkingMemoryService`，
  `BaseAgent` 通过它落库，不引入 Spring 容器全局访问。

验证：

- `SessionWorkingMemoryIncrementalAppendTest`（2 个用例，通过）：
  第二段 seq 接在已落库最大值之后；重复段（INSERT IGNORE 影响 0 行）不推进统计。
- `SessionWorkingMemoryServiceTokenEstimateTest`、`ResponsesHitlResumeIntegrationTest`、
  `SessionWorkingMemoryReplaceAtomicityTest` 通过。
- `ReactTurnCloseSupportTest`、`SubAgentResumeHardeningTest`、
  `RunControlCancellationChainTest`、`ReactEmptyCompletionTest` 通过。

附带修复：三个历史测试替身缺少 DAO 新增抽象方法的实现，导致测试源码无法编译
（`ExecutionLedgerReconcileRepositoryTest`、`SessionWorkingMemoryProviderStateIsolationTest`、
`ExecutionLedgerFixtureFactory`、`ResponsesHitlResumeIntegrationTest`），已补最小空实现。

### 2026-12-06 第三批：Step 2 统一取消与结算方写终态

已完成：

- 新增 `domain/agent/runtime/cancel/`：`CancelReason`、`CancelScope`、`CancelRequest`、
  `CancelResult`、`RunCanceller`、`DefaultRunCanceller`。
- `DefaultRunCanceller` 统一解析 `ROOT` / `AGENT` / `SUBTREE` 目标；`TaskStop` 按
  `agentId` 派生出的子会话 id 定位 run；只做“置取消信号 + 提交结算”，
  **不再调用 `future.cancel(true)`**。
- `RuntimeBackgroundTaskRegistry.stop()` 删除 `future.cancel(true)`：只把任务置
  `stopped`、触发取消令牌与资源 abort、落库并通知，Agent 逻辑线程由检查点自行退出。
- `TaskStopTool` 在 registry 停止每个任务后额外调用
  `RunCanceller.cancel(AGENT/SUBTREE, TASK_STOP)`，保证 run 有明确终态。
- 用户 stop 入口 `AgentRunStopApplicationService` 改走 `RunCanceller`（注入可选，
  为空时回退旧逻辑），与 `TaskStop` 共用同一套取消/结算路径。
- `SubAgentRunner` finally 在 `STOPPED` 时补 `error_code`：
  `task_stop` → `TASK_STOP`，其余父级取消 → `PARENT_CANCELLED`。
- 新增 `domain/agent/runtime/settlement/`：`SettlementRequest`、`RunSettlementService`、
  `DefaultRunSettlementService`。结算使用独立 2 线程池 + 有界队列 + `CallerRuns`，
  执行前显式 `Thread.interrupted()`，不继承 worker 的中断标记。
- 结算顺序：条件写 run 终态 → 关闭该 run 名下未终态 llm/tool 行 → 工作记忆重放
  （可选）→ 释放 inbox claim → 通知父任务；每步独立 try/catch，重复调用幂等。
- `BackgroundSubAgentExecutor.notifyTerminalTask(...)` 由结算方补发终态通知，
  并关闭父侧 `Agent` 工具行。
- `SettlementRequest.replayWorkingMemory` 明确区分两条路径：立即停止为 `false`
  （worker 可能还在收尾，抢先重放会重复追加）；看门狗/历史修复为 `true`
  （执行体已确认不在）。
- 回滚开关已接入：`autobots.agent.working-memory.incremental-enabled`（默认 true）
  控制是否每步增量投影；`autobots.agent.run-settlement.async-enabled`（默认 true）
  控制结算是否走独立线程池，关闭后回到同步 `settleNow`。
- 2.6 的 `abandoned` 计数/告警未单独实现：结算已不等待 worker，worker 迟到写入
  会被 run 终态 SQL 守卫挡住；2.7 的 epoch 围栏按计划标注为可后置，本次未启用。

验证（均通过）：

- `DefaultRunSettlementServiceTest`（3）：原因码、`finished_at`、子行关闭、重复结算幂等；
  立即停止路径（`replayWorkingMemory=false`）不触发工作记忆重放。
- `RunCancellerTest`（2）：统一入口按 scope 定位并提交结算。
- `BackgroundSubAgentCancelledSettlementTest`、`BackgroundSubAgentRunSettlementTest`、
  `AgentRunStopApplicationServiceTest`、`TaskStopGuardTest`、`TaskStopScopeTest`、
  `RunControlCancellationChainTest`。

### 2026-12-06 第四批：Step 3 兜底重放

已完成：

- 新增 `WorkingMemoryReplayService`：仅在目标 run 没有任何投影行时重放；
  若会话已有更新 run，则跳过，避免旧 run 内容追加到新 run 之后。
- 按 `invocation_seq` 重建 user/assistant/tool 消息，轮次键统一为
  `requestId + ":run:" + runId`；`IWorkingMemoryMessageDao.countByRunId()` 提供存在性判断。
- 结算、看门狗、历史修复共用该服务；立即停止路径不触发重放。

验证：

- `WorkingMemoryReplayServiceTest`（3）：缺失时重放、已有投影跳过、会话有更新 run 跳过。

### 2026-12-06 第五批：Step 4 窄看门狗

已完成：

- 迁移 `db/migrations/20261206_run_boot_id.sql`：`ai_agent_dialogue_run.boot_id`。
- `DialogueRun.bootId`、`BootIdProvider` / `BootIdProviderImpl`、
  `AgentExecutionRecorderImpl` 在 initializeRun 时写入当前启动标识，mapper 同步。
- `RunTaskMismatch` + `IExecutionLedgerReconcileRepository.queryRunsWithTerminalTask()`：
  只查“后台任务已终态（completed/failed/stopped/lost）但 run 仍 RUNNING”。
- `RunSettlementWatchdog`：默认 60s、批量 200；配置项
  `autobots.autoagent.run-settlement.watchdog-enabled/interval-ms/batch-size`。
  同 bootId 按任务终态补结算（completed→SUCCESS、stopped→STOPPED/TASK_STOP、
  failed→FAILED/TASK_FAILED、lost→FAILED/SERVER_RESTART）；跨 bootId →
  STOPPED/SERVER_RESTART。不再全量扫描、不再把所有孤儿一律写成服务重启。

验证：

- `RunSettlementWatchdogTest`（通过）。

### 2026-12-06 第六批：Step 5 存量清理

已完成：

- `db/migrations/20261206_cleanup_orphan_runs_3054_3055.sql`：执行前备份三张表，
  结算 3054/3055，关闭其子行与父侧工具行 29746，补 3057 的 `error_code`，
  并在执行前后输出计数。已在当前本机库实际执行成功（清理前 2 个 run / 1 个工具行，
  清理后 0 / 0）。
- `db/repair/RepairHistoricalRuns.java`：独立 JDBC 修复工具，不依赖 Spring Boot；
  对 3054 重放 67 条消息到 turn 5104；3055 因会话已有更新 run 3062 跳过；
  3057 因已有投影跳过。

说明：

- `HistoricalRunRepairTest` 保留为文档化入口，但本机 Spring Boot 版本混用导致
  `NoSuchMethodError: ApplicationEnvironmentPreparedEvent.getBootstrapContext()`，
  该测试无法在本机运行；这与本改动无关。实际存量修复使用上述独立 JDBC 工具完成。

最终验证：

- `mvn -o -pl Cute-agent-domain "-Dtest=DefaultRunSettlementServiceTest,RunCancellerTest,WorkingMemoryReplayServiceTest" "-Dskip.tests=false" test`：8/8 通过。
- `mvn -o -pl Cute-agent-app -am "-Dtest=RunSettlementWatchdogTest" ...`：通过。
- `mvn -q -o -DskipTests compile`：全项目编译通过。
