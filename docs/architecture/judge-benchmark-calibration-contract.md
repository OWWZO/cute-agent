---
title: Judge Benchmark 校准契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: judge benchmark manifests + license status + calibration scoring
source_zread:
supersedes:
superseded_by:
---

# Judge Benchmark 校准契约

## 它解决什么问题

说明 Judge Benchmark 怎样校准评测用的 Judge 模型，以及为什么本地研究数据集的分数不能进入官方成绩或发布门禁。

## 当前系统怎么做

`judge_benchmarks/base.py` 把 Judge 校准分数放进 `judge-calibration` 命名空间，并区分 `judge-calibration` / `local-research` 许可状态。`judge_usage_policy` 只在 `approved` 时允许 `officialScore`、`publicationAllowed` 和 `gateEligible`。

当前三套适配器 AgentRewardBench、AgentProcessBench、Trail 的 manifest 都是 `licenseStatus: local-research`，`scoreLabel: local-research`。它们可用于本地校准，但不能被包装成官方 benchmark 结果，也不能驱动发布门禁。

CLI 的 `judge-benchmark` 命令接入三套适配器，输出遇到 license blocked 时必须 fail closed。

## 模块边界

- `evals/agent/src/cute_evals/judge_benchmarks/base.py`
- `evals/agent/src/cute_evals/judge_benchmarks/agent_reward_bench/manifest.yaml`
- `evals/agent/src/cute_evals/judge_benchmarks/agent_process_bench/manifest.yaml`
- `evals/agent/src/cute_evals/judge_benchmarks/trail/manifest.yaml`
- `evals/agent/src/cute_evals/cli.py`

## 主调用链

1. CLI 读取 benchmark name 和 split。
2. 适配器校验 manifest、数据源和 hash。
3. Judge 模型按 task prompt 输出标签与解释。
4. `parse_judge_prediction` 将响应归一化为 prediction。
5. 适配器计算本地校准分数和 report metadata。
6. license policy 决定分数是否可发布或进入 gate。

## 关键不变量

- `local-research` 只用于本地内部研究，不上传、不分发、不发布。
- `local-research` 分数不能计入 officialScore，也不能 gateEligible。
- manifest 的 source commit、dataset revision、file hash 是资产真实性证据，不能只凭目录名判断。
- Judge JSON 解析失败要按 `JudgeOutputError` 分类，不能静默给低分。
- 新增 benchmark 必须先写 manifest 与 license evidence。

## 已知偏差

- `docs/architecture/benchmark-adapters-and-comparison.md` 早期只泛化提到 `judge_benchmarks/`，本文是校准语义的正式入口。

## 相关决策

- 分数命名空间与产品轨迹质量分账：`judge-calibration` vs `product-derived`。
- License policy 由 manifest 驱动，CLI 不凭模型或数据集名称猜测。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `evals/agent/src/cute_evals/judge_benchmarks/base.py`
  - `evals/agent/src/cute_evals/judge_benchmarks/agent_reward_bench/manifest.yaml`
  - `evals/agent/src/cute_evals/judge_benchmarks/agent_process_bench/manifest.yaml`
  - `evals/agent/src/cute_evals/judge_benchmarks/trail/manifest.yaml`
  - `evals/agent/src/cute_evals/cli.py`
- 保护测试：
  - `evals/agent/tests/test_semantic_judge_contract.py`
- 修改检查清单：
  - 是否改变 license policy？
  - 是否把 local-research 标成 official？
  - 是否改变 manifest hash 校验？
  - 是否新增 Judge 输出错误类型？
