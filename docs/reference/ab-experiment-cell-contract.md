---
title: A/B 实验 Cell 指纹、隔离与重试契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: evals A/B experiment kernel + cell reuse + report recommendation
source_zread:
supersedes:
superseded_by:
---

# A/B 实验 Cell 指纹、隔离与重试契约

## 它解决什么问题

评测总览只写了实验目录和 workflow。真正决定“优化是否有效”的是实验内核：同一个 Cell 能不能复用、脏工作树是否让结果失效、基础设施错误是否进入准确率分母、失败何时熔断、报告何时给出 ship / block。本文记录这些规则。

## 适用范围

- `evals/agent/src/cute_evals/experiment.py` 的实验规格、指纹、Cell 与复用判断。
- `ab_runner.py` 的执行、重试、熔断和断点续跑。
- `ab_report.py` 的汇总、分母一致性与建议生成。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `evals/agent/src/cute_evals/experiment.py`
  - `evals/agent/src/cute_evals/ab_runner.py`
  - `evals/agent/src/cute_evals/ab_report.py`
- 保护测试：
  - `evals/agent/tests/test_experiment.py`
  - `evals/agent/tests/test_ab_runner.py`

## 实验规格与指纹

实验通过 YAML 加载，并用 `evals/agent/schemas/experiment.schema.json` 校验。`isolation.workspace` 必须是 `per-cell`，`per-run` 会直接拒绝。

指纹分为三层：

- `spec_hash`：实验原始 YAML 的 canonical JSON SHA-256。
- case 指纹：case 源文件内容的 SHA-256。
- arm 指纹：source、ref、root、env，以及本地工作树的 commit、`git status --porcelain` + `git diff --binary HEAD` 摘要、evaluator 源码 hash。evaluator 包括 Python evaluator 文件和 Java 测试目录下的 `Eval*.java`。

因此脏工作树或 evaluator 改动会让已完成的 Cell 失效，避免“代码已经变了但报告还在复用旧结果”。

## Cell 执行与复用

- Cell 由 `arm × model × case × repetition` 组成，`cell_key` 是稳定键。
- 每个 Cell 写独立的 `work/attempt-NN`，并写入 `cell-spec.json`。
- 环境变量带 `experimentId`、`cellKey`、arm、短运行前缀、model、seed、DB schema；数据库按 Cell 隔离或按实验名隔离。
- 两个 arm 的 root 不同时，Maven 仓库也按 arm 隔离。
- 子进程执行 `python -m cute_evals.ab_cell`，输出写到 `logs/`；`trace.json` / `transcript.json` 回写到全局 `traces/` / `transcripts/`。
- 旧结果只有在指纹一致且状态可复用时才能跳过；`experiment.json` 快照保留规格、roots、fingerprints，规格变化后不能续跑旧实验。

## 重试与熔断

- 可重试状态：`infra_error`、`adapter_error`。
- 子进程超时 → `infra_error`；没有 `result.json` 或执行器边界抛异常 → `adapter_error`。
- `retries` 次数来自实验规格，缺省 `2`；每次失败写入 `retry_history`，最终结果记录实际重试次数。
- 非重试状态（包括模型判定失败）不重试。
- `infra_error` 连续达到 `3` 次会触发熔断，避免环境故障把整批 Cell 全部空跑。

## 分母与报告

- `infra_error` / `adapter_error` 的 `in_accuracy_denominator` 固定为 `false`，不进入准确率分母。
- 汇总只统计分母内 Cell 的 task score、token、耗时、工具调用、缓存命中率等指标。
- `passAt1` 只要求第一次 repetition 的所有任务在分母内且通过硬门禁；`passAtK` 要求所有 `model × repetition` 都齐全且通过。
- 报告比较 base 与 candidate 时要求分母完全一致；不一致时建议是 `needs-more-runs`。
- 存在非模型失败、Cell 不完整或分母不一致 → `needs-more-runs`。
- 准确率回退超过 `maxAccuracyRegression` 或 token 回归超过 `maxTokenRegressionRatio` → `block`。
- 准确率更高，或缓存命中率提升且准确率不降 → `ship`；其余情况 → `inconclusive`。

## 关键不变量

- `workspace=per-cell` 是硬约束。
- 任何 evaluator 或工作树变化都必须让旧 Cell 失效。
- 基础设施错误不能算成模型失败。
- 重试必须有界且留下历史。
- 分母不一致时不能给出 ship / block。

## 修改检查清单

- 是否改变指纹组成或 canonical JSON？
- 是否改变 Cell key、`per-cell` 约束或环境变量？
- 是否改变可重试状态、重试次数或熔断阈值？
- 是否改变准确率分母？
- 是否改变报告建议规则？
- 是否同步 `test_experiment.py` 与 `test_ab_runner.py`？

## 相关文档

- `docs/architecture/evaluation-and-task-review.md`
- `docs/architecture/evaluation-gates-and-benchmarks.md`
- `docs/architecture/benchmark-adapters-and-comparison.md`
