---
title: 排障：提交成功但没有服务端事件
type: runbook
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: ui + trigger + case + domain
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 排障：提交成功但没有服务端事件

## 症状

提交任务返回 `accepted=true`，但前端时间线一直 loading，或 GET 流没有可见事件。

## 先检查哪里

1. POST 是否返回有效的 `sessionId` 与 `requestId`。
2. GET 是否返回 `text/event-stream`。
3. `authorizeAndAttach` 的结果是 `ATTACHED`、`PENDING` 还是 `IDLE`。
4. 前端保存的 `lastEventSeq` 是否越过服务端可回放窗口。
5. 投影是否已经注销，或账本是否已经终态。

## 常见原因

- 把 POST 当作流通道使用。
- GET 打开时机与投影创建错开。
- 刷新后使用了过旧或过大的游标。
- 把 `follow_idle` 当成真正断线。
- live terminal 与账本终态竞态。

## 对应代码入口

- `AiAgentController`、`AgentSessionStreamController`。
- `AgentSessionStreamHub`、`AgentRunFollowApplicationService`。
- `AgentStreamProjection`、`AgentConversationProjectionController`、`SessionProjectionService`。
- `ui/src/components/ChatView/useConversationStream.ts`、`ui/src/conversation/data/useConversationProjection.ts`。

## 验证方式

- 用最小任务复现，记录 POST 响应、GET 首帧、游标和终态帧。
- 对照 `docs/architecture/request-flow.md` 的四条不变量。

## 回滚或降级方式

- 不重发 POST；只重建 GET 观察流。
- 没有投影时改走账本回放，由终态决定是否结束。
- 保留浏览器游标和日志，避免重复执行任务。

## 相关文档

- `docs/architecture/request-flow.md`
- `docs/architecture/timeline-render-contract.md`
- `docs/architecture/runtime/README.md`
