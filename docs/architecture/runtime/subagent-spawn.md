---
title: 子智能体派生链路
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-22
verified_commit: working-tree
scope: domain + case + trigger + ui
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 子智能体派生链路

## 它解决什么问题

说明主 Agent 如何派生 Worker、子会话如何独立执行、后台任务如何回传结果并唤醒父会话。

## 证据基线

- 代码基线：working tree（未提交改动）
- 核对日期：2026-12-14
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/AgentDispatchTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/AgentOutputFormatter.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/AgentToolDescriptionBuilder.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRunner.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentLifecycle.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentReadyGate.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/BackgroundTaskNotificationFormatter.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/inbox/SessionInboxPort.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/inbox/MyBatisSessionInboxPersistence.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskAutoContinuationApplicationService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskUiSettlementAdapter.java`
- 关键数据表 / 事件字段：`ai_agent_background_task`（含 `total_tokens`）、`session_inbox`、`childSessionId`、`childRequestId`、`parentToolUseId`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/run/SessionInboxWakeAdapterTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/run/BackgroundTaskAutoContinuationSettlementTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/stream/BackgroundWakePortStreamSettleTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentDispatchTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/AgentDispatchContractTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentReadyGateTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/BackgroundAgentLedgerStatusTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/budget/RunBudgetWiringTest.java`
- 已知漂移：UI 结算与账本结算是两条路径；旧文档容易把二者当同一状态。

## 结论

子 Agent 不是父会话里的临时片段，而是有独立 session / run 的执行单元。工具出口统一按 ZCode 语义区分
前台完成 `completed` 与后台启动 `async_launched`；后台启动必须等子会话就绪后才返回 ACK。
后台结果先落 Session Inbox，再由唤醒适配器和自动续跑服务驱动父会话；UI 只应展示已确认的结算事件。

## 当前系统怎么做

```text
AgentDispatchTool
  → SubAgentRunner.launch
      ├─ run（前台）→ 返回 completed
      └─ start（后台）→ BackgroundSubAgentExecutor.submit
          → 子会话落库 + 身份绑定 + 广播 subagent_start
          → SubAgentReadyGate 放行 → 返回 async_launched
  → 子会话 / 独立 run
  → SessionInbox 持久化结果
  → 唤醒适配器
  → 父会话续跑或 UI 结算
```

## 代码证据表

| 对象 | 职责 |
|---|---|
| `AgentDispatchTool` | 解析参数并调用 `SubAgentRunner.launch`；不再自行分支后台提交 |
| `SubAgentRunner` | 统一派发入口；前台 `run` 返回 `completed`，后台 `start` 等 ready 后返回 `async_launched` |
| `SubAgentLifecycle` | 运行时身份快照（agentId / childSessionId / profile / startedAt / backgroundTaskId），不落临时文件 |
| `SubAgentReadyGate` | 子会话落库、身份绑定、`subagent_start` 广播完成后才放行后台 ACK |
| `BackgroundSubAgentExecutor` | 后台线程调度、任务表/Inbox/通知/UI 结算 |
| `SessionInboxPort` | 跨 run / 跨重启结果事实源 |
| `BackgroundTaskAutoContinuationApplicationService` | 空闲后唤醒父会话 |
| `MyBatisSessionInboxPersistence` | Session Inbox 的持久化实现 |
| `BackgroundTaskUiSettlementAdapter` | 把后台结算转成 UI 可见事件 |

## 主流程图

```text
父 Agent 调用派发工具
  → launch 按 run_in_background 选择 run 或 start
  → 后台 start：建立子会话与子 run → ready gate 放行 → 返回 async_launched
  → 子 run 独立执行
  → 结果写入 Session Inbox
  → 唤醒适配器读取结果
  → 父会话续跑或完成 UI 结算
  → 后台任务表/账本终态独立收口
```

## 状态机

| 状态 | 进入条件 | 退出条件 | 关键事实 |
|---|---|---|---|
| `dispatching` | 父工具调用派发 | 子 run 建立 | `parentToolUseId` |
| `ready` | 子会话落库、身份绑定并广播 `subagent_start` | 后台线程继续执行 | `SubAgentReadyGate` 放行，父工具收到 `async_launched` |
| `child_running` | 子 run 开始 | 子 run 终态 | `childSessionId`、`childRequestId` |
| `inbox_ready` | 结果落 Session Inbox | 被消费 | inbox 消息身份 |
| `parent_continuation` | 唤醒适配器触发 | 父 run 续跑完成 | 新父 requestId |
| `ui_settled` | UI 结算事件发出 | 前端展示 | 结算事件 |
| `tool_ack_completed` | 父 `agent` 工具返回 `completed` 或 `async_launched` | — | 工具调用账本行在此收口为成功 |
| `task_settled` | 后台任务进入 completed/failed/stopped | 通知与结算完成 | 独立任务表状态，不回写父工具调用行 |

## 数据表 / 事件字段

- `session_inbox`：后台结果事实源，跨 run / 跨重启保留。
- `ai_agent_background_task.total_tokens`：子 Agent 真实 token 用量（迁移 `20261214_background_task_total_tokens.sql`），无真实值时为空。
- `childSessionId` / `childRequestId`：子会话与子 run 身份。
- `parentToolUseId`：父子工具调用链关联键。
- `memoryScope`：子 Agent 使用独立 scope，不继承父工作记忆。

## 关键分支

1. 子 run 完成但父会话空闲：自动续跑服务负责唤醒。
2. 进程重启后结果仍在：从 Session Inbox 恢复，不依赖内存队列。
3. UI 结算成功但账本未结算：不能把 UI 状态当账本事实。
4. 子 Agent 产物归属：以 root session / parent scope 规则处理，避免串会话。

## 派发契约

- 输入 schema：`description` 与 `prompt` 必填，空 `description` 直接失败，不再用 `subagent_type` 或默认文案兜底；`subagent_type` 可选，有运行时 `SubAgentRegistry` 时由注册表动态生成稳定排序的 `enum`，省略时使用 `general-purpose`；`run_in_background` 可选。
- 同轮并行派发时，直接在同一次回复中调用多个 `agent`；每个调用只负责一个边界清晰、可独立交付的子任务。
- 不再限制单个父 Agent 的直系子节点数量，也不限制每棵树累计子 Agent 数量（旧的「每棵树最多 20 个 / 直属子级最多 5 个」配额已移除）；仍保留同树同时存活上限 10 与树深上限 2。超过上限、父 run 已取消、执行器拒绝或子会话落库失败时，`agent` 返回 `status: "failed"` + `error`（必要时带 `errorCode`），不返回 `async_launched`，也不留下 running 任务或候选身份。
- 累计配额改由 run 级预算兜底：`autobots.autoagent.run-budget.enabled=true` 时，父子共享同一个 `RunBudget` 实例；每次派发子 Agent 先预扣 `spawn-reservation-tokens`（默认 20,000），子任务结束在 `finally` 归还剩余预扣，预算不足返回 `TREE_BUDGET_EXHAUSTED`。预算耗尽属于「收尾」而非失败：已产出结论的 run 以 `STATUS_SUCCESS` 收口并记录 `errorCode=BUDGET_EXHAUSTED`。默认 `enabled=false`，不改变既有长任务行为。
- 前台成功返回 `status: "completed"`、`agentId`、`agentType`、`description`、`prompt`、`content: [{ type: "text", text }]`、`totalToolUseCount`、`totalDurationMs`，有真实数据时附 `totalTokens`。
- 后台成功等子会话就绪后返回 `status: "async_launched"`、`isAsync: true`、`agentId`、`backgroundTaskId`、`childSessionId`；模型文本走 ZCode 无文件分支，明确提示“启动后简报并结束本轮”。
- 不生成 `outputFile` / `canReadOutputFile`，不创建临时目录或 `metadata.json` / `output.txt` / `task.output`；后台状态只由任务表、Session Inbox、SSE 事件与前端投影承载。
- 后台 ACK 即工具调用完成：父工具调用账本行收口为成功，后台终态不回写或覆盖该行；历史旧协议行只读兼容。
- `send_message` 的 `to` / `summary` / `message` 均必填，返回 `status`、`messageId`、`agentId`、`delivery`（`queued` / `steered` / `resumed_background`）、`message`，续跑附 `taskId`；`task_stop` 模型面用 `oneOf` 表达 `agent_id`（子 Agent 的 `agentId`）或 `session_id`（shell 会话）恰好二选一，不增加 `not`，不暴露 `recursive`；旧会话学到的 `task_id` 仍作为 deprecated 兼容别名接受并记录 WARN 日志，schema 不再暴露；按 `agent_id` 查找与停止在同一锁内完成（`stopIfRunning`），避免查到旧 task 却停了新 run；`agent_list` 保留原能力，仅按需查询，不用于轮询等待。
- 未知工具返回 `UNKNOWN_TOOL` 结构化失败，不能返回 `null` 或静默当成功。执行前只做 trim、去末尾问号与显式 `ToolNameAliases` 旧名归一化；精确 canonical 名优先，旧名必须在 alias 表中显式登记且目标已注册并通过白名单，才允许执行；不再按大小写猜测或自动把 CamelCase 转成 snake_case。

## 身份生命周期

派发过程把身份分成三层：候选 `agentId` 只用于本次内存配额预占，不能进入工具结果；配额通过、子会话身份落库并绑定后才升级为已创建身份；只有运行中可指导或工作记忆可读取时，`send_message` 才允许指导或后台续跑。

创建前拒绝（配额、深度、父 run 停止、执行器拒绝、子会话落库失败、ready 前取消）统一返回 `status: "failed"` 与错误文本，不携带 `agentId`、`childSessionId`、`childRequestId`，也不在 registry 残留 running 任务。模型面不再出现 `ok` / `tool` / `agentCreated` / `resumable` / `retryable`；这些旧字段仅可能存在于历史只读数据。

完成通知使用无 `output-file` 的 ZCode `task-notification` XML：`<task-id>` 为 agentId，`<tool-use-id>` 关联父调用，`<status>` 为 `completed | failed | stopped`，按需带 `<result>` / `<error>`，`<usage>` 内嵌 `subagent_tokens` / `tool_uses` / `duration_ms`。

## 失败模式

| 失败模式 | 表现 | 处理 |
|---|---|---|
| 子结果丢失 | 父会话一直等待 | 检查 Session Inbox 持久化与唤醒适配器 |
| 重复唤醒 | 父会话被多次触发 | 检查 inbox 消费幂等与 run 状态守卫 |
| 工作记忆串用 | 子 Agent 读到父上下文 | 检查 `memoryScope` |
| UI 与账本不一致 | 前端已完成但历史缺终态 | 分别检查 UI 结算适配器与账本结算 |
| 假后台启动 | 子会话尚未落库就返回 ACK | 检查 `SubAgentReadyGate` 是否在落库/绑定/`subagent_start` 后才放行 |
| 模型误判后台完成 | 后台 ACK 后自称完成或轮询 `agent_list` | 检查 `AgentOutputFormatter` 文本与 `BACKGROUND_TASK_GUIDANCE`；等待完成由通知承载 |
| 串行 spawn 烧穿预算 | 子 Agent 循环派发导致费用失控 | 开启 `run-budget`，检查预扣 `spawn-reservation-tokens` 与 `TREE_BUDGET_EXHAUSTED`；预算耗尽以 `BUDGET_EXHAUSTED` 收口 |

## 保护测试

- `Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/run/SessionInboxWakeAdapterTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/run/BackgroundTaskAutoContinuationSettlementTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentDispatchTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/AgentDispatchContractTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentReadyGateTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/BackgroundAgentLedgerStatusTest.java`

## 排障入口

- 子会话回放：读 [`../../rfcs/0002-child-session-replay-boundary.md`](../../rfcs/0002-child-session-replay-boundary.md)。
- 工具边界：读 [`../../reference/tools-and-subagents.md`](../../reference/tools-and-subagents.md)。
- 结算失败：读 [`../../guides/runbooks/replay-missing-events.md`](../../guides/runbooks/replay-missing-events.md)。

## 关键不变量

1. 子 Agent 是真实子会话，不是父会话临时片段。
2. 子会话不继承父工作记忆。
3. Session Inbox 是后台结果事实源，内存队列只是即时唤醒。
4. UI 结算和账本结算是两条路径，不能互相冒充。
5. 后台 ACK 必须晚于子会话 ready；setup 失败不得返回 `async_launched`。
6. 后台 ACK 即父工具调用完成；后台终态由任务表/通知/事件独立承载，不覆盖原工具调用行。
7. 不落临时 Agent 产物文件，模型面不出现 `outputFile` / `canReadOutputFile`。

## 相关文档

- `docs/reference/tools-and-subagents.md`
- `docs/rfcs/0002-child-session-replay-boundary.md`
- `docs/zread/2026-11-29-111909/14-duo-zhi-neng-ti-xie-zuo-yu-hou-tai-ren-wu.md`
