---
title: 精选会话公网发布与只读行边界契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: featured conversations + public read-only rows
source_zread:
supersedes:
superseded_by:
---

# 精选会话公网发布与只读行边界契约

## 它解决什么问题

精选会话把内部 session 发布成公网卡片和详情页。本文说明公网入口的边界：列表只展示 ONLINE 记录，详情先确认发布状态，正文只读 `rows` 快照，不提供 run 级 replay。

## 适用范围

- 首页精选卡片、精选列表和公开详情。
- 公开只读行的发布状态校验。
- 管理端发布状态与前端公开页面的一致性。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/featured/FeaturedConversationPublicQueryApplicationService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/entity/FeaturedConversation.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentFeaturedConversationController.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/FeaturedConversationAdminController.java`
  - `ui/src/pages/FeaturedConversations/view.tsx`
  - `ui/src/pages/FeaturedConversationDetail/view.tsx`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/FeaturedConversationPublicQueryApplicationServiceTest.java`
- 已知漂移：
- 功能矩阵此前只登记“精选会话管理”，没有覆盖公网只读入口的边界。

## 查询契约

- `queryHomeCards(limit)`：从 `queryOnlineList(0, limit)` 读取 ONLINE 精选，limit 至少为 1。
- `queryPublicList(pageNo, pageSize)`：页码和大小都归一到至少 1，total 来自 `countOnline()`，列表来自 `queryOnlineList(offset, pageSize)`。
- `queryDetail(featuredId)`：空白 id 返回 null；不存在或状态不是 `ONLINE` 返回 null。
- 详情中 `contentAvailable` 由历史分页是否存在决定；缺失时 `contentUnavailableReason = session_history_missing`。
- `querySessionRows(featuredId, tailRuns, detail)`：校验上线状态后，直接返回该
  session 的 canonical `ConversationSnapshot`；详情页只消费这份行快照，
  不从 `replayFrames` 拼展示事实。
- 详情响应只返回轻量历史摘要 `history`（会话元数据与 run 摘要），
  正文一律走 `/rows`；不存在 run 级 replay 端点。

## 公开行接口

`GET /api/agent/featured-conversations/{featuredId}/rows` 返回与真实会话同构的
`ConversationSnapshot`（`rows / state / status / latestRequestId`）。

`GET /api/agent/featured-conversations/{featuredId}/sub-sessions/{childSessionId}/rows`
返回同一协议的只读子会话快照。服务端先校验父级精选已上线，再校验
`childSessionId` 出现在父会话的 `state.subagents.childSessionIds` 或派发行里，
避免通过公开接口读取任意 session。

- 只读账本投影，不建 SSE、不触发任何执行。
- 前端把快照写入只读 projection store，再通过 `ChatView.readOnlyProjection`
  渲染；工具卡、HITL、Todo 与终答与实时会话共用同一套渲染器。
- 精品详情里打开子 Agent 面板时，前端按上述子会话端点加载 canonical 行，
  不订阅实时 SSE，也不显示续聊输入框。
- `tailRuns` 缺省由前端传 100；`detail` 语义与普通会话 `rows` 接口一致。

## 关键不变量

- 只有 `ONLINE` 精选可被公开列表和详情使用。
- 公开入口不存在按 `requestId` 读 run 的路径，避免横向读取其它 session。
- 上线状态检查必须在读取投影之前完成。
- 公开行接口同样先校验上线状态，再读投影；不能按 `sessionId` 裸读。
- 公开详情、公开行接口及只读子会话行接口都在 JWT 过滤器白名单内；其中
  `/{featuredId}/rows` 必须先校验精选已上线，不允许借白名单绕过发布状态。
- 精品详情里打开子 Agent 面板时，子会话轨迹必须走只读 canonical 快照，
  不能建立 rows SSE，也不能因为 store 为空而长期停在“正在加载会话轨迹…”。
- 卡片和详情的 `contentLastActiveAt` 来自 session 历史摘要，不来自精选行自身。
- 公开内容缺失要明确给出 reason，不能伪装成空内容。

## 失败模式

| 失败模式 | 表现 | 处理 |
|---|---|---|
| 按 requestId 读公开 run | 可横向读取其他 session 的 run | 不提供 run 级公开端点，正文只走 `rows` |
| 未上线仍可读 | 管理端下线后公网仍可访问 | 状态检查在投影查询之前 |
| 对象存在但内容为空 | 页面显示空白 | 用 `contentAvailable` 和 reason 明确表达 |
| 历史接口为 null | NPE 或误报成功 | 用 null 分支生成 unavailable |
| 子 Agent 面板去连实时子会话 | 公共页面无登录态/无 SSE，轨迹一直加载中 | 只读加载 canonical 快照，禁用输入框与实时订阅 |

## 修改检查清单

- 是否改变 ONLINE 状态判定？
- 是否新增了绕过 `featuredId` 的 run 级读取路径？
- 是否把投影查询提前到状态校验之前？
- 是否同步前端 unavailable 展示？
- 是否同步 `FeaturedConversationPublicQueryApplicationServiceTest`？

## 相关文档

- `docs/reference/api-catalog.md`
- `docs/architecture/session-preview-contract.md`
- `docs/reference/database-schema.md`
