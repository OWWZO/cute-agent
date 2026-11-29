---
title: 精选会话公网发布与 replay 越权边界契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: featured conversations + public replay authorization
source_zread:
supersedes:
superseded_by:
---

# 精选会话公网发布与 replay 越权边界契约

## 它解决什么问题

精选会话把内部 session 发布成公网卡片和详情页。本文说明“公开可见”与“可 replay”不是一回事：列表只展示 ONLINE 记录，详情需要先确认发布状态，replay 还要证明 `requestId` 属于该精选会话绑定的 session。

## 适用范围

- 首页精选卡片、精选列表和公开详情。
- 公开 replay 的发布状态与 run 归属校验。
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
  - 功能矩阵此前只登记“精选会话管理”，没有覆盖公网 replay 的越权边界。

## 查询契约

- `queryHomeCards(limit)`：从 `queryOnlineList(0, limit)` 读取 ONLINE 精选，limit 至少为 1。
- `queryPublicList(pageNo, pageSize)`：页码和大小都归一到至少 1，total 来自 `countOnline()`，列表来自 `queryOnlineList(offset, pageSize)`。
- `queryDetail(featuredId)`：空白 id 返回 null；不存在或状态不是 `ONLINE` 返回 null。
- 详情中 `contentAvailable` 由历史分页是否存在决定；缺失时 `contentUnavailableReason = session_history_missing`。
- `queryRunReplay(featuredId, requestId)`：任一参数为空抛 `IllegalArgumentException`；精选不存在或未上线抛错；run 摘要不存在或 run.sessionId 与精选 sessionId 不一致抛错；最后才进入完整 projector。

## 关键不变量

- 只有 `ONLINE` 精选可被公开列表、详情和 replay 使用。
- replay 不能只按 `requestId` 查询，必须先做 run 摘要归属校验。
- 越权或离线检查必须在 projector 之前完成。
- 卡片和详情的 `contentLastActiveAt` 来自 session 历史摘要，不来自精选行自身。
- 公开内容缺失要明确给出 reason，不能伪装成空内容。

## 失败模式

| 失败模式 | 表现 | 处理 |
|---|---|---|
| 只看 featuredId 就 replay | 可横向读取其他 session 的 run | 先查精选，再查 run 摘要并比对 sessionId |
| 未上线仍可 replay | 管理端下线后公网仍可访问 | 状态检查在 run 查询之前 |
| 对象存在但内容为空 | 页面显示空白 | 用 `contentAvailable` 和 reason 明确表达 |
| 历史接口为 null | NPE 或误报成功 | 用 null 分支生成 unavailable |

## 修改检查清单

- 是否改变 ONLINE 状态判定？
- 是否绕过 `queryRunSummary` 的归属校验？
- 是否把 projector 提前到状态校验之前？
- 是否同步前端 unavailable 展示？
- 是否同步 `FeaturedConversationPublicQueryApplicationServiceTest`？

## 相关文档

- `docs/reference/api-catalog.md`
- `docs/architecture/session-preview-contract.md`
- `docs/reference/database-schema.md`
