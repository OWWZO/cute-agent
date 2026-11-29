---
title: 工作记忆中的 Provider 隐藏状态隔离契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: working memory projector + invocation ledger
source_zread:
supersedes:
superseded_by:
---

# 工作记忆中的 Provider 隐藏状态隔离契约

## 适用范围

Responses provider 的 continuation state 是隐藏运行态，不属于工作记忆正文。本文说明它为什么不写入 `working_memory` 行、如何从 invocation ledger 回填、以及何时清理。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/WorkingMemoryProviderContinuationStateCleaner.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/memory/WorkingMemoryProjectorProviderStateTest.java`
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/memory/SessionWorkingMemoryProviderStateIsolationTest.java`
- 已知漂移：
  - `docs/reference/protocol-contracts.md` 只写隐藏状态不匹配时 fail closed。

## 持久化边界

- provider state 不写入 `working_memory` 行。
- 工作记忆投影只保存可见消息、压缩摘要和可展示事实。
- 隐藏状态通过 `originMessageKey` 从 invocation ledger 回填到运行时请求。
- ledger 查询失败时不能清空已有隐藏状态历史，否则会把可续跑请求变成不可续跑。

## 清理策略

run 结束后，`WorkingMemoryProviderContinuationStateCleaner` 按 `runId` 清理隐藏状态：

- 清理对象是 run 级 provider continuation state。
- 不清理可见 working memory 正文。
- 不清理 ledger 中的执行事实记录。

## 关键不变量

- 隐藏状态与可展示记忆分层，不能混写。
- 回填依赖 `originMessageKey`，不是靠消息文本猜测。
- ledger 查询失败要保守保留历史。
- run 结束必须清理，避免长期残留。

## 变更记录

- 2026-11-29：根据第 32 轮只读审计新增。
