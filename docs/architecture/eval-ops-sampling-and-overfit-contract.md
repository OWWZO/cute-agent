---
title: 评测运维采样与过拟合检查契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: overfit audit + ledger sampling + daily scheduler + dataset lock
source_zread:
supersedes:
superseded_by:
---

# 评测运维采样与过拟合检查契约

## 它解决什么问题

说明评测运维怎样从生产 ledger 采样、怎样检查 validation / holdout 泄漏与过拟合、怎样定时调度，以及怎样用数据集哈希锁住评测基线。

## 当前系统怎么做

`overfit.py` 先比较 validation 和 holdout 的 case id、规范化 query 和 case fingerprint，再比较 pass@1 / pass^k gap。verdict 分为 `leakage`、`overfit-risk`、`watch`、`no-signal`。任一 gap >= 0.20 或存在泄漏会阻断；< 30 题时报告标记 directional。

`ops_sample.py` 默认回看 24 小时，最多 300 个候选，配额为 20 个 failure、10 个 health，seed=42，保留 14 天。采样产物包括 audit report、sample manifest 和 case drafts；drafts 必须人工审批后才能成为回归用例。

`ops_schedule.py` 按配置时区每日调度，默认关闭。启用时必须显式设置 eval DB 环境变量；scheduler-state.json 记录 pid、status、lastRun、lastError 和 nextRunAt。

`dataset_lock.py` 对 cases 目录的 yaml 和显式附加文件按路径、长度和内容计算 sha256；manifest 的 datasetHash 不一致时 fail closed。

## 模块边界

- `evals/agent/src/cute_evals/overfit.py`
- `evals/agent/src/cute_evals/ops_sample.py`
- `evals/agent/src/cute_evals/ops_schedule.py`
- `evals/agent/src/cute_evals/dataset_lock.py`
- `evals/agent/src/cute_evals/cli.py`

## 主调用链

1. `ops sample` 导出 ledger traces，审计并确定性采样。
2. 人工审批 drafts 后加入回归集。
3. `ops schedule` 在配置的每日时间重复采样。
4. `ops overfit` 对比 validation 与 private holdout 报告。
5. 数据集 hash 锁确保报告绑定同一份 cases。

## 关键不变量

- holdout 与 validation 不能共享 id、query 或 fingerprint。
- `leakage` 和 `overfit-risk` 必须阻断；`watch` 只提醒。
- 采样 drafts 不是回归用例，必须审批。
- scheduler 默认关闭，启用时必须有显式 DB 配置。
- datasetHash 不匹配时不能运行评测。
- 少于 30 题的结果只能作为方向性信号。

## 已知偏差

- 精确采样数量与阈值可由配置文件覆盖；本文只写默认值和判定边界。

## 相关决策

- 过拟合检查独立于常规 gate，便于把泛化信号单独呈现。
- 数据集锁用内容 hash，不信任目录名或 git 状态。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `evals/agent/src/cute_evals/overfit.py`
  - `evals/agent/src/cute_evals/ops_sample.py`
  - `evals/agent/src/cute_evals/ops_schedule.py`
  - `evals/agent/src/cute_evals/dataset_lock.py`
  - `evals/agent/src/cute_evals/cli.py`
- 保护测试：
  - `evals/agent/tests/test_semantic_judge_contract.py`
- 修改检查清单：
  - 是否改变 leakage 判定？
  - 是否改变阻断阈值？
  - 是否改变采样默认配额或 seed？
  - 是否改变 scheduler 状态文件？
  - 是否改变 datasetHash 算法？
