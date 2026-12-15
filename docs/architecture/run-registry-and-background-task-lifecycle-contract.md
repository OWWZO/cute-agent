---
title: 活跃 Run 注册与后台任务生命周期契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-14
verified_commit: working-tree
scope: domain cancel registry + background task registry
source_zread:
supersedes:
superseded_by:
---

# 活跃 Run 注册与后台任务生命周期契约

## 结论

`ActiveAgentRunRegistry` 管“前台正在跑的 run”，`RuntimeBackgroundTaskRegistry` 管“后台子 Agent 任务”。两者共同决定 stop、HITL、后台唤醒、树名额和通知投递是否正确。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/cancel/ActiveAgentRunRegistry.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/cancel/RunCancellation.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/RuntimeBackgroundTaskRegistry.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/RuntimeBackgroundTask.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/TasklistPersistencePort.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/cancel/ActiveAgentRunRegistryTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ActiveAgentRunRegistryTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/RunCancellationAbortTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/stream/AgentRunInjectDegradeTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/tasklist/SubAgentTreeQuotaTest.java`
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/tasklist/MyBatisTasklistPersistenceBackgroundTaskTest.java`
- 已知漂移：
  - HITL、TaskStop、后台邮箱等局部文档分散覆盖，本文补齐总状态机。

## 活跃 Run 注册

`ActiveAgentRunRegistry` 维护：

- `requestId → ActiveRun`：上下文、取消令牌、当前观察流、pending injects。
- `sessionId → requestId`：保证同一 session 同时只有一个活跃 run。

`begin()` 对同一 requestId 幂等，重复 dispatch 只有一个请求真正拿到派发权；同 session 已有别的活跃 run 时抛并发冲突。不同 session 可以并行。

`bindContext()` 在执行树装配后绑定 `AgentContext`，把 RunCancellation 与 pending injects 注入；stop 或 inject 先于 bind 到达时，令牌和队列仍然有效。

`bindStream()` 绑定观察流并注册 abort 回调；SSE 断开只 `detachStream()`，不取消 run。

`cancel()` 先触发一次性的 `RunCancellation.cancel()`，再清理持久化和 pending 的 plan approval。已 detached 的后台子 Agent 不随父 stop 级联停止。

## 后台任务注册

`RuntimeBackgroundTaskRegistry` 维护后台任务的进程内状态和持久化边界：

- 启动/复活子 Agent 前只预占同树同时存活名额；累计创建数与直系子节点数不再作为配额。
- `tryClaimAgentRun(agentId)` 原子占位执行权，防止两次 SendMessage 同时续跑同一子 Agent。
- `bindFuture()` 绑定本地 future，`bindAgentId()` 绑定真实 agentId。
- `claimNotification()` 用 `AtomicBoolean.compareAndSet` 保证通知只投递一次；`markNotified()` 持久化已通知状态。
- 终态、失败、停止时释放树名额和执行权。
- 本地没有 future 时回源 DB；陈旧远端行不能把本地 completed 任务降级为 failed。
- 落库前在 `MyBatisTasklistPersistence.toBackgroundPo()` 对 `closingTurnCount` 统一兜底 0：
  `closing_turn_count` 是 `NOT NULL DEFAULT 0`，INSERT 与 `ON DUPLICATE KEY UPDATE` 显式写 NULL 都会让数据库默认值失效并导致后台任务落库失败。
- 创建流程在 `reserveTreeAgent`、执行权 claim、后台任务登记和执行器提交之间维护回滚不变量：创建前失败不保留候选身份，不注册可续跑任务，不占用树活跃名额。
- 后台 `start` 在子会话落库、身份绑定并广播 `subagent_start` 后放行 `SubAgentReadyGate`，之后才向父 Agent 返回 `async_launched`；setup 失败、ready 前取消或执行器拒绝都会回收 registry/配额并返回失败，不留下 running 任务。
- 后台任务记录真实 `total_tokens`（可空，来自子 run LLM 账本累计），通过迁移 `20261214_background_task_total_tokens.sql` 落列。

## 关键不变量

- 同一 session 同时只跑一个前台 run。
- SSE 断开不等于取消。
- cancel 只执行一次清理，并区分活跃后台任务与 detached 后台任务。
- agentId 执行权必须 CAS claim。
- 通知 claim 后只有在成功结算时才 markNotified。
- `closing_turn_count` 写入前必须非空（null→0），不能依赖数据库默认值兜底显式 NULL。
- 跨 run 恢复必须以本地终态优先，避免 DB 陈旧行倒退状态。
- 内部 `SubAgentResult.agentCreated` / `resumable` 仍服务运行时与结算，但不得直接暴露给模型；模型面只输出 `completed` / `async_launched` 或失败 `status + error`。
- 身份事实以子会话落库、父子身份绑定与真实 `childSessionId` / `childRequestId` 为准，不能由裸 `agentId` 字符串推断；可续跑还要求运行中邮箱或可读取工作记忆。
- 后台 ACK 即父工具调用完成，后台任务终态独立收口，不回写父工具调用账本行；历史旧协议只读兼容。

## 变更记录

- 2026-11-29：根据第 34 轮只读审计新增。
