---
title: 后台唤醒与 Session Inbox 投递
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: background wake + inbox lease + frontend wake events
source_zread:
supersedes:
superseded_by:
---

# 后台唤醒与 Session Inbox 投递

## 它解决什么问题

本文说明后台任务完成后，怎样通过 Session Inbox 安全唤醒 session，并让前端把唤醒轮追加到时间线而不是覆盖旧轨迹。

## 当前系统怎么做

`BackgroundTaskWakeAdapter` 判断 A/B/C 三态和是否暂停唤醒，`BackgroundTaskAutoContinuationApplicationService` 构造 continuation。`MyBatisSessionInboxPersistence` 和 `session_inbox_mapper.xml` 提供 claim / ack / release / lease 语义，保证同一消息不会重复投递。

会话展示层把同一张 Inbox 表投影成 `ConversationSessionState.queue`：只取
`USER_MESSAGE` 的 `PENDING / CLAIMED / HELD`，按 `id ASC` 展示；ACK 后才移除。
Inbox 写操作发布 `SessionInboxChangedEvent`，`SessionProjectionService` 重读后推
`updateState`，不新开 SSE、不轮询。`CANCELLED` 是取消审计状态，不进入队列。

前端 `useConversationStream.ts` 识别 `run_wake` / `run_wake_failed`，以占位和幂等方式把后台唤醒轮追加到当前会话观察流。

## 模块边界

- `case/.../agent/run/BackgroundTaskWakeAdapter.java`：唤醒判活与暂停。
- `case/.../agent/run/BackgroundTaskAutoContinuationApplicationService.java`：续跑构造。
- `infrastructure/.../inbox/MyBatisSessionInboxPersistence.java`：行级投递。
- `app/src/main/resources/mybatis/mapper/session_inbox_mapper.xml`：SQL。
- `ui/src/components/ChatView/useConversationStream.ts`：前端事件消费。

## 主调用链

1. 后台任务完成。
2. wake adapter 判断 run 是否还活着、是否 STOPPED、是否处于 debounce。
3. 通过 inbox claim 一条待投递消息。
4. 构造 continuation request，启动 wake run。
5. ack / release inbox 行。
6. 前端收到 `run_wake` 或 `run_wake_failed`，追加或更新 wake 轮。
7. wake 轮失败时按失败恢复规则处理，不能丢失原任务事实。

## 关键不变量

- 500ms debounce 抑制短时间重复唤醒。
- claim / ack / release / lease 必须幂等。
- STOPPED 状态暂停自动唤醒。
- 同一 inbox 行不能被两个 run 同时消费。
- 队列展示只认服务端 state，前端不本地增删；`CLAIMED` 不可取消。
- `run_wake_failed` 必须在时间线可见，不能静默吞掉。
- 前端追加 wake turn 时不能覆盖已加载历史。

## 已知偏差

- 现有 `runtime/subagent-spawn.md` 只描述派发；本文描述派发完成后的真实唤醒闭环。

## 相关决策

- 用数据库 inbox 而非纯内存队列，保证重启后仍可恢复。
- 唤醒轮是新的 continuation，不是原 run 的简单续写。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskWakeAdapter.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskAutoContinuationApplicationService.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/inbox/MyBatisSessionInboxPersistence.java`
  - `Cute-agent-app/src/main/resources/mybatis/mapper/session_inbox_mapper.xml`
  - `ui/src/components/ChatView/useConversationStream.ts`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/run/BackgroundTaskAutoContinuationSettlementTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/stream/SessionInboxStreamSettleTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/run/SessionInboxWakeAdapterTest.java`
- 修改检查清单：
  - 是否改变 debounce 或 STOPPED 暂停规则？
  - 是否破坏 inbox lease 幂等？
  - 是否让 `run_wake_failed` 静默？
  - 是否覆盖前端已加载轨迹？
