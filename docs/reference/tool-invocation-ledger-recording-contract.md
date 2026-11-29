---
title: 工具调用账本写入内部契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: domain tool ledger recorder
source_zread:
supersedes:
superseded_by:
---

# 工具调用账本写入内部契约

## 适用范围

`ToolLedgerRecorder` 负责工具调用的预登记、终态、计时、产物登记和降级写入。本文补齐账本层实现规则。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolLedgerRecorder.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolCallJson.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolTimingTracker.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolLedgerRecorderBlankIdTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolCallJsonTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolTimingTrackerResolveTest.java`
- 已知漂移：
  - 总账本文档只写“工具调用进入 Ledger”。

## 预登记与过滤

- 空白 `toolCallId` 不登记、不计时，避免同一空 id 重复建行。
- 只有确定要写账本时才启动计时；否则 finish 会提前返回，计时条目无人清理。
- JSON 入参归一为稳定对象文本；BigDecimal 保精度，不能转成浮点后丢位数。

## 终态与两列语义

- `llm_observe` 是紧凑模型投影。
- `tool_result` 保存完整结果 JSON，供历史回放、前端和 ACK 判定使用。
- 后台 ACK 不是工具完成：保持 status=RUNNING、`finishedAt=null`，否则会挡住后续 settle 的终态更新。
- 严格账本写入失败时走非严格 fallback：`finishToolInvocationWithoutTimeline()` 仍写终态，只是不补时间线。

## 产物与 provider

- 产物登记只在实际工具调用下发生。
- MCP（含延迟 MCP）与 local 工具在账本里使用不同 provider。

## 关键不变量

- toolCallId 是账本身份，空白 id 必须过滤。
- 完整结果与模型投影分列，互不替代。
- ACK 不能误写终态。
- 严格写入失败不能导致事实完全丢失。
- 计时与登记生命周期一致。

## 变更记录

- 2026-11-29：根据第 37 轮只读审计新增。
