---
title: Agent 流事件聚合与回放任务分组契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: domain stream accumulator + replay projector
source_zread:
supersedes:
superseded_by:
---

# Agent 流事件聚合与回放任务分组契约

## 结论

`AgentStreamAccumulator` 是后端流式事件的运行时聚合状态，负责 taskId、排序、计划块、子任务容器、plannerRoundId 和单次回放查询缓存；它不负责 HTTP 包装或账本持久化。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/stream/AgentStreamAccumulator.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/handler/BaseAgentStreamEventHandler.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ReplayProjector.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/projector/ToolInvocationProjectorRegistry.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/AgentStreamAccumulatorTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/stream/AgentStreamAccumulatorSubTaskTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/llm/StreamResponseHandlerAccumulatorTest.java`
- 已知漂移：
  - 本文描述后端聚合状态；前端 canonical timeline 渲染另见 `docs/architecture/timeline-render-contract.md`。

## 聚合状态

`AgentStreamAccumulator` 保存：

- `orderMapping`：按 key 记录出现次数，提供稳定的 `getAndIncrOrder()`。
- `taskId`：当前任务组 id；`renewTaskId()` 会换 id 并把 `taskOrder` 重置为 1。
- `initPlan`：标记计划是否已经初始化，首次 `markPlanInitialized()` 返回 true。
- `streamTaskMessageType`：需要进入任务流的消息类型，如 `html`、`markdown`、`knowledge`、`deep_search`、`tool_thought`、`llm_reasoning`、`tool_call`、`tool_call_delta`、`data_analysis`。
- `resultMap`：任务、子任务、plannerRoundId 等聚合结果。
- `replayLookupCache`：单次回放内的附属查询缓存，不参与序列化和比较。

## 任务与子任务容器

- `setResultMapTask()` 向 `resultMap.tasks` 追加一个任务容器。
- `setResultMapSubTask()` 把子任务挂到最后一个 task 容器：
  - 没有 tasks 时先建一个空任务列表。
  - 最后一个元素是列表时直接追加。
  - 外部传入不可变列表时复制成可变列表，避免把异常抛给流式链路。
  - 最后一个元素不是列表时重建子任务容器。

这套结构保证计划块、工具卡、正文片段和子任务在实时流与历史回放中保持同一分组方式。

## plannerRoundId

`PLANNER_ROUND_ID_KEY` 固定为 `plannerRoundId`：

- `setPlannerRoundId()` 对空白值执行移除，避免回放里残留空标记。
- `getPlannerRoundId()` 统一转成字符串，兼容不同来源的数字类型。

## 回放查询缓存

`replayLookupCache` 的键必须包含记录类型与 sessionId，避免同一次回放里不同类型记录互相污染。它只在一次 `projectHistory` 生命周期内复用，不写入持久化结果。

## 关键不变量

- 所有可变的聚合方法都是 synchronized，流式事件可能并发到达。
- `renewTaskId()` 同时重置 taskOrder，防止新任务沿用旧序号。
- 子任务容器必须是可变列表，否则会发生UnsupportedOperationException。
- 附属查询缓存不能进入序列化状态。
- 后端聚合与前端时间线投影是两层职责，不能互相替代。

## 变更记录

- 2026-11-29：根据第 31 轮只读审计新增。
