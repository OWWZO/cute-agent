---
title: 服务端事件流
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-30
verified_commit: 86e17304
scope: ui + trigger + case + domain
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 服务端事件流

## 它解决什么问题

说明后端如何把运行过程可靠送达前端，同时保证刷新、断线重连和多标签页观察不会重复触发 Agent。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionStreamController.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentStreamProjection.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/AgentSessionStreamHub.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/SseEmitterAgentSessionStream.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/AgentRunFollowApplicationService.java`
  - `ui/src/conversation/data/useConversationProjection.ts`
- 关键数据表 / 事件字段：`ai_agent_dialogue_session.event_seq`、`eventSeq`、`eventId`、
  `packageType`、`Last-Event-ID`、`follow_idle` / `follow_pending`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentSessionStreamHubTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/stream/BackgroundStreamSettleTest.java`
  - `ui/src/conversation/render/ConversationTurnView.test.tsx`
- 已知漂移：`docs/architecture/runtime/*.html/json` 图表冻结在旧 commit，不能替代本文正文。

## 结论

SSE 有两类 complementary 通道：会话级原始/控制流负责“这个 session 正在发生什么”，
会话行流负责“这个 session 应该画成哪些 canonical 行”。两者职责不同，但终态仍以 Ledger 为准。

## 当前系统怎么做

POST 只提交任务，GET SSE 只观察运行。会话流由 `AgentSessionStreamHub` 管理；
会话行流由 `AgentConversationProjectionController` + `SessionProjectionService` 管理。

```text
AgentStreamEvent
  → AgentSessionPrinter
  → AgentStreamProjection
  → AgentSessionEventBus
  → AgentSessionStreamHub
  → SseEmitterAgentSessionStream
  → React
```

## 模块边界

| 通道 | 粒度 | 游标 | 数据源 |
|---|---|---|---|
| 会话流 | session | `lastEventSeq` | 投影缓冲 + 事件总线 |
| 会话控制流 | session | 无（`keepAlive=true`） | 事件总线；不 attach run、不回放时间线 |
| 会话行流 | session | `logEpoch + seq` | `SessionProjectionService` + Ledger |

常驻控制流空闲时仍会收到 `follow_idle`，但服务端不结束连接；run 终态也不会关闭它。
它只消费 `background_task_settled`、`run_wake*` 等会话级控制帧。工作区文件变化
不再走这条控制流，也不再需要独立的文件事件通道：目录 watcher 的通知复用
canonical `/rows/stream` 的 `workspace.watch` notice，不新增 SSE 连接。
前端只在 session 行已落库后建这条流：新建会话首条消息必须等 POST 返回，
不能因为乐观消息已经进 `chatList` 就提前建连（否则对齐 `/files` 会先于落库）。
会话行流同理：新会话在首条消息被 POST 接受前还没有 session 行，必须等 session
落库后才允许订阅 `/api/agent/conversation/sessions/{sessionId}/rows/stream`。

## 代码证据表

| 结论 | 代码入口 | 证据说明 |
|---|---|---|
| POST 与 GET 分离 | `AgentSessionStreamController.java` | GET 只建立观察流，不创建 run |
| 赋序与缓冲 | `AgentStreamProjection.java` | handler 产出 frame 后赋序、写入回放缓冲，再发布到事件总线 |
| Hub attach | `AgentSessionStreamHub.java` | 管理 session 到连接集合，处理 attach / detach |
| SseEmitter 边界 | `SseEmitterAgentSessionStream.java` | 唯一把帧写成 `text/event-stream` 的适配器，位于 trigger |
| 前端消费 | `ui/src/conversation/data/useConversationProjection.ts` | 合并 live 与 replay 快照，驱动 canonical 行更新 |

## 主流程图

```text
运行事件
  → AgentSessionPrinter
  → AgentStreamProjection
      → handler
      → assignSeq(eventSeq)
      → replay buffer
      → forwardIfLive
  → AgentSessionEventBus
  → AgentSessionStreamHub
  → SseEmitterAgentSessionStream
  → React 前端
```

## 状态机

| 阶段 | 进入条件 | 退出条件 | 关键字段 |
|---|---|---|---|
| `attach` | 前端 GET 流 | 得到 `ATTACHED` / `PENDING` / `IDLE` | `sessionId`、`Last-Event-ID` |
| `replay` | 存在回放缓冲 | 追平高水位 | `eventSeq` |
| `live` | 新帧发布 | 客户端断开或 run 结束 | `eventId`、`packageType` |
| `settle` | 账本终态确认 | 终态帧送达 | run status、terminal frame |
| `detach` | 前端断开 | 释放连接资源 | 不关闭 run |

## 数据表 / 事件字段

- `ai_agent_dialogue_session.event_seq`：会话级高水位，只增。
- `eventSeq`：写入 SSE `id:`，用于断线续接和重复帧过滤。
- `eventId`：事件身份，同一事件只应用一次。
- `packageType`：写入 SSE `event:`，未知值不能中断连接。
- `data`：JSON body；字段语义见 [`../../reference/data-dictionary.md`](../../reference/data-dictionary.md)。

## 关键分支

1. 两类 SSE 不能互相冒充：会话控制流不承载展示行，会话行流不负责 attach 状态。
2. 客户端断开只触发 detach，不能停止 Agent。
3. attach 结果为 `PENDING` / `IDLE` 时，要区分“暂无流”和“已结束”。
4. live terminal 不能替代 Ledger 终态；刷新后必须以账本为准。
5. 会话行流每次建连都发完整 snapshot，之后只应用 `seq+1` 的 delta；重连不补游标，
   直接重取快照，避免实时流与历史回放两套拼接逻辑。

## 失败模式

| 失败模式 | 表现 | 处理 |
|---|---|---|
| POST 成功但没有事件 | accepted=true 后 GET 流无帧 | 检查 attach 状态、Hub 连接、投影缓冲 |
| 刷新后重复或缺失 | 同一事件重复应用或游标越过范围 | 检查 `eventSeq`、`eventId`、`Last-Event-ID` |
| 多标签页状态错乱 | 一个标签页断开影响另一标签页 | 检查 Hub detach 是否只释放当前连接 |
| 终态闪动 | live terminal 与账本终态冲突 | 以 Ledger 为准 |

## 保护测试

- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentSessionStreamHubTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/stream/BackgroundStreamSettleTest.java`
- `ui/src/conversation/render/ConversationTurnView.test.tsx`

## 排障入口

- 无事件：读 [`../../guides/runbooks/sse-no-events.md`](../../guides/runbooks/sse-no-events.md)。
- 字段契约：读 [`../../reference/protocol-contracts.md`](../../reference/protocol-contracts.md)。
- 时间线渲染：读 [`../timeline-render-contract.md`](../timeline-render-contract.md)。

## 关键不变量

1. POST 不承载业务流，GET 不创建 run。
2. `eventSeq` 是传输去重和续接游标。
3. 终态以 Ledger 为准，不以单条 live 帧为准。
4. 客户端断开只释放观察资源，不改变 Agent 运行状态。
5. `SseEmitter` 只在 trigger。

## 相关文档

- `docs/architecture/request-flow.md`
- `docs/guides/runbooks/sse-no-events.md`
- `docs/zread/2026-11-29-111909/8-qing-qiu-liu-yu-sse-shi-jian-liu.md`
