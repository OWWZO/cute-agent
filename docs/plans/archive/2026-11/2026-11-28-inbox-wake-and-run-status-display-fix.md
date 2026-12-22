# Inbox 重复唤醒与运行状态展示修复计划

> 2026-12-22 核查确认已实现/已被后续重构覆盖（文档状态未回填），归档。

## 1. 背景

最新会话 `session-1795839936510-9066` 中，主会话先完成了一轮正常任务，随后连续产生了 3 次自动唤醒 run，最后一次 run 又被服务重启对账成 `STOPPED / SERVER_RESTART`。

数据库现场显示：

- 主 run `2841`：12:25:39 → 12:35:22，状态 SUCCESS。
- 后台通知 inbox `55-59` 的 `source_run_id` 都是 `1795839938641-8051`，即主 run `2841`。
- 通知产生时间分布在 12:33:15 → 12:36:52，其中 3 条在主 run 结束前产生，2 条在主 run 结束后产生。
- 第一条自动唤醒 run `2847` 于 12:36:22 开始，确实在主 run 结束后。
- 后续 `2848`、`2849` 仍由同一批后台通知触发。
- `2850` 的一条 LLM invocation 无首 token，服务重启后由对账器补成 `TIMEOUT`，run 被收敛成 `STOPPED / SERVER_RESTART`。

排查时发现 inbox `55-59` 仍处于 `PENDING`、`delivered_at_ms = NULL`。为了让当前会话不再继续误触发 wake run，已手工把这 5 条改成 `DELIVERED` 并写入 `delivered_at_ms`；这是临时数据收口，不代表代码已修复。

## 2. 要修复的两个问题

### 2.1 Inbox 通知未及时 ACK，导致重复唤醒

当前链路是：

1. 后台任务完成时写入 `ai_agent_session_inbox`，状态 `PENDING`。
2. wake run 启动时通过 `claimPending` 认领，状态变 `CLAIMED`。
3. 消息注入 Memory 后，只在成功收口并落 working memory 时才 `ackDelivered`。
4. `onRunSettled` 又会调用 `releaseClaims`，把该 run 持有的 `CLAIMED` 放回 `PENDING`。

问题在于：

- 某条 wake run 即使已经把通知注入了模型上下文，只要没有走到 ACK，它仍会回到 `PENDING`。
- 下一轮 `onRunSettled` / `onInboxChanged` 会再次判定有可投递通知，继续拉起 wake run。
- 这会造成 `2847`、`2848`、`2849` 这种连续唤醒。

### 2.2 前端与树图把不同层的状态混成“已停止”

当前容易混淆的状态有两层：

- `llm_invocation.finish_reason = STOP`：某一次模型调用正常结束，没有继续请求工具。
- `dialogue_run.status = STOPPED`：整轮 run 被用户停止、任务停止或服务重启对账成停止。

最新会话中，一些子 Agent 的 `finish_reason = STOP` 被前端直观理解成“中途停止 / 已停止”，但它们对应的 `run.status` 实际是 SUCCESS，且 `error_code` 为空。

反过来，根 run `2850` 是真正的 `STOPPED / SERVER_RESTART`，应当显示“服务重启中断”，而不是笼统的“已停止”。

## 3. 修复目标

- 一条后台 inbox 通知最多触发一次 wake run。
- 通知被 wake run 取出并注入上下文后，立即变成 `DELIVERED`。
- 未成功消费的通知才允许回到 `PENDING`，等待下一次补投。
- 前端和树图能区分“模型本次调用结束原因”与“整轮 run 状态”。
- `finish_reason = STOP` 不再被展示成 run 的“已停止”。
- `SERVER_RESTART` 明确展示为“服务重启中断”。

## 4. 后端修复方案

### 4.1 唤醒前先认领通知

涉及文件：

`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskAutoContinuationApplicationService.java`

改动：

- 在 `dispatchWake(...)` 中生成 wake requestId 后、进入 `activeAgentRunRegistry.begin(...)` 前，调用 `SessionInboxPort.claimPending(...)` 认领本次 wake 对应的后台通知。
- 如果认领不到任何消息，则不派发 wake run。
- 把认领到的 inbox item id 集合写入 wake request 的上下文，供该 run 第一步注入和 ACK 使用。

注意：

- `claimPending` 已经是数据库行锁实现，可继续复用。
- 不要再让 wake run 第一步自行 claim 同一批消息，避免重复认领和重复 ACK。

### 4.2 消息注入 Memory 后立即 ACK

涉及文件：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java`

改动：

- 在 `drainBackgroundTaskNotificationsIntoMemory()` 中，后台通知成功写入 `memory` 后，立即调用 `SessionInboxPort.ackDelivered(...)`。
- ACK 使用当前 run 的 requestId 和已认领的 inbox item id。
- ACK 失败时记录 warn，并把这些 item 从“已消费”集合移除，交给收口或下一轮补投处理。

保留现有 `ReactTurnCloseSupport.persistWorkingMemory(...)` 中的 ACK 作为兜底；mapper 的 `ackDelivered` 只接受 `CLAIMED` 行，已经 `DELIVERED` 的通知不会重复 ACK。

### 4.3 收口释放改为只释放未消费 claim

涉及文件：

`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskWakeAdapter.java`

改动：

- `onRunSettled(sessionId, requestId)` 不再无条件调用 `releaseClaims(sessionId, requestId)`。
- 改为释放“本次 run 认领但未被注入/ACK”的 inbox item。
- 已经被注入并 ACK 的 item 保持 `DELIVERED`，不得回到 `PENDING`。

### 4.4 状态字段明确语义

涉及文件：

`Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/vo/ConversationSessionRespVO.java`

新增字段：

- `latestFinishReason`：最近一次 LLM invocation 的 `finish_reason`。
- `latestFailureStage`：最近一次 LLM invocation 的 `failure_stage`。

涉及文件：

`Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationHistoryController.java`

改动：

- `/sessions/{sessionId}/tree` 返回时补充 latest run 的 finish reason 与 failure stage。
- `status` 继续表示 latest run 的真实状态；没有 latest run 时才回退到 session 聚合 status。

## 5. 前端修复方案

### 5.1 状态类型与文案拆分

涉及文件：

`ui/src/services/agentConversation.ts`

改动：

- `ConversationSessionItem` 增加 `latestFinishReason`、`latestFailureStage` 字段。

涉及文件：

`ui/src/utils/sessionStatus.ts`

改动：

- 新增 `runDisplayStatus(status, latestErrorCode, latestFinishReason, latestFailureStage)` 或等价函数。
- 映射规则：

| 条件 | 展示 |
| --- | --- |
| `SUCCESS` + `finish_reason = STOP` | 已完成 |
| `STOPPED` + `USER_STOP` | 已停止 |
| `STOPPED` + `TASK_STOP` | 已停止 |
| `STOPPED` + `SERVER_RESTART` | 服务重启中断 |
| `TIMEOUT` + `BEFORE_FIRST_TOKEN` | 模型未响应 |
| `TIMEOUT` + `AFTER_FIRST_TOKEN` | 回复中断 |
| `FAILED` + `SERVER_ERROR` | 模型服务错误 |

关键约束：

- `finish_reason = STOP` 永远不要映射成“已停止”。
- 树图节点仍然优先使用 latest run status，不只看 session.status。

### 5.2 树图与详情展示

涉及文件：

`ui/src/components/agentTree/AgentTreeCanvas.tsx`

改动：

- 节点状态文案改用新的 `runDisplayStatus(...)`。
- `SERVER_RESTART` 显示“服务重启中断”。

涉及文件：

`ui/src/utils/chat/sessionTimelineChat.ts`

改动：

- timeline / replay 恢复 run 状态时，区分 `forceStop` 与 `finish_reason = STOP`。
- 不要把模型正常 STOP 自动写成 force stop。

建议详情区域展示两行：

- 运行状态：成功 / 已停止 / 超时 / 失败 / 服务重启中断。
- 模型结束原因：`STOP` / `TOOL_CALLS` / `LENGTH` / `timeout`。

## 6. 测试计划

### 6.1 后端测试

新增或扩展测试：

- wake run 认领一条后台通知后，通知注入 Memory 时立即 ACK。
- ACK 后再次调用 `onRunSettled`，通知不会回到 `PENDING`。
- 未消费的 claim 在 run 收口后仍会释放，避免 CLAIMED 死锁。
- 一条 inbox 通知只派发一次 wake run。

建议文件：

- `Cute-agent-app/src/test/java/org/wwz/ai/test/stream/SessionInboxStreamSettleTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/stream/BackgroundWakePortStreamSettleTest.java`

### 6.2 前端测试

新增或扩展 vitest：

- `status=STOPPED, latestErrorCode=SERVER_RESTART` 显示“服务重启中断”。
- `status=SUCCESS, latestFinishReason=STOP` 显示“已完成”，不显示“已停止”。
- `status=TIMEOUT, latestFailureStage=BEFORE_FIRST_TOKEN` 显示“模型未响应”。
- `status=TIMEOUT, latestFailureStage=AFTER_FIRST_TOKEN` 显示“回复中断”。

建议文件：

- `ui/src/utils/sessionStatus.test.ts`
- `ui/src/utils/chat/sessionTimelineChat.test.ts`

## 7. 验收标准

- 完成修复后，手造一条后台通知，主 run 结束后只产生 1 条 wake run。
- wake run 消费通知后，数据库中该 inbox item 为 `DELIVERED`，`delivered_at_ms` 非空。
- 树图中子 Agent 的 `finish_reason = STOP` 且 run 成功时显示“已完成”，不再显示“已停止”。
- 根 run 被服务重启对账后显示“服务重启中断”。
- 现有域测试和前端相关测试通过。
- 不提交 Git，保留工作区原有未提交改动。

## 8. 执行顺序

1. 先改 inbox claim / ACK / release 链路，止住重复唤醒。
2. 再补后端 VO 与查询字段，把 latest run 的诊断字段送到前端。
3. 然后改前端状态文案与树图显示。
4. 最后补测试并跑定向验证。
