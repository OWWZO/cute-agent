---
title: 上下文用量分段与计量契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-13
verified_commit: 86e17304
scope: ContextUsagePayload + run summary + ContextMeter
source_zread:
supersedes:
superseded_by:
---

# 上下文用量分段与计量契约

## 它解决什么问题

说明输入框上下文环怎样从后端获取窗口占用和输入侧分项，以及 `used = prompt + completion`、展示估算和压缩预算为何必须分开。

## 适用范围

- `ContextUsagePayload`
- `ContextUsageEstimator` / `ContextUsageBreakdownItem` / `ContextUsageBreakdownCodec`
- `ExecutionLedgerQueryServiceImpl.queryRunContextUsage`
- `ConversationRunSummaryRespVO.contextUsage`
- `ui/src/components/GeneralInput/ContextMeter.tsx`
- 前端 chat / timeline service 消费点

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/ContextUsagePayload.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/ContextUsageEstimator.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/ExecutionLedgerQueryServiceImpl.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/vo/ConversationRunSummaryRespVO.java`
  - `ui/src/components/GeneralInput/ContextMeter.tsx`
  - `ui/src/components/GeneralInput/contextMeterModel.ts`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ExecutionLedgerQueryServiceTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/llm/ContextUsageEstimatorTest.java`
  - `ui/src/components/ChatView/useConversationStream.test.ts`
  - `ui/src/components/GeneralInput/contextMeterModel.test.ts`

## 字段 / 契约来源

`ContextUsagePayload` 字段：`sys`、`tools`、`history`、`files`、`max`、`used`、`estimatedTotal`、`promptTokens`、`completionTokens`、`source`、`breakdown`、`method`、`confidence`、`tokenizer`。单位是 token。

有实测值时 `used = promptTokens + completionTokens`，表示这一轮结束后窗口被占用了多少；没有实测值时回退到估算总量，再回退到 sys + tools + history。`source` 只能是 `estimate` 或 `measured`。

`promptTokens` 已包含 cached read/write，禁止再加 `cachedPromptTokens`；`completionTokens` 只进入顶部 `used` 和独立 `reply` 项/段，不进入输入分项。

输入分项固定为：`system_prompt`、`openui_protocol`、`long_term_memory`、`meta_user_context`、`skills`、`tool_prompt`、`system_tool_schemas`、`mcp_tool_schemas`、`messages`。`tool_prompt` 当前通常为 0，不渲染。

`files` 当前恒为 0：估算器没有文件级拆分，附件内容计入 `history`。这不是“未统计”，而是明确的归零语义。

`meta_user_context` 是 `<session_env>` / `<system-reminder>` 等系统注入的 user 消息，前端 chip 显示为“环境”；它是明确来源，不是差额分类。

`system_prompt` 只保留基础 system 的剩余部分，前端 chip 显示为“系统提示词”；OpenUI 协议单独记为 `openui_protocol`（chip“智能界面”），LTM 使用规范 + LTM 快照单独记为 `long_term_memory`（chip“长期记忆”）。这两块都从 `system_prompt` 中切掉后再统计，不重复计数。

前端 ContextMeter 只认后端 `used`，不再优先用 `promptTokens` 覆盖。有 breakdown 时：先按各分项 chars 占合计的比例，把输入分项估算值分摊到实测 `promptTokens`；再把 `completionTokens` 作为独立 `reply` 项（chip“最终回复”）。分项百分比按分项 tokens 占 `used` 的比例计算，所以输入分项加 `reply` 正好等于 100%。token 数放在 chip tooltip；小于 1000 时显示整数，非零但小于 0.1% 时显示 `<0.1%`。没有 breakdown 的老数据只显示顶部总量，不再伪造“未分类”。

实时链路消费点在 `ui/src/components/ChatView/useConversationStream.ts` 的 `applyStreamEventData` → `readContextUsage` / `settleContextUsage`：

- measured 帧（`promptTokens > 0`）写入 `chat.contextUsage`，`used = promptTokens + completionTokens`，并标记 `source=measured`；
- estimate 帧（只有 `used` / 分段）在没有实测值时兜底展示，并标记 `source=estimate`；
- 同一轮内 estimate 不能覆盖 measured；新一轮从上一轮继承的 `carried` 快照允许被本轮 estimate 替换，随后仍由 measured 接管。

`context_usage` 只驱动 ContextMeter，不生成时间线行。

## 默认值与不变量

- `max` 至少为 1，表示模型窗口。
- `used` 有实测时为 `prompt + completion`，估算不能伪装成 measured。
- `estimatedTotal` 与 `used` 可以不同，前端必须分别处理。
- `breakdown` 只描述输入侧；`completion` 不进入 messages/tools/system 任何一类；前端 `reply` 项来自 `completionTokens`，不属于 breakdown。
- `files=0` 时不能显示成缺失字段。
- run summary 中的 contextUsage 与单条 invocation 的 usage 来源必须可解释，不能混算。

## 修改检查清单

- 是否改变 source 枚举？
- 是否让估算值覆盖真实 `used`？
- 是否把 completion 重复算进 breakdown？
- 是否改变文件 token 归属？
- 是否同步前端归一化分摊、百分比与 `reply` 项？
- 是否补齐 run summary 聚合测试？
