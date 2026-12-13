---
title: 子智能体派生链路
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: domain + case + trigger + ui
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 子智能体派生链路

## 它解决什么问题

说明主 Agent 如何派生 Worker、子会话如何独立执行、后台任务如何回传结果并唤醒父会话。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/AgentDispatchTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRunner.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/inbox/SessionInboxPort.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/inbox/MyBatisSessionInboxPersistence.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskAutoContinuationApplicationService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskUiSettlementAdapter.java`
- 关键数据表 / 事件字段：`session_inbox`、`childSessionId`、`childRequestId`、`parentToolUseId`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/run/SessionInboxWakeAdapterTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/run/BackgroundTaskAutoContinuationSettlementTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/stream/BackgroundWakePortStreamSettleTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentDispatchTest.java`
- 已知漂移：UI 结算与账本结算是两条路径；旧文档容易把二者当同一状态。

## 结论

子 Agent 不是父会话里的临时片段，而是有独立 session / run 的执行单元。后台结果先落 Session Inbox，
再由唤醒适配器和自动续跑服务驱动父会话；UI 只应展示已确认的结算事件。

## 当前系统怎么做

```text
AgentDispatchTool
  → BackgroundSubAgentExecutor
  → 子会话 / 独立 run
  → SessionInbox 持久化结果
  → 唤醒适配器
  → 父会话续跑或 UI 结算
```

## 代码证据表

| 对象 | 职责 |
|---|---|
| `AgentDispatchTool` | 派发子 Agent |
| `BackgroundSubAgentExecutor` | 后台执行子任务 |
| `SessionInboxPort` | 跨 run / 跨重启结果事实源 |
| `BackgroundTaskAutoContinuationApplicationService` | 空闲后唤醒父会话 |
| `MyBatisSessionInboxPersistence` | Session Inbox 的持久化实现 |
| `BackgroundTaskUiSettlementAdapter` | 把后台结算转成 UI 可见事件 |

## 主流程图

```text
父 Agent 调用派发工具
  → 建立子会话与子 run
  → 子 run 独立执行
  → 结果写入 Session Inbox
  → 唤醒适配器读取结果
  → 父会话续跑或完成 UI 结算
  → 账本终态独立收口
```

## 状态机

| 状态 | 进入条件 | 退出条件 | 关键事实 |
|---|---|---|---|
| `dispatching` | 父工具调用派发 | 子 run 建立 | `parentToolUseId` |
| `child_running` | 子 run 开始 | 子 run 终态 | `childSessionId`、`childRequestId` |
| `inbox_ready` | 结果落 Session Inbox | 被消费 | inbox 消息身份 |
| `parent_continuation` | 唤醒适配器触发 | 父 run 续跑完成 | 新父 requestId |
| `ui_settled` | UI 结算事件发出 | 前端展示 | 结算事件 |
| `ledger_settled` | 账本终态写入 | 终态 | run status |

## 数据表 / 事件字段

- `session_inbox`：后台结果事实源，跨 run / 跨重启保留。
- `childSessionId` / `childRequestId`：子会话与子 run 身份。
- `parentToolUseId`：父子工具调用链关联键。
- `memoryScope`：子 Agent 使用独立 scope，不继承父工作记忆。

## 关键分支

1. 子 run 完成但父会话空闲：自动续跑服务负责唤醒。
2. 进程重启后结果仍在：从 Session Inbox 恢复，不依赖内存队列。
3. UI 结算成功但账本未结算：不能把 UI 状态当账本事实。
4. 子 Agent 产物归属：以 root session / parent scope 规则处理，避免串会话。

## 派发契约

- 同轮并行派发时，直接在同一次回复中调用多个 `Agent`；每个调用只负责一个边界清晰、可独立交付的子任务。
- 不再限制单个父 Agent 的直系子节点数量；同树同时存活上限为 10，树深上限为 2。后台派发超过上限返回 `status=rejected`，前台调用返回 `failed` 结果，二者都表示未创建子 Agent。
- `status=rejected` 表示没有创建子 Agent，不能续跑；请等待已有子 Agent 结束后重新派发。
- 未知工具返回 `UNKNOWN_TOOL` 结构化失败，不能返回 `null` 或静默当成功。执行前只做 trim、去末尾问号、大小写不敏感唯一匹配、CamelCase 转 snake_case 唯一匹配的最小归一化；精确名优先，归一化结果必须已注册且通过白名单，才允许执行。

## 身份生命周期

派发过程把身份分成三层：候选 `agentId` 只用于本次内存配额预占，不能进入工具结果；配额通过、子会话身份可用后才升级为已创建身份；只有运行中可指导或工作记忆可读取时，才标记为可续跑。配额、深度、父 run 停止和子会话落库失败都返回 `agentCreated=false`，不携带 `agentId`、`childSessionId` 或 `childRequestId`。

观察结果固定携带 `agentCreated`、`resumable`、`retryable`，必要时携带稳定 `errorCode`。格式化器只有在 `agentCreated=true` 且 `resumable=true` 时才生成 `SendMessage` 提示；因此创建前拒绝不会被模型误认为可唤醒 Agent。

## 失败模式

| 失败模式 | 表现 | 处理 |
|---|---|---|
| 子结果丢失 | 父会话一直等待 | 检查 Session Inbox 持久化与唤醒适配器 |
| 重复唤醒 | 父会话被多次触发 | 检查 inbox 消费幂等与 run 状态守卫 |
| 工作记忆串用 | 子 Agent 读到父上下文 | 检查 `memoryScope` |
| UI 与账本不一致 | 前端已完成但历史缺终态 | 分别检查 UI 结算适配器与账本结算 |

## 保护测试

- `Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/run/SessionInboxWakeAdapterTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/run/BackgroundTaskAutoContinuationSettlementTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentDispatchTest.java`

## 排障入口

- 子会话回放：读 [`../../rfcs/0002-child-session-replay-boundary.md`](../../rfcs/0002-child-session-replay-boundary.md)。
- 工具边界：读 [`../../reference/tools-and-subagents.md`](../../reference/tools-and-subagents.md)。
- 结算失败：读 [`../../guides/runbooks/replay-missing-events.md`](../../guides/runbooks/replay-missing-events.md)。

## 关键不变量

1. 子 Agent 是真实子会话，不是父会话临时片段。
2. 子会话不继承父工作记忆。
3. Session Inbox 是后台结果事实源，内存队列只是即时唤醒。
4. UI 结算和账本结算是两条路径，不能互相冒充。

## 相关文档

- `docs/reference/tools-and-subagents.md`
- `docs/rfcs/0002-child-session-replay-boundary.md`
- `docs/zread/2026-11-29-111909/14-duo-zhi-neng-ti-xie-zuo-yu-hou-tai-ren-wu.md`
