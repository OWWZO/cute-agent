---
title: 外部 Benchmark 来源与预算策略契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: evals benchmark source and budget
source_zread:
supersedes:
superseded_by:
---

# 外部 Benchmark 来源与预算策略契约

## 适用范围

`benchmarks/source.py` 决定外部 benchmark 的来源可信度，`benchmarks/budget.py` 决定一次运行可以用多少样本和时间。两者共同决定结果能否被称为“官方成绩”。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `evals/agent/src/cute_evals/benchmarks/source.py`
  - `evals/agent/src/cute_evals/benchmarks/budget.py`
- 保护测试：
  - `evals/agent/tests/test_benchmark_source.py`
  - `evals/agent/tests/test_budget_policy.py`
- 已知漂移：
  - `docs/architecture/benchmark-adapters-and-comparison.md` 只写适配器总览。

## 来源校验

外部 benchmark 来源需要明确：

- 源码仓库与 revision。
- license。
- evaluator 实现来源。
- 是否具备门禁资格。

来源校验失败时，结果只能作为本地研究数据，不能冒充官方成绩。

## 预算策略

`budget.py` 对运行形态设预算：

- smoke：最小连通性检查。
- subset：受限样本集。
- full：完整评测集。

预算限制运行规模，防止把抽样结果误报为全集结果，也防止评测任务无限占用资源。

## 关键不变量

- revision / license / evaluator 来源必须可追溯。
- 非门禁来源不能产出“官方成绩”结论。
- smoke、subset、full 的结果口径必须区分。
- 预算不是性能优化，而是结果语义边界。

## 变更记录

- 2026-11-29：根据第 34 轮只读审计新增。
