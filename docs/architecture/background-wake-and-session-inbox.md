---
title: 后台唤醒与 Session Inbox 投递
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-12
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

`BackgroundTaskWakeAdapter` 判断 A/B/C 三态和是否暂停唤醒，`BackgroundTaskAutoContinuationApplicationService` 构造 continuation。`MyBatisSessionInboxPersistence` 和 `session_inbox_mapper.xml` 提供 claim / ack / retry / lease 语义，保证同一消息不会无限重复投递。

事件入口统一收口到 `EventIngestApplicationService`（case 层）：

- 内部链路：只有真正转入后台的 E2B shell 命令/会话结束，`cute-tool` 才先把 completion 写入本地 SQLite Outbox（`pending`），再主动回调 Java `POST /internal/events/ingest`（HMAC 签名）；在 `yield_time_ms` 观察窗口内完成的前台会话直接返回终态，不写 completion。TTY 命令完成发 `completionKind=command`，会话终态发 `completionKind=session`。Java 在同一事务里写 `ai_agent_external_event`、写 Session Inbox（`BACKGROUND_NOTIFICATION`）并更新 `ai_agent_background_task`，提交后才返回 2xx、之后才调用 `BackgroundTaskWakePort`。Python 收到 2xx 标 `delivered`，失败按退避重试；401/403/409 可恢复且不消耗次数，只有 payload 非法才进入 `dead`。
- 兜底：`ShellCompletionWatcher` 保留 30 秒低频补投，带内部签名拉取 `/v1/shell/completions/pending` 后调用同一个 `EventIngestApplicationService.ingest`，成功后带签名调 `/ack`；不再依赖内存 `ShellSessionWatchRegistry`。
- 外部链路：`/external/webhooks/{source}` 经适配器（GitHub 用 `X-Hub-Signature-256`，通用来源复用内部 HMAC 协议）翻译成统一事件信封，按 `ai_agent_event_subscription.filter_json` 路由到会话，写 `EXTERNAL_EVENT` Inbox；`WAKE_NOW` 调 `onInboxChanged`，`INBOX_ONLY` 只入箱。外部内容一律标记 `UNTRUSTED_EXTERNAL`，模型提示中显式隔离为不可信数据。

会话展示层把同一张 Inbox 表投影成 `ConversationSessionState.queue`：只取
`USER_MESSAGE` 中尚未被当前 run 接管的 `PENDING / HELD / FAILED`，按 `id ASC` 展示。
`CLAIMED` 表示消息已经进入正在执行的 run，不再属于“待处理”，因此消费后立即从
输入框上方消失；如果 run 失败或用户 Stop，消息会回到 `PENDING` / `HELD` / `FAILED`
并重新出现。
Inbox 写操作发布 `SessionInboxChangedEvent`，`SessionProjectionService` 重读后推
`updateState`，不新开 SSE、不轮询。`FAILED` 是重试耗尽的终态，允许用户重试或取消；
`CANCELLED` 是取消审计状态，不进入队列。

每次 claim 都会递增 `attempt_count`。run 失败或未成功 ACK 时：

- 未超过上限：回到 `PENDING`，写 `next_attempt_at_ms` 按 3s / 10s / 30s 退避；
- 超过上限：进入 `FAILED`，不再自动唤醒；
- 用户 Stop：进入 `HELD`，不能回到 `PENDING` 自动开新 run。

用户消息默认最多 3 次，后台通知默认最多 5 次。用户显式重试 `FAILED`，或对 `HELD`
点“继续”，都会清零尝试次数、清空旧退避和错误摘要后重新排队，避免 Stop 时刚好用尽
预算的消息永久卡在“排队中”。

同一个 run 内避免“已投递却被判失败”的规则：

- `claimPending` 拿到本 run 已处理过的 id（lease 过期后被重新领取）时，
  必须立即 `ackDelivered`，不能只 `skip`。只 skip 会让 `attempt_count`
  继续累加，最终被 `failExhausted` 标成 `FAILED`，而消息其实早已写进
  工作记忆。
- ACK 只在“消息已随工作记忆落库”之后发生；`ackDelivered` 失败时才释放
  claim 进入下一轮退避。
- `ackDelivered` 必须幂等：已 `DELIVERED` 的行重复 ACK 仍返回成功；如果
  `failExhausted` 先于 ACK 抢跑把行标成 `FAILED`，只要本 run 的 consumed
  集合证明消息已写进工作记忆，ACK 仍可把它收口为 `DELIVERED`。
- 历史误判由 `db/migrations/20261213_session_inbox_reconcile_delivered_failures.sql`
  一次性收口：只处理能在同一 run 工作记忆里精确匹配到注入包裹文本的 `FAILED` 行。

前端 `useConversationStream.ts` 识别 `run_wake` / `run_wake_failed`，以占位和幂等方式把后台唤醒轮追加到当前会话观察流。

## 模块边界

- `case/.../agent/run/BackgroundTaskWakeAdapter.java`：唤醒判活与暂停。
- `case/.../agent/run/BackgroundTaskAutoContinuationApplicationService.java`：续跑构造。
- `case/.../agent/events/EventIngestApplicationService.java`：内部/外部事件幂等、事务落库与唤醒。
- `trigger/.../http/events/**`：HMAC 验签、GitHub/通用 WebHook 适配器与入口控制器。
- `cute-tool/cute_tool/tool/shell_completion_outbox.py`：Python Outbox 投递、重试与死信。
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
- claim 必须原子递增 `attempt_count`；失败释放必须按预算进入 `PENDING` 或 `FAILED`。
- STOPPED 状态暂停自动唤醒。
- 同一 inbox 行不能被两个 run 同时消费。
- 队列展示只认服务端 state，前端不本地增删；`CLAIMED` 不可取消，`FAILED` 可重试。
- `run_wake_failed` 必须在时间线可见，不能静默吞掉。
- 前端追加 wake turn 时不能覆盖已加载历史。
- 只有到期的 `PENDING` 或租约过期的 `CLAIMED` 才算可投递；有效 `CLAIMED`、`FAILED`、`HELD` 都不能触发自动唤醒。
- 事件必须先落库（`ai_agent_external_event` + Inbox + 后台任务）并提交事务，之后才能返回 2xx 和触发唤醒；重复回调只能返回 `DUPLICATE`，不能重复入箱或重复唤醒。
- 前台 shell 会话不产生 completion；旧版或无 `background=true` 标记的未知 completion 只记 `IGNORED`，只有明确标记为后台但查不到任务的 completion 才返回 `FAILED`（`errorCode=TASK_NOT_REGISTERED`）以触发补投。
- completion 控制面必须验内部签名，且 `session_id` 必须是单路径段；不能让模型可控字符串拼出 `/completions/*/ack`。
- 外部请求不能直接指定目标 `sessionId`；只能由内部信封或订阅规则路由，且外部内容必须标记 `UNTRUSTED_EXTERNAL`。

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
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/events/EventIngestApplicationServiceTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/trigger/events/EventGatewayAdaptersTest.java`
  - `cute-tool/tests/test_shell_completion_outbox.py`
- 修改检查清单：
  - 是否改变 debounce 或 STOPPED 暂停规则？
  - 是否破坏 inbox lease 幂等？
  - 是否让 `run_wake_failed` 静默？
  - 是否覆盖前端已加载轨迹？
