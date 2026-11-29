---
title: Badcase 草稿、审批与 Trace 回放闭环契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: trace-to-draft, manual approval, replay and counterfactual replay
source_zread:
supersedes:
superseded_by:
---

# Badcase 草稿、审批与 Trace 回放闭环契约

## 它解决什么问题

门禁文档说明如何判定报告，采样文档提到草稿要人工审批，但“失败 trace 怎么变成可审批回归用例、什么时候才能进硬门禁、如何回放和反事实比较”缺少稳定协议。本文补齐这条闭环。

## 适用范围

- `trace_tools.py` 的 draft、approve、replay、counterfactual。
- `case-draft.schema.json` 的草稿结构。
- 人工审批与 `oracleReviewed` 边界。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `evals/agent/src/cute_evals/trace_tools.py`
  - `evals/agent/schemas/case-draft.schema.json`
- 保护测试：
  - `evals/agent/tests/test_trace_tools.py`

## 从 Trace 生成草稿

`build_case_draft` 要求 trace 的 `run.queryText` 存在，否则无法生成业务用例。失败分类可以显式传入，否则由 `infer_failure_class` 从 run status 与 tool invocations 推断。

草稿记录：

- `status = draft`，`source.trace` 指向基线 trace，`source.runStatus` 保留原状态。
- `evidence` 含 finalText、totalTokens、durationMs、firstTokenMs、toolSuccessRate、recoveredAfterToolFailure、artifactCount 和 environment。
- `tool_sequence` 与失败工具工具名保留调用顺序。
- `replay.oracleReviewed = false`、`baselineTrace` 指向原 trace、`counterfactualModel = null`。

`write_case_draft` 写入前用 `case-draft.schema.json` 校验，输出 YAML。

## 人工审批

`approve_case_draft` 必须满足：

1. draft 与 schema 校验通过。
2. `replay.oracleReviewed` 已为 true；否则拒绝。
3. `expected` 至少包含一个确定性 oracle 字段。
4. 目标输出已存在且未 force 时拒绝覆盖。

审批后写入 `status = approved`、`hardGate = bool(hard_gate)`、`manualReviewRequired = false`，并写入审批信息。这样可以防止未审 Oracle 直接进入硬门禁。

## 回放与反事实

- `replay_trace`：加载单条 trace，构造 `EvalCase`，以 `profile=trace-replay` 重跑 Java cases，输出保留 mode、tracePath 与基线快照。
- `replay_trace_set`：对一批已审批 case 逐条检查 `replay.baselineTrace`，以同一 profile 批量回放，并比较 status、finalText、toolSequence、toolSuccessRate、repeatedToolCalls、token、duration、firstToken、artifactCount 和 environment。
- `counterfactual_replay`：基于 baseline trace 构造 case，用候选模型重跑，输出 candidate trace 与 counterfactual 比较结果。

回放结果用于观察差异，不自动改写已审批 Oracle；是否升级为硬门禁仍由人工审批与报告规则决定。

## 关键不变量

- 草稿不能自动成为硬门禁用例。
- Oracle 必须人工 review 且至少一个字段确定性可判定。
- 基线 trace 必须可解析并能定位到原 run。
- 回放 profile 固定为 trace-replay，避免混入线上预算。
- 反事实结果保留 baseline 与 candidate 两份 trace。

## 修改检查清单

- 是否改变 draft schema 或字段含义？
- 是否改变失败分类推断？
- 是否放宽审批条件？
- 是否改变回放 profile 或比较快照字段？
- 是否同步 `test_trace_tools.py`？

## 相关文档

- `docs/architecture/eval-ops-sampling-and-overfit-contract.md`
- `docs/reference/evaluation-trace-contract.md`
- `docs/dev-ops/evaluation-ci-contract.md`
