---
title: 旧会话流帧退役条件与删除清单
type: explanation
status: active
owner: wwz
created: 2026-12-28
last_reviewed: 2026-12-28
verified_commit: a1287b14d
scope: AgentSessionStreamFrame retirement + legacy session stream endpoint
source_zread:
supersedes:
superseded_by:
---

# 旧会话流帧退役条件与删除清单

## 结论先行

旧帧 `AgentSessionStreamFrame` 现在删不掉，但旧观察端点可以先退役。
两者必须分开看：

- 旧端点 `GET /api/agent/session/{sessionId}/stream` 前端生产代码
  零调用，只剩一个无调用方的 URL 构造导出与测试。它是纯兼容面，
  满足零调用观察期后可整段删除。
- 旧帧本身仍是实时投影的输入总线：运行时事件先被映射成旧帧，
  `ConversationLiveProjector` 只吃旧帧。删帧等于先把投影改成
  直消费运行时事件或账本增量，这是改造工程，不是删文件。

本文只登记条件与清单，本批不删任何代码。核实基线为本分支
`a1287b14d`（第 4 批收口），方法为全仓 `git grep` 生产者/消费者
与逐文件读签名，未做线上流量核实。

## 现状核实

### 生产者

| 生产者 | 产出 |
|---|---|
| `AgentStreamProjection.sendRuntimeEvent` | 主路径：`AgentStreamEvent` 经 handler 得 `AgentStreamResult`，`AgentStreamFrameMapper.toFrame` 映射成帧，`assignSeq` 赋 `eventSeq/seq` 并持久化水位，`AgentTimelineFrameEnricher` 补时间线信封字段，入回放缓冲后经事件总线发布 |
| `AgentStreamProjection` 静态构造 | `buildHeartbeat` / `buildFollowIdle` / `buildFollowPending` / 失败帧 |
| `SessionTitleApplicationService` | `session_title` 标题帧（另有直推投影的 notice 通道） |
| `BackgroundTaskAutoContinuationApplicationService` | `run_wake` / `run_wake_failed` 帧 |
| `BackgroundTaskUiSettlementAdapter` | `background_task_settled` 帧 |

帧字段分三组：时间线信封组（`protocolVersion/eventType/eventId/
seq/runId/itemId/parentItemId/agentId/kind/phase/itemStatus/
orderKey/subOrder/contentMode/delta/payload/transient`，由
enricher 写入）、旧传输组（`status/response/responseAll/finished/
useTimes/useTokens/resultMap/responseType/traceId/reqId/encrypted/
query/messages/packageType/errorMsg/eventSeq/retryMs`，由 mapper
写入）。实时投影实际只读旧传输组子集：`packageType/status/
finished/response/responseAll/resultMap/reqId/runId/query/errorMsg/
eventSeq`；信封组目前只有旧端点序列化与回放缓冲在消费。

### 消费者

| 消费者 | 依赖方式 |
|---|---|
| `SessionProjectionService.LiveSession` | 唯一生产订阅者：两处 `subscribePersistent(sessionId, session::onFrame, ...)`（建活投影与 run 间恢复订阅），`apply` 先抽 notice、再 `projector.onFrame(frame)`、再按生命周期帧刷新子 Agent 名册/后台任务目录 |
| `ConversationLiveProjector.onFrame` | 854 行投影核心，输入类型就是旧帧 |
| `AgentSessionStreamHub`（trigger） | 实现 `AgentSessionEventBus`：发布分发、订阅管理、旧端点连接队列与心跳 |
| `AgentRunFollowApplicationService` | 旧端点跟随：回放缓冲 `replayAfter(lastEventSeq)`、idle/pending 帧 |
| `SseEmitterAgentSessionStream` + `AgentStreamResponseMapper` | 旧帧转 SSE 事件与 `AgentStreamResponseVO`；前者还被 DataAgent 复用作通用 SSE 出口 |
| `ConversationRunReplayVoMapper` | 已标 deprecated 的旧 replay 响应组装，经 frame mapper 与 response mapper 拼 VO；`toStatusLabel` 仍被历史/精选控制器使用，不能整文件删 |
| `AgentDiagnosticsOverviewController` | 只读 Hub 的 `connectionCount()` 做诊断计数 |
| 前端 | 生产代码零调用旧端点：`buildAgentSessionStreamUrl`（`ui/src/services/agentRun.ts`）无非测试调用方，`keepAlive/lastEventSeq` 只出现在该函数与测试；主对话与子会话都走 `rows/stream`。`activeRunStorage` 的 `lastEventSeq` 是本地游标存储，不发旧端点请求 |

### 实时与冷回放 parity 现状

冷回放不经旧帧：`coldProjection` 从账本 run 与 timeline item
经 `ConversationRowMapper.mapRun` 建行。实时经旧帧增量投影。
两者靠 `ConversationProjectionParityTest` 对齐，目前 4 个用例：
终答与工具身份、推理/工具/终答顺序、同 chunk 工具先于推理的
到达顺序、子 Agent 身份；断言口径是 rowId/kind/status/正文/
工具与子 Agent 身份逐字段一致、orderKey 同号段相对顺序一致，
不比时间戳。缺口：HITL 等待与结算、后台唤醒/结算帧、标题帧、
失败与停止终帧、summary 档截断没有 parity 用例——这些正是
删帧改造最容易漂移的面，退役前必须先补齐（见前置条件）。

## 退役前置条件（可度量）

### A. 旧端点退役（可先行）

1. 零调用观察：给 `AgentSessionStreamController.stream` 与
   Hub `open` 加计数日志或指标（按 keepAlive 分开），连续
   14 天且覆盖至少一次完整发布周期内调用数为 0。当前无此
   指标，只有诊断用的 `connectionCount()` 瞬时值，不能替代。
2. 前端死代码先删：`buildAgentSessionStreamUrl` 及其测试、
   `querySSE.test` 里旧 URL 样例改为 rows/stream 样例；
   `git grep 'session/.*/stream' -- ui/src` 只剩 rows/stream。
3. 外部调用方确认：cute-tool、脚本、渠道适配无旧端点引用
   （本批 grep 仅覆盖本仓；部署侧脚本需人工确认一次）。

### B. 旧帧退役（改造工程）

1. 投影直消费：`ConversationLiveProjector` 输入改为运行时
   事件结果（`AgentStreamResult` 加 request 上下文）或账本
   增量，`SessionProjectionService` 的 notice 抽取与目录
   刷新判定同步改判据；标题/唤醒/后台结算三类旁路帧改为
   类型化内部事件直达投影，不再借帧的 `packageType` 分发。
2. parity 补齐并全绿：新增 HITL、后台唤醒/结算、标题、
   失败/停止、summary 档五组实时对冷回放用例；改造后
   同一用例集不改断言通过。
3. 序号与水位迁移：`eventSeq` 赋序、`SessionEventClock`
   水位持久化、回放缓冲的职责在新链路有明确归属（增量
   日志水位已独立存在，需确认无其他读者依赖旧水位，
   包括子会话续聊与渠道恢复路径）。
4. 信封组字段清零确认：`git grep` 证明时间线信封组字段
   除 enricher 写入外无生产读者后，才随帧一并删；若
   timeline item 仍需信封，保留在 domain 的
   `TimelineItemView` 侧，不回流到帧。

## 删除清单与顺序

每步独立提交、独立验证，前一步不绿不进下一步。

1. 前端死代码：删 `buildAgentSessionStreamUrl` 与对应测试，
   改 `querySSE.test` 样例。验证：前端单测与 `tsc`，
   grep 旧端点零命中（rows/stream 除外）。
2. 旧端点与跟随：删 `AgentSessionStreamController`、
   `AgentRunFollowApplicationService`、`StreamFrameConsumer`、
   `AgentRunController.resolveLastEventSeq`；Hub 删 `open`
   及连接队列/心跳，只留事件总线职责；诊断计数改读行流
   连接数或直接下线该字段。验证：后端编译与相关测试，
   手工确认 rows/stream、子会话详情、渠道会话不受影响。
3. 投影直消费改造（B1–B3）：投影与旁路事件切换输入，
   事件总线改为类型化内部事件。验证：parity 全集、
   `ConversationLiveProjectorTest`、`ConversationResumeTest`、
   真实浏览器长会话与刷新恢复。
4. 旧帧本体：删 `AgentSessionStreamFrame`、
   `AgentStreamFrameMapper`、`AgentTimelineFrameEnricher`
   （信封职责按 B4 归属）、`AgentSessionStream.sendFrame`、
   回放缓冲与 `replayAfter`、`AgentStreamResponseMapper` 与
   `AgentStreamResponseVO`、旧 replay VO 组装的 deprecated
   部分；`SseEmitterAgentSessionStream` 保留给 DataAgent
   但去掉旧帧分支。验证：全仓 grep 旧帧零命中（归档文档
   除外），后端全量相关测试，16 个引用旧帧的测试文件
   逐个迁移或删除、不许整批跳过。
5. 文档收口：更新本文件状态为已退役，修正
   `session-follow-and-live-projection-contract.md`、
   `live-timeline-envelope-adapter.md` 与各控制器里
   「观察流走旧端点」的注释，API 目录与事件目录同步。

## 风险

- 隐藏调用方：旧端点可能被部署脚本、渠道或旧版前端缓存
  调用，零调用观察期是唯一防线，跳过它直接删端点最危险。
- 投影漂移：实时与冷回放双路径靠 parity 用例兜底，缺口
  五组未补前改造，漂移只会在刷新后行集合变化时暴露。
- 顺序与水位：旧帧赋序同时服务回放、去重与水位持久化，
  新链路若漏掉任一职责，断线恢复与子会话续聊先出问题。
- 旁路帧语义：标题、唤醒、后台结算借 `packageType` 分发
  且有「run 已结束、订阅已关」的时序特例，类型化时必须
  逐个保留现有直推与补发行为。
- 诊断面：Hub 连接计数被诊断总览读取，删 Hub 前先定
  替代口径，避免诊断页静默归零被误读为无连接。
