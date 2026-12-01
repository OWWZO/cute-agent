---
title: ReAct / PlanSolve 终答解析契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-01
verified_commit: 86e17304
scope: domain final answer resolver
source_zread:
supersedes:
superseded_by:
---

# ReAct / PlanSolve 终答解析契约

## 适用范围

`ReactFinalAnswerResolver` 决定用户最终看到哪段文字。ReAct 与 PlanSolve 共用该解析。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ReactFinalAnswerResolver.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/agent/ReactFinalAnswerResolverTest.java`
- 已知漂移：
  - `docs/architecture/runtime/re-act-loop.md` 只写最终结果交给 resolver。

## 选择规则

1. 从后往前扫描当前轮消息；遇到真实 user 消息（非 modelOnly）即停止。
2. 只接受 assistant 文本，且该消息不能有 `tool_calls`。
3. 找到后做 `Finish[...]` 解包；空 `Finish[]` 继续走后续兜底。
4. 若当前轮没有可用答案，且 executor 状态为 `FINISHED`，再检查 runResult。
5. runResult 必须像用户可见答案：不能是 `Terminated:`、`No steps executed`、`Thinking complete - no action needed`，也不能包含工具结果文本。
6. 都没有时返回 `MISSING_USER_FACING_ANSWER` 兜底文案。

## 空响应收口

在终答解析器之前，ReAct 循环必须先把“空补全”拒绝为完成状态：

- `think()` 只在响应带有助手正文、工具调用或待恢复的截断工具时继续；正文为空且没有工具调用时最多尝试 3 次。
- 连续 3 次为空时把 Agent 置为 `ERROR`，记录失败原因，并写入一条非空诊断 assistant 消息，不能进入 `FINISHED`。
- `act()` 发现没有工具调用且最后一条 assistant 正文为空时，同样置为 `ERROR` 并返回明确失败，不能把空串当成成功终答。
- `recoverEmptyFinalAnswer()` 也最多尝试 3 次；仍为空时返回非空错误说明并保持 `ERROR`。
- 评测 runner 只要发现 Agent 已 `FINISHED` 但终答为空，就尝试恢复，不再要求题目必须提供 `answerContract`；恢复失败会进入显式的运行失败状态。

## 关键不变量

- 不复用上一轮助手回复作为本轮终答。
- 工具结果文本不能冒充终答。
- 带 tool_calls 的 assistant 消息不是终答。
- `Finish[]` 空内容要继续兜底，不能返回空答案。
- 最终答案缺失时给明确兜底文案，不静默空串。
- 空补全不能被当作模型主动结束；连续空响应必须显式失败。

## 变更记录

- 2026-11-29：根据第 37 轮只读审计新增。
- 2026-12-01：补充空补全重试、显式失败与评测侧恢复规则。
