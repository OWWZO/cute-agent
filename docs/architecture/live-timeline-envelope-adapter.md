---
title: Live SSE 到 Timeline 信封增强层
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: case stream enricher + live timeline adapter
source_zread:
supersedes:
superseded_by:
---

# Live SSE 到 Timeline 信封增强层

## 它解决什么问题

本文说明实时 SSE 帧在发布前如何被补成 canonical timeline envelope，以及增强失败时如何降级，不影响主循环。

## 当前系统怎么做

`AgentTimelineFrameEnricher` 在 Case 运行时边界读取事件类型和 eventData，把控制帧映射为 `stream.*`、`background.task.settled`、`run.wake*` 等 timeline 事件。`AgentStreamProjection` 在发送前调用增强层；增强失败只记 warning，不阻断主 SSE 循环。

`SubAgentSessionStreamPortAdapter` 保证子 Agent 明细不进入父流 timeline，只保留必要的父子边界事件。

## 模块边界

- `case/.../stream/AgentTimelineFrameEnricher.java`
- `case/.../stream/AgentStreamProjection.java`
- `case/.../stream/SubAgentSessionStreamPortAdapter.java`
- `reference/canonical-event-envelope.md`：字段契约。

## 主调用链

1. 领域层产生 SSE 事件。
2. `AgentStreamProjection` 准备发送。
3. `AgentTimelineFrameEnricher` 按事件类型补 timeline envelope。
4. 控制帧映射为 `stream.*` / background / wake 事件。
5. 增强失败记录 warning，原 SSE 仍发送。
6. 子 Agent 明细被隔离在子流。

## 关键不变量

- 增强层不能阻断主流。
- 控制帧不能变成终答候选。
- 子 Agent 明细不能进入父流 timeline。
- live envelope 字段必须与账本 canonical envelope 一致。
- 增强失败要可观测，但不能影响用户可见主循环。

## 已知偏差

- `canonical-event-envelope.md` 写字段契约，本文写谁在何时增强和失败如何降级，两者不是重复。

## 相关决策

- 增强放在 Case 层，不污染 domain stream。
- 失败降级优先保证流不中断。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentTimelineFrameEnricher.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentStreamProjection.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/SubAgentSessionStreamPortAdapter.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SseEmitterAgentSessionStreamTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/stream/SessionInboxStreamSettleTest.java`
- 修改检查清单：
  - 是否改变控制帧映射？
  - 是否让增强失败阻断主流？
  - 是否让子 Agent 明细进入父流？
  - 是否与账本字段契约一致？
