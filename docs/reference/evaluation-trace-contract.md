---
title: 评测 Trace 1.1 事实字段与缓存效率口径
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: eval trace schema 1.1 + cache efficiency metrics
source_zread:
supersedes:
superseded_by:
---

# 评测 Trace 1.1 事实字段与缓存效率口径

## 它解决什么问题

评测门禁文档说明报告如何判定，但没有定义 trace 里的事实字段，也没有说明缓存命中率怎么算。本文记录 `trace.schema.json` 1.1 的关键字段，以及 `RunTrace` 对 run 归属、软失败工具和缓存效率的口径。

## 适用范围

- `evals/agent/schemas/trace.schema.json`
- `RunTrace.from_dict` 与派生指标。
- 报告中的 token、tool、context、memory、cache 证据。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `evals/agent/src/cute_evals/models.py`
  - `evals/agent/schemas/trace.schema.json`
- 保护测试：
  - `evals/agent/tests/test_cache_efficiency_metrics.py`

## Trace 主要字段

`RunTrace` 从 `run` 对象读取：`caseId`、`requestId`、`status`、`finalSummaryText`、`totalTokens`、`durationMs`、`runUid`、`userIdHash`。

顶层数组包括：

- `llmInvocations`：模型调用事实，含 promptTokens、cachedPromptTokens、cacheStatus、startedAt、firstTokenAt 等。
- `toolInvocations`：工具调用事实，含 toolName、subAgent 归属、inputJson、toolResult、status、errorMsg、durationMs、artifactCount。
- `conversation`：消息投影，含 messageId、role、actor、turnId、requestId、runId、toolCallId、visibility 等。
- `contextEvents`：压缩 / 上下文事件，含 eventId、type、sessionId、triggerRequestId、compactRequestId、beforeTokens、afterTokens、summaryHash 等。
- `memoryEvents`：长期记忆与 fork 事件，含 forkRequestId、forkKind、ownerHash、entriesBefore / After、appliedCount 等。
- `environmentEvents`、`environmentSnapshots`、`artifacts`。

用户 ID 以 hash 形式出现，不把原始用户标识写进评测 trace。

## 成功工具与软失败

`successful_tool_names` 和 `tool_success_rate` 不只检查 `status == SUCCESS`，还调用 `_tool_failure_signal` 排除结果内容里的失败信号。这样“HTTP 200 但 observation 明确失败”不会算成功。

## 缓存效率口径

`cache_efficiency_metrics()` 按每次 LLM invocation 归类：

- 有 `callKind` 但非 `askTool` 的内部调用计为 excluded，不进入 cache 命中率与 false-OK/risk 口径；旧 trace 无 `callKind` 时按历史口径计入，保持向后兼容。
- 缺 `cachedPromptTokens`：missing + unverified。
- `cachedPromptTokens = null`：null + unverified。
- promptTokens 非正整数或 cachedTokens 非整数：invalid + unverified。
- `cacheStatus = OK` 但 cachedTokens 为 0：计为冷启动 miss，`cacheFalseOkRate` 分子。
- `cacheStatus` 为 `RISK` / `WARN` / `INVALID`：计入 risk。

有效样本需要 promptTokens 与 cachedTokens 都是合法整数。总体指标使用全部有效样本；eligible 指标排除第一条调用（冷启动）。`requestHitRate` 表示有效样本中至少命中过缓存的比例；`unverifiedInvocations` 单独保留，不能当 0 命中吞掉。

测试样例锁定：4 次调用中有效样本 3、eligible 2，冷启动 miss 1、未验证 1、false-OK 1、risk 1。

## 关键不变量

- trace 字段必须可追溯 run / 子 Agent / 用户 hash。
- 工具成功率排除软失败 observation。
- 冷启动不进入 eligible hit ratio。
- 未验证缓存单独计数，不能伪装成命中或未命中。
- 缓存状态异常要进入 false-OK / risk 统计。

## 修改检查清单

- 是否新增 schema 字段？是否同步 `RunTrace`？
- 是否改变 run / subAgent 归属解析？
- 是否改变工具失败信号判定？
- 是否改变冷启动、eligible、unverified 的口径？
- 是否同步 `test_cache_efficiency_metrics.py`？

## 相关文档

- `docs/reference/data-dictionary.md`
- `docs/architecture/evaluation-and-task-review.md`
- `docs/reference/ab-experiment-cell-contract.md`
