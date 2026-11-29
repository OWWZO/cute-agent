---
title: 上下文用量分段与计量契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: ContextUsagePayload + run summary + ContextMeter
source_zread:
supersedes:
superseded_by:
---

# 上下文用量分段与计量契约

## 它解决什么问题

说明输入框上下文环怎样从后端获取分段 token 用量，以及估算值、实测 prompt_tokens 和未分类占用怎样区分。

## 适用范围

- `ContextUsagePayload`
- `ExecutionLedgerQueryServiceImpl.queryRunContextUsage`
- `ConversationRunSummaryRespVO.contextUsage`
- `ui/src/components/GeneralInput/ContextMeter.tsx`
- 前端 chat / timeline service 消费点

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/ContextUsagePayload.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/ExecutionLedgerQueryServiceImpl.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/vo/ConversationRunSummaryRespVO.java`
  - `ui/src/components/GeneralInput/ContextMeter.tsx`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ExecutionLedgerQueryServiceTest.java`
  - `ui/src/components/ChatView/useConversationStream.test.ts`

## 字段 / 契约来源

`ContextUsagePayload` 字段：`sys`、`tools`、`history`、`files`、`max`、`used`、`estimatedTotal`、`promptTokens`、`completionTokens`、`source`。单位是 token。

后端优先使用真实 `prompt_tokens` 作为 `used`；没有实测值时回退到估算总量，再回退到 sys + tools + history。`source` 只能是 `estimate` 或 `measured`。

`files` 当前恒为 0：估算器没有文件级拆分，附件内容计入 `history`。这不是“未统计”，而是明确的归零语义。

前端 ContextMeter 用 `promptTokens` 作为 measured，用 sys/tools/history 绘制分段；measured 大于分段合计时显示“未分类”。compact 预览会按比例减少 history。

## 默认值与不变量

- `max` 至少为 1，表示模型窗口。
- `used` 优先实测，估算不能伪装成 measured。
- `estimatedTotal` 与 `used` 可以不同，前端必须分别处理。
- `files=0` 时不能显示成缺失字段。
- run summary 中的 contextUsage 与单条 invocation 的 usage 来源必须可解释，不能混算。

## 修改检查清单

- 是否改变 source 枚举？
- 是否让估算值覆盖真实 prompt_tokens？
- 是否改变文件 token 归属？
- 是否同步前端分段与未分类逻辑？
- 是否补齐 run summary 聚合测试？
