---
title: 请求流与 SSE 事件流
type: explanation
status: archived
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: zread-import
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---
本页位于“深入理解 → 架构与基础设施”章节，聚焦一个核心问题：一次用户请求如何进入 Agent 系统，执行过程中产生的事件如何被赋序、发布、持久化，并通过 SSE 可靠地送达前端。系统采用的关键决策是 **请求提交通道与事件观察通道解耦**：POST 只负责创建或注入运行，GET SSE 只负责观察，这一设计使刷新、多标签页观察、断线重连和后台任务结算不会重复触发 Agent 执行。阅读后续内容前，建议先建立 [Java 后端 DDD 分层](./7-java-hou-duan-ddd-fen-ceng.md) 中 trigger、application、domain 分层的整体印象。
Sources: [AiAgentController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java), [AgentSessionStreamController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionStreamController.java)

## 请求与事件通道的职责边界

主对话提交端点是 `POST /web/api/v1/gpt/queryAgentStreamIncr`，它返回普通 JSON，而不是 SSE 长连接。控制器将请求体映射为 `GptQueryCommand`，再包装成带有 `source=WEB`、`type=NEW_TURN`、`commandOrigin=MAIN_CHAT` 的 `AgentIngressCommand`，交给统一的入站应用服务；响应 `data` 至少包含 `accepted`、`sessionId` 和 `requestId`，启用入站协议 v1 时还会返回 `mode`、`activeRequestId`、`duplicate`、`retryable` 等字段。
Sources: [AiAgentController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java), [AgentIngressHttpMapper.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/mapper/AgentIngressHttpMapper.java)

入站应用服务是一个薄路由层：先校验命令，再根据 `AgentIngressType` 区分新轮次与用户指导；新轮次首先按 `requestId` 查重，命中活跃运行则返回 duplicate，否则路由到主聊天或会话查询服务；遇到并发冲突时，部分来源可被转换为指导消息，避免创建第二个 Agent 运行。
Sources: [AgentIngressApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressApplicationService.java), [AgentIngressApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressApplicationService.java)

观察通道由两类 GET SSE 端点承担：`GET /api/agent/session/{sessionId}/stream` 是会话级原始帧流，主对话和子 Agent 详情面板共用；`GET /api/agent/runs/{requestId}/timeline/stream` 是 run 级 canonical 时间线流，先返回账本快照，再合并运行期间的新帧。前者按会话观察所有当前投影，后者按请求聚合稳定的时间线项，两者不是重复实现，而是分别服务“对话过程”与“结构化时间线”两种消费模型。
Sources: [AgentSessionStreamController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionStreamController.java), [RunTimelineStreamController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/RunTimelineStreamController.java)

下表概括主要 HTTP 入口。需要特别注意：会话流控制器明确声明“不创建 run”，运行控制端点只负责 stop/inject，真正创建运行仍发生在统一的 ingress 提交路径中。
Sources: [AgentRunController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentRunController.java)

| 端点 | 方法 | 响应形态 | 职责 |
|---|---|---|---|
| `/web/api/v1/gpt/queryAgentStreamIncr` | POST | JSON | 提交主对话新轮次；成功返回 `sessionId/requestId` |
| `/api/agent/session/{sessionId}/stream` | GET | SSE | 会话级观察流；支持 `lastEventSeq` 与 `Last-Event-ID` |
| `/api/agent/runs/{requestId}/timeline/stream` | GET | SSE | run 级 canonical 时间线；先查账本快照再挂 live 缓冲 |
| `/api/agent/run/stop` | POST | JSON | 校验会话可访问后停止指定 run |
| `/api/agent/run/inject` | POST | JSON | 将用户指导注入已有运行，受 ingress 协议版本控制 |

 Sources: [AiAgentController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java), [AgentSessionStreamController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionStreamController.java), [RunTimelineStreamController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/RunTimelineStreamController.java), [AgentRunController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentRunController.java)

## 端到端请求流

下面的时序图以主对话为阅读前提：图中 `Web` 是 React 前端，`Ingress` 是入站应用服务，`Runtime` 是 Agent 执行内核，`Projection` 是流投影，`Bus/Hub` 是应用层事件总线与 trigger 层 SSE 管理器，`Ledger` 是执行账本。图中“提交”和“观察”是两条独立 HTTP 连接；SSE 关闭只表示观察结束，不表示 Agent 运行被取消。
Sources: [AgentSessionEventBus.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionEventBus.java), [AgentSessionStreamHub.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/AgentSessionStreamHub.java)

```mermaid
sequenceDiagram
    participant Web as React Web
    participant Ingress as Ingress Application
    participant Runtime as Agent Runtime
    participant Projection as AgentStreamProjection
    participant Bus as Session Event Bus
    participant Hub as SSE Hub
    participant Ledger as Execution Ledger

    Web->>Ingress: POST queryAgentStreamIncr
    Ingress->>Runtime: submit new turn
    Ingress-->>Web: JSON accepted/sessionId/requestId
    Web->>Hub: GET session/{sessionId}/stream?lastEventSeq
    Hub->>Projection: attach by sessionId
    Projection-->>Hub: replay frames after lastEventSeq
    Runtime->>Projection: AgentStreamEvent
    Projection->>Projection: assignSeq + buffer + project
    Projection->>Bus: publish(sessionId, frame)
    Bus->>Hub: deliver frame
    Hub-->>Web: SSE id/event/data
    Projection->>Ledger: persist durable facts / watermark
    Runtime->>Projection: finish/stream_settle
    Projection->>Bus: completeSession
    Bus->>Hub: close observers
```

 Sources: [AgentIngressApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressApplicationService.java), [AgentRunFollowApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/AgentRunFollowApplicationService.java), [AgentStreamProjection.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentStreamProjection.java), [AgentSessionStreamHub.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/AgentSessionStreamHub.java)

## 入站协议与提交结果语义

前端提交请求时带 `X-Agent-Ingress-Version: 1`，`Content-Type: application/json`、设备标识和访问令牌；`submitAcceptedCommand` 对 401 尝试刷新令牌并重放一次，对 409、503 和非 2xx 状态分别构造 `AgentQuerySubmitError`。这里“重放”只发生在提交请求尚未被服务端接受或令牌失效的场景，SSE 连接本身不会被自动重发为新的 POST。
Sources: [agentIngressProtocol.ts](ui/src/services/agentIngressProtocol.ts), [agentRun.ts](ui/src/services/agentRun.ts), [querySSE.ts](ui/src/utils/querySSE.ts)

`AgentIngressMode` 表达提交被路由后的实际结果：`new_run` 表示新运行被接受，`injected/queued` 表示消息进入已有运行，`held` 表示当前不适合继续交互，`inject_failed` 表示指导注入失败。前端对 `injected/queued` 不建立自己的新流，而是转为观察 `activeRequestId`；对可重试的 503 有界重试一次；对 409 会尝试把用户消息改投为指导，若服务端返回 `new_run` 再撤回本地乐观壳并重新提交。
Sources: [AgentIngressApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressApplicationService.java), [agentIngressResult.ts](ui/src/components/ChatView/agentIngressResult.ts), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts)

服务端对异常的 HTTP 语义十分明确：活跃运行冲突返回 409 并携带 `activeRequestId/activeSessionId`，派发繁忙返回 429，会话无交互权限或归属校验失败返回 403，参数与状态异常返回 400，其他启动异常返回 500。客户端据此判断“等待已有任务”“改为指导”“稍后重试”或“请求建立失败”，而不是统一当作普通网络错误。
Sources: [AiAgentController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java)

## 事件帧：SSE 上的统一协议信封

领域运行时产生的是 `AgentStreamEvent`，应用层的 `AgentSessionPrinter` 把它转换为携带 `messageId`、`messageType`、`requestId`、`resultMap`、`finish`、`isFinal` 等字段的事件；`AgentStreamProjection` 再通过 handler 映射为 `AgentSessionStreamFrame`。这一分层使领域层不依赖 Spring `SseEmitter`，同时让工具流、正文增量、HITL 事件和终态事件共享一种传输信封。
Sources: [AgentSessionPrinter.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionPrinter.java), [AgentSessionPrinter.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionPrinter.java), [AgentStreamProjection.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentStreamProjection.java)

`AgentSessionStreamFrame` 同时承载兼容字段与 canonical 时间线字段：`eventType` 描述 `item.delta`、`item.upserted`、`tool.started`、`run.completed` 等语义；`eventId` 当前为 `sessionId:eventSeq`；`seq` 与 `eventSeq` 同值；`itemId/parentItemId/agentId/kind/phase/itemStatus/orderKey/subOrder` 负责稳定身份和排序；`delta/response/responseAll` 负责正文增量与累计文本；`packageType` 保留旧协议事件名；`eventSeq=0` 只表示未赋序或不参与回放，例如心跳。
Sources: [AgentSessionStreamFrame.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionStreamFrame.java), [TimelineItemProjection.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineItemProjection.java)

SSE 序列化时，帧的 `eventSeq` 写入标准 SSE `id:`，非空 `packageType` 写入 `event:`，整个帧经 `AgentStreamResponseMapper` 转成 JSON 后写入 `data:`。因此前端既可以从 `event.id` 得到续接游标，也可以从 JSON body 读取完整 canonical 字段；未知 `packageType` 应保持兼容，不能因未知事件名中断连接。
Sources: [SseEmitterAgentSessionStream.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/SseEmitterAgentSessionStream.java), [AgentStreamResponseMapper.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/mapper/AgentStreamResponseMapper.java), [AgentSessionStreamFrame.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionStreamFrame.java)

## 赋序、缓冲与回放闸门

`AgentStreamProjection.sendRuntimeEvent` 在单写锁内处理事件：handler 产出帧后调用 `assignSeq`，可选地由 `AgentTimelineFrameEnricher` 补充时间线信封，然后写入回放缓冲并转发给事件总线或本地观察者。单写锁是必要的，因为主 Agent 与子 Agent 的并行工具可能同时产生帧，而累加器并非线程安全；若不加锁，`taskId`、`orderMapping` 和 `resultMap` 可能错配到前端。
Sources: [AgentStreamProjection.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentStreamProjection.java), [AgentStreamProjection.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentStreamProjection.java)

序号来自会话级 `SessionEventClock`；无时钟实现时退化为投影内部的 `AtomicLong`。 durable 帧会同时推进持久化水位，`result`、`tool`、`stream_settle`、`follow_idle` 和 `finished` 帧被判定为 durable；心跳不进入回放缓冲。这样 `eventSeq` 既是传输去重键，也是断线续接位置和账本水位边界。
Sources: [AgentStreamProjection.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentStreamProjection.java)

回放缓冲的设计不是简单保留最后 N 帧，而是按“落库边界”清理。某轮 LLM 或流式工具尚未结束时，账本中只有 RUNNING 事实，中间 delta 是唯一内容副本，必须完整保留；当 `isFinal=true` 的末帧到达，账本已写入完整内容，中间 delta 可删除，但末帧保留为全文快照。这种策略避免长思考或长工具流被固定窗口裁剪掉前半段。
Sources: [AgentStreamProjection.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentStreamProjection.java)

新观察者通过 `addDownstream` 或 `rebindDownstream` 挂载，投影会先清理已中止观察者，再补发 `eventSeq > lastEventSeq` 的缓冲帧；若投影已经关闭，补发后立即 `complete`。这保证前端在刷新或断线后看到的是“历史缺口补齐 + 后续实时帧”，而不是重新执行一次 Agent 运行。
Sources: [AgentStreamProjection.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentStreamProjection.java), [AgentStreamProjection.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentStreamProjection.java)

## 会话级 SSE Hub 的生命周期

`AgentSessionStreamHub` 是 `AgentSessionEventBus` 的生产实现，维护三张并发索引：按 `sessionId` 索引 SSE 连接、按 emitter 索引连接、按 `sessionId` 索引进程内订阅者。`publish` 会先通知订阅者，再向每个连接投递帧；事件总线接口不保证按 `eventSeq` 重排，因此发布方必须按预期顺序调用，单条连接发送失败也不会反向中断发布方。
Sources: [AgentSessionStreamHub.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/AgentSessionStreamHub.java), [AgentSessionEventBus.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionEventBus.java)

连接打开时，Hub 创建 7 天超时的长生命周期 emitter，注册结构化心跳、完成/超时/错误回调，并调用 `authorizeAndAttach` 完成会话权限校验和回放挂载。若没有可挂载投影且账本已空闲，发送 `follow_idle` 并关闭；若运行存在但投影尚未就绪，则进入 200ms 周期、最多 50 tick 的 park 阶段，期间持续尝试 attach，超时后发送 `follow_pending` 或 `follow_idle`。
Sources: [AgentSessionStreamHub.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/AgentSessionStreamHub.java), [AgentSessionStreamHub.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/AgentSessionStreamHub.java), [AgentSessionStreamHub.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/AgentSessionStreamHub.java)

`Conn` 是回放闸门的核心：attach 完成前，实时帧进入队列；attach 完成后 `release` 按序刷新队列，并跳过 `eventSeq <= lastSeq` 的重复帧。这样即使事件在“打开 SSE”和“挂上投影”之间产生，也不会落入前端看不到的窗口。
Sources: [AgentSessionStreamHub.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/AgentSessionStreamHub.java)

心跳和业务帧共用 `SseEmitterAgentSessionStream.send` 的同一把锁，避免并发 `emitter.send` 破坏 SSE 帧边界。心跳本身是结构化 JSON 帧而不是裸注释，前端可以直接 `JSON.parse`；发送失败或客户端断开会被归一化为 abort，Hub 随即取消心跳、移除连接和 park 任务，但不会终止 Agent 运行。
Sources: [SseLifecycleSupport.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/SseLifecycleSupport.java), [SseEmitterAgentSessionStream.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/SseEmitterAgentSessionStream.java), [AgentSessionStreamHub.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/AgentSessionStreamHub.java)

`AgentRunFollowApplicationService.attachSession` 先通过 `SessionProjectionRegistry` 找当前会话的活投影；若有多个投影且活跃 run 已知，优先筛选当前 `requestId` 的投影，再把多投影缓冲按 `eventSeq` 排序回放。若没有活投影但活跃 run 的 printer 尚未就绪，返回 `PENDING`；若账本显示仍在运行，也返回 `PENDING`；否则返回 `IDLE`。
Sources: [AgentRunFollowApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/AgentRunFollowApplicationService.java), [SessionProjectionRegistry.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/SessionProjectionRegistry.java)

## Run 级 canonical 时间线流

run 时间线端点解决的是另一个问题：前端需要按稳定 `itemId` 组织工具卡、思考块、正文和终答，而不是直接消费会话流中的每一个传输帧。`RunTimelineQueryService.query` 从账本读取 run replay，返回全部 committed timeline items，按 `orderKey/subOrder/itemId` 排序；`afterSeq` 只作为 live transport 游标，不用于过滤 committed 目录，否则新写入项 `updated_seq=0` 时会被错误丢弃。
Sources: [RunTimelineQueryService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/RunTimelineQueryService.java), [TimelineItemProjection.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineItemProjection.java)

`RunTimelineStreamService.open` 的顺序是“先挂 live 缓冲 → 再查并发送 committed snapshot → 最后 flush 缓冲”。这个顺序专门规避快照查询期间的新帧丢失：live 帧在 snapshot 尚未发出时进入 `pending`，release 后再统一发送；live 帧会被标记为 `transientItem=true`，从而与 committed 项区分。
Sources: [RunTimelineStreamService.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/RunTimelineStreamService.java), [RunTimelineStreamService.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/RunTimelineStreamService.java)

终态处理同样避免“先看到 live terminal、账本还没写完”的竞态。live 收到 `run.completed/failed/stopped` 时只设置 `completionRequested`，不会立即关闭流；随后重新查询账本，只有 snapshot 确认为终态才补发遗漏项、发送由账本构造的终态控制帧并关闭连接。`TIMEOUT` 对外映射为 `run.failed/status=failed`，`STOPPED` 映射为 `run.stopped/status=stopped`。
Sources: [RunTimelineStreamService.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/RunTimelineStreamService.java), [RunTimelineStreamService.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/RunTimelineStreamService.java), [RunTimelineStreamService.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/RunTimelineStreamService.java)

`LiveFrameBuffer.matches` 决定哪些会话帧属于当前 run：`run.*` 帧必须匹配 `requestId`，`stream.*` 控制帧允许通过，其他帧只有在 `runId/reqId` 为空或匹配时进入时间线；`eventSeq <= afterSeq` 的帧直接丢弃。空 `runId` 的容忍度很重要，因为某些过程帧只属于会话而不属于单一 run。
Sources: [RunTimelineStreamService.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/RunTimelineStreamService.java)

## 前端消费、游标与重连

前端的 SSE 适配层基于 `@microsoft/fetch-event-source`，统一处理 Authorization、401 刷新、`Last-Event-ID`、`Content-Type` 校验、JSON 解析和 `event.id` 回调。默认 `retryOnError=false`：POST 流不会自动重发，避免重复创建任务；GET 续接则由业务层显式建立，并携带上一次保存的游标。
Sources: [querySSE.ts](ui/src/utils/querySSE.ts), [querySSE.ts](ui/src/utils/querySSE.ts), [querySSE.ts](ui/src/utils/querySSE.ts)

主对话 `sendMessage` 先 `await submitAgentQuery`，成功后用 `buildAgentSessionStreamUrl` 打开会话流，并把 `readSessionCursor(sessionId)` 作为 `lastEventSeq`；收到每帧时通过 `handleEventId` 更新会话游标。若连接在建立前失败，前端执行 `failBeforeStreamOpened`；若已打开后断开，则不重发 POST，而是保存 follow 上下文并调用 `scheduleFollowReconnect`。
Sources: [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [agentRun.ts](ui/src/services/agentRun.ts)

follow 连接在 `handleMessage` 中消费正文、工具、计划、HITL 和后台结算事件；在错误或 EOF 时，根据是否已经收到帧、是否已有活跃 run、是否处于 HITL 等待等状态决定“重连”“账本回放收口”或“停止观察”。空流尤其不能盲目重连：若一条帧都没有收到，后端可能已经没有投影，前端应改走 run replay，由账本终态决定是否结束，否则会永久停在 loading。
Sources: [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [stream/plans.ts](ui/src/components/ChatView/stream/plans.ts)

`shouldMarkStreamGap` 明确规定：全量回放期间 `eventSeq` 跳号不是丢包，因为服务端会按落库边界压缩中间 delta；只有实时连接上 `eventSeq > lastEventSeq + 1` 才被视为真正缺口。同理，`resolveFollowInitialEventSeq` 优先采用本次连接实际应用到的游标，而不是刷新前保存的旧水位，避免跳过尚未补出的历史帧。
Sources: [stream/plans.ts](ui/src/components/ChatView/stream/plans.ts), [stream/plans.ts](ui/src/components/ChatView/stream/plans.ts)

run 时间线 Hook 使用 `useRunTimeline` 订阅 `buildRunTimelineStreamUrl({ requestId, afterSeq: seqRef.current })`。带 `itemId` 的 canonical 帧进入 `TimelineStore`；不带 `itemId` 的 `run.*` 帧只作为控制帧更新状态；`WAITING_INPUT` 的 `stream.follow_idle` 被视为稳定停驻态而不是断线；普通非终态关闭会按指数退避重连，最多 20 次。
Sources: [useRunTimeline.ts](ui/src/hooks/useRunTimeline.ts), [useRunTimeline.ts](ui/src/hooks/useRunTimeline.ts), [useRunTimeline.ts](ui/src/hooks/useRunTimeline.ts)

历史与实时时间线的合并由 `useSessionTimeline` 统一：历史接口建立底稿，实时项随后追加或升级；状态取“更终态”的一方，避免历史响应晚到把 `SUCCESS` 回退成 `RUNNING`。只有旧 run 没有 canonical `timelineItems` 时，才保留只读兼容帧 `replayFrames`。
Sources: [useSessionTimeline.ts](ui/src/hooks/useSessionTimeline.ts), [useSessionTimeline.ts](ui/src/hooks/useSessionTimeline.ts)

前端还提供 `session-run-submitted` 与 `session-run-wake` 两个 window CustomEvent，用于在同一浏览器内广播提交和唤醒意图。它们是 UI 内部协调机制，不等同于服务端 SSE 事件；诊断浏览器端状态时，应将它们与网络层帧分开观察。
Sources: [sessionEvents.ts](ui/src/events/sessionEvents.ts)

## 两类 SSE 流的对比

| 维度 | 会话级流 `/session/{sessionId}/stream` | run 时间线流 `/runs/{requestId}/timeline/stream` |
|---|---|---|
| 观察粒度 | session，包含主/子 Agent 的活投影与会话控制帧 | 单个 requestId 的 canonical items |
| 数据源 | `SessionProjectionRegistry` + 投影回放缓冲 + 事件总线 | 账本 committed snapshot + live 会话帧缓冲 |
| 游标 | `lastEventSeq` / `Last-Event-ID` | `afterSeq` / `Last-Event-ID` |
| live 身份 | 原始传输帧，`transient` 依来源而定 | live 项强制 `transientItem=true` |
| 终态策略 | `follow_idle/follow_pending` 表达 attach 状态；投影注销时 complete | 必须回查账本后发送 committed 终态控制帧 |
| 典型消费方 | 主聊天正文、工具流、HITL、后台结算 | 会话时间线、子 Agent 详情、历史/实时统一渲染 |

 Sources: [AgentSessionStreamHub.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/AgentSessionStreamHub.java), [RunTimelineStreamService.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/RunTimelineStreamService.java), [RunTimelineQueryService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/RunTimelineQueryService.java), [useSessionTimeline.ts](ui/src/hooks/useSessionTimeline.ts)

## 诊断顺序与关键不变量

排查“请求已返回但前端没有流”时，应按以下顺序验证：POST 是否返回 `accepted=true` 和有效 `requestId`；GET session stream 是否成功建立并返回 `text/event-stream`；`authorizeAndAttach` 的结果是 `ATTACHED`、`PENDING` 还是 `IDLE`；前端保存的 `lastEventSeq` 是否越过服务端仍可回放的帧；投影是否因 `stream_settle` 或 `complete` 注销。这个顺序能把入口、权限、attach、回放和生命周期五类问题分开。
Sources: [AgentIngressHttpMapper.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/mapper/AgentIngressHttpMapper.java), [AgentRunFollowApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/AgentRunFollowApplicationService.java), [AgentStreamProjection.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentStreamProjection.java)

排查“时间线缺项或终态闪动”时，应检查 run 时间线是否遵循了 live buffer → committed snapshot → flush 的顺序，是否把 live terminal 错误地当作可立即关闭依据，以及前端是否把带 `itemId` 的 run-final item 误判为无身份控制帧。`run.completed` 同时可能作为时间线项和流控制帧出现，身份字段比事件名更适合作为判别依据。
Sources: [RunTimelineStreamService.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/RunTimelineStreamService.java), [RunTimelineStreamService.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/RunTimelineStreamService.java), [useRunTimeline.ts](ui/src/hooks/useRunTimeline.ts)

贯穿全链路的关键不变量可以概括为四条：**POST 不承载业务流，GET 不创建 run；`eventSeq` 是回放与去重的唯一传输游标；终态以账本为准，不以 live 帧单独为准；客户端断开只释放观察资源，不改变 Agent 运行状态。** 这些不变量解释了为什么系统愿意维护投影缓冲、watermark、两套 SSE 端点和复杂的 follow 状态机。
Sources: [AiAgentController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java), [AgentStreamProjection.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentStreamProjection.java), [RunTimelineStreamService.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/RunTimelineStreamService.java), [AgentSessionStreamHub.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/AgentSessionStreamHub.java)

## 下一步阅读

事件抵达前端之后，下一步是理解这些帧如何驱动推理循环和工具执行，见 [ReAct 循环与工具执行管线](./10-react-xun-huan-yu-gong-ju-zhi-xing-guan-xian.md)。若要深入 `eventSeq` 如何与账本事实、历史回放和执行审计关联，继续阅读 [执行账本与历史回放](./11-zhi-xing-zhang-ben-yu-li-shi-hui-fang.md)。前端如何把 canonical timeline 渲染为对话、工具卡和工作区状态，见 [React 工作台与流式渲染](./25-react-gong-zuo-tai-yu-liu-shi-xuan-ran.md)；而 LLM 自身流式协议如何进入 `AgentStreamEvent`，见 [LLM 调用与协议路由](./9-llm-diao-yong-yu-xie-yi-lu-you.md)。