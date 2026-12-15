---
title: 会话历史 Keyset 游标分页契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-14
verified_commit: 86e17304
scope: conversation list and run history pagination cursors
source_zread:
supersedes:
superseded_by:
---

# 会话历史 Keyset 游标分页契约

## 它解决什么问题

说明会话列表和单会话 run/history 分页使用的 opaque cursor 格式、安全校验，以及消费方必须做的跨 session 校验。

## 适用范围

- `/sessions?after=` 会话列表分页。
- 会话列表接口的 `query` 参数用于侧栏会话全局搜索；该模式返回平铺结果，不返回 cursor。
- `/sessions/{sessionId}?after=` 历史明细分页。
- `ConversationSessionCursor` 与 `RunCursor`。
- `KeysetCursorCodec` 编解码框架。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/KeysetCursorCodec.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/ConversationSessionCursor.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/RunCursor.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationHistoryController.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/cursor/KeysetCursorCodecTest.java`

## 字段 / 契约来源

`KeysetCursorCodec` 统一负责 Base64url 包装、版本头、读尽校验和异常归一。字符集必须是 `[A-Za-z0-9_-]+`，编码长度上限 512，版本头固定为 1，解码后不允许尾随字节。

`ConversationSessionCursor` 的字段是 `lastActiveAt` + `id`，要求 `id > 0`。`RunCursor` 的字段是 `sessionId` + `createTime` + `id`，要求 sessionId/createTime 非空且 `id > 0`。

Controller 在列表接口解码 `after`，在详情接口把 `after` 交给 replay service。任何消费 RunCursor 的查询路径都必须先调用 `matchesSession(sessionId)`，否则会把别的会话 keyset 应用到当前会话。

会话列表接口传入非空 `query` 时与 `after` 是互斥使用场景：Controller 调用 `searchRecentSessions`，按当前用户可见范围匹配 `title` 或 `latest_query_text`，返回平铺结果，`hasMore=false`。本次前端传 `limit=100`，服务端也按 `MAX_RECENT_SESSION_PAGE_SIZE=100` 截断；搜索不是无界查询。前端搜索态不得继续用 `nextCursor` 做滚动分页，清空搜索后恢复普通 keyset 列表。

## 默认值与不变量

- cursor 对调用方不透明，调用方只能回传 `nextCursor`。
- 非法 cursor 一律归一化成 `IllegalArgumentException`，调用方按 400 处理。
- 未来版本、尾随数据、截断 payload、非 base64url 字符全部拒绝。
- cursor 未签名，因此跨 session 校验是调用方责任，不是编码层责任。
- `nextCursor` 缺失且 `hasMore=true` 时，前端不能自行拼 cursor。

## 修改检查清单

- 是否改变版本头或字段顺序？
- 是否放宽字符集、长度或尾随数据校验？
- 是否在所有 RunCursor 消费点做 `matchesSession`？
- 是否同步前端分页合并逻辑？
- 是否确认搜索模式不会与普通游标分页混用？
