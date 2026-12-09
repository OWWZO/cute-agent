---
title: 会话跟随附加与活投影生命周期契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: case run follow + projection registry
source_zread:
supersedes:
superseded_by:
---

# 会话跟随附加与活投影生命周期契约

## 结论

`AgentRunFollowApplicationService` 不重新触发 Agent，它只把当前观察者接到已经存在的 run 投影上；活投影优先于账本快照，账本仍在 RUNNING 但投影未 ready 时返回 PENDING。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/AgentRunFollowApplicationService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/SessionProjectionRegistry.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/StaleSessionProjections.java`
- 保护测试：
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/stream/AgentStreamProjectionCompletionTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentSessionStreamHubTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/stream/SessionEventClockTest.java`
  - `ui/src/conversation/data/useConversationProjection.ts`
  - `ui/src/hooks/useRunTimeline.ts`
- 已知漂移：
  - `docs/architecture/runtime/sse-stream.md` 只写 ATTACHED / PENDING / IDLE 三类结果。

## 附加状态机

跟随流程：

1. 先查询 `SessionProjectionRegistry` 的活投影。
2. 有活跃 run 时，优先按 `requestId` 筛选投影。
3. 多个投影按 `eventSeq` 排序回放，保证时间线顺序稳定。
4. 投影未 ready 但账本仍是 RUNNING，返回 PENDING。
5. 没有活投影且没有活跃 run，返回 IDLE。
6. 有活投影且 ready，返回 ATTACHED 并绑定观察流。

## 陈旧投影

`StaleSessionProjections.complete()` 只关闭旧快照投影，不重新读取注册表。这是为了避免已经过期的投影把观察者带回旧 run；新的 attach 必须重新走完整状态机。

## 前端职责

`useConversationProjection.ts` 与 `useRunTimeline.ts` 根据 ATTACHED / PENDING / IDLE
决定是订阅流、等待还是回查历史。前端不能因为 IDLE 自动提交新 run，否则刷新页面会
重复触发 Agent。

## 关键不变量

- 跟随不会启动新 Agent。
- 活投影优先于账本快照。
- eventSeq 是回放排序依据。
- PENDING 表示“run 还在，但投影还没准备好”。
- 陈旧投影 complete 后不能被复用。

## 变更记录

- 2026-11-29：根据第 36 轮只读审计新增。
