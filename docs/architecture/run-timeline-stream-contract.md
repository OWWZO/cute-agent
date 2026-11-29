---
title: Run Timeline 流服务契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: trigger run timeline stream + case query
source_zread:
supersedes:
superseded_by:
---

# Run Timeline 流服务契约

## 结论

`RunTimelineStreamService` 用“先订阅 live buffer，再查 committed snapshot，最后 flush buffer”的顺序，保证刷新续接时既不丢帧也不把 live 终态当最终账本终态。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/RunTimelineStreamController.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/RunTimelineStreamService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/RunTimelineQueryService.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/SseLifecycleSupport.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/RunTimelineStreamServiceTest.java`
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/query/RunTimelineQueryServiceTest.java`
- 已知漂移：
  - `docs/architecture/runtime/sse-stream.md` 只说明两类通道区别。

## 开流顺序

1. 创建 `LiveFrameBuffer`，按 `requestId` 和 `afterSeq` 过滤。
2. 如果初始快照不是终态，先订阅 live event bus，把查询期间的新帧放进 buffer。
3. 查询 committed snapshot。
4. 发送 snapshot 中的 canonical items。
5. `buffer.release()`，把查询期间缓存的 live 帧按序 flush。
6. 如果已请求完成或 snapshot 已是终态，回查 Ledger 后发送 terminal。

## 过滤与匹配

- `afterSeq` 是 live transport 游标，不属于 durable timeline order。
- `run.*` 帧只匹配同一个 `requestId`。
- 其他帧允许 runId 为空，或匹配当前 `requestId`。
- live terminal（`run.completed` / `run.failed` / `run.stopped`）只设置 `completionRequested=true`，不直接关流。

## 终态

`RunTimelineQueryService` 从 Ledger 取 run 状态：

- `SUCCESS` → `run.completed`
- `FAILED` / `TIMEOUT` → `run.failed`
- `STOPPED` → `run.stopped`
- `WAITING_INPUT` 不是终态

只有回查到终态 snapshot 后，才发送带 status、watermark、sessionId 的 terminal frame。

## 关键不变量

- 先订阅再查快照，避免查询窗口丢帧。
- buffer release 后才能发送实时帧。
- live 终态只是完成信号，不是最终事实。
- terminal 必须以 Ledger 为准。
- abort 时关闭 buffer 并退订，避免泄漏。

## 变更记录

- 2026-11-29：根据第 34 轮只读审计新增。
