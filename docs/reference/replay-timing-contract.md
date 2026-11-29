---
title: 回放与流式计时契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: ReplayTiming sources + first token + stream diagnostics
source_zread:
supersedes:
superseded_by:
---

# 回放与流式计时契约

## 它解决什么问题

说明一次 LLM invocation 的开始时间、首 token、结束时间和耗时怎样产生、落库、回放，以及 `ledger`、`runtime`、`inferred` 三种来源怎样区分。

## 适用范围

- `ReplayTiming`
- `StreamResponseHandler`
- `LlmInvocationLedger`
- `ReplayProjector`
- `llm_invocation_ledger_mapper.xml`

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/replay/ReplayTiming.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/StreamResponseHandler.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmInvocationLedger.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ReplayProjector.java`
  - `Cute-agent-app/src/main/resources/mybatis/mapper/llm_invocation_ledger_mapper.xml`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/llm/LlmInvocationLedgerTest.java`

## 字段 / 契约来源

`ReplayTiming` 包含 `startedAt`、`firstTokenAt`、`finishedAt`、`durationMs` 和 `source`。`durationMs` 表示一次 invocation 的耗时，不代表步骤组墙钟耗时。

运行时计时从 `startRuntime()` 开始，首个有效增量由 `markFirstToken()` 只写一次，`finishRuntime()` 按 duration/source 先写、finishedAt 后写的顺序发布，避免并发读端看到“已结束但没有耗时”的半成品。

`CurrentLlmDiagnostics` 用 ThreadLocal 记录 lastChunkAt、chunkCount、streamCompleted、toolCallStarted、partialArgumentsLength、retryAttempt、failureCode、failureStage、providerRequestId。

回放时若 ledger 没有 durationMs 但有 startedAt/finishedAt，`ReplayProjector` 会推断耗时并标记 `source=inferred`；原本落库或运行时携带的耗时保持 `source=ledger`。

## 默认值与不变量

- `source` 只允许 `ledger`、`runtime`、`inferred`。
- `finishedAt` 是收口发布标记，看到它时必须能看到 duration/source。
- `markFirstToken` 只写一次，空白增量不能算首 token。
- 复制给响应对象时用 `copyOf`，避免下游污染原计时。
- 失败诊断必须区分 `BEFORE_FIRST_TOKEN`、`AFTER_FIRST_TOKEN`、`STREAM_COMPLETED`。
- 回放推断耗时必须显式标记，不能伪装成实测值。

## 修改检查清单

- 是否改变计时字段或 source 语义？
- 是否改变并发发布顺序？
- 是否改变首 token 判定？
- 是否改变回放推断规则？
- 是否同步 mapper 字段与测试？
