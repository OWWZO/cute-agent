---
title: 官方 Benchmark 与对照评测适配层
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: official benchmarks + judge benchmarks + compare runners
source_zread:
supersedes:
superseded_by:
---

# 官方 Benchmark 与对照评测适配层

## 它解决什么问题

本文说明项目如何接入 BIRD、Spider2、τ²、WorkBuddyBench、Judge benchmark 和 Cute/Codex 对照评测，以及哪些结果能被称为官方成绩。

## 当前系统怎么做

官方 benchmark 适配层在 `evals/agent/src/cute_evals/benchmarks/`，每个 benchmark 通过 manifest 声明源码、evaluator、许可证和门禁资格。Judge benchmark 在 `judge_benchmarks/`，对照评测在 `compare/runner.py`。

只有经过官方 evaluator 或明确允许的比较流程，结果才能作为公开分数；本地研究结果必须标注为实验，不能混同为官方成绩。

## 模块边界

- `evals/agent/src/cute_evals/benchmarks/base.py`
- `benchmarks/bird/manifest.yaml`、`benchmarks/workbuddybench/manifest.yaml` 等
- `evals/agent/src/cute_evals/judge_benchmarks/base.py`
- `evals/agent/src/cute_evals/compare/runner.py`
- `docs/architecture/evaluation-gates-and-benchmarks.md`
- `docs/reference/benchmark-official-runners-and-task-servers.md`

## 主调用链

1. 选择 benchmark manifest。
2. 校验源码、evaluator、许可证和门禁资格。
3. 在独立工作区运行 case。
4. trace 归一化为统一 schema。
5. judge benchmark 做校准或一致性检查。
6. compare runner 做 Cute/Codex 对照。
7. 报告区分官方成绩、实验结果和不可公开结果。

官方 evaluator 是否真实运行、τ² task-server 如何评分、BIRD 只读 SQL 和 GAIA scorer 的边界，
见 `docs/reference/benchmark-official-runners-and-task-servers.md`。

## 关键不变量

- manifest 是 benchmark 真相源。
- 官方 evaluator 结果和本地 verifier 结果要区分。
- 许可证或门禁不合格时不能公开成绩。
- 对照评测必须使用独立工作区。
- trace 归一化后才能跨 runner 对比。

## 已知偏差

- `evaluation-gates-and-benchmarks.md` 讲门禁总表；本文讲外部 benchmark 适配规则。

## 相关决策

- benchmark 用 manifest 声明，而非硬编码在 runner。
- compare 与官方 benchmark 分层，避免混成绩。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `evals/agent/src/cute_evals/benchmarks/base.py`
  - `evals/agent/src/cute_evals/benchmarks/bird/manifest.yaml`
  - `evals/agent/src/cute_evals/benchmarks/workbuddybench/manifest.yaml`
  - `evals/agent/src/cute_evals/judge_benchmarks/base.py`
  - `evals/agent/src/cute_evals/compare/runner.py`
- 保护测试：
  - `evals/agent/tests/test_benchmark_source.py`
  - `evals/agent/tests/test_benchmark_gaia.py`
  - `evals/agent/tests/test_compare_runner.py`
- 修改检查清单：
  - 是否改变 manifest 字段？
  - 是否把实验结果写成官方成绩？
  - 是否绕过许可证或门禁资格？
  - 是否保持 trace 归一化？
