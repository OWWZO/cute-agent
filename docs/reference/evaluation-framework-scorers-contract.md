---
title: 第三方评分器归一化与 Judge 可信状态契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: agentevals, DeepEval, Ragas and MRAG score normalization
source_zread:
supersedes:
superseded_by:
---

# 第三方评分器归一化与 Judge 可信状态契约

## 它解决什么问题

评测门禁最终看 pass / fail，但第三方评分器可能缺依赖、没配 judge 或调用失败。本文记录这些结果如何统一成 `ScoreRecord`，以及为什么不能把不可用评分器伪造成通过分数。

## 适用范围

- `framework_scorers.py`：agentevals、DeepEval、Ragas、MRAG 适配。
- `scorers.py`：把内部与第三方评分统一放入 `ScoreRecord` 列表。
- 报告与门禁对 `unverified` 分数的处理。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `evals/agent/src/cute_evals/framework_scorers.py`
  - `evals/agent/src/cute_evals/scorers.py`
- 保护测试：
  - `evals/agent/tests/test_internal_suites.py`

## ScoreRecord 归一化

所有评分都返回 `ScoreRecord`，至少包含 scorer 名、metric 名、value、passed、status、reason 和 evidence。状态区分：

- `verified`：评分来源可用且结果可判定。
- `unverified`：依赖缺失、judge 未配置、调用异常或结果不可判定。

内部指标也遵循同一规则：例如 token / duration / firstToken 在 trace 字段缺失时是 unverified，而不是 0 分通过。

## 依赖与 Judge 边界

`score_agentevals`、`score_deepeval`、`score_ragas` 都采用相同保护：

- import 第三方包失败时产出 `unverified`，reason 标明依赖不可用。
- judge 未配置时产出 `unverified`，reason 指向 `CUTE_EVAL_JUDGE_MODEL` / `--judge-model`。
- OpenAI 兼容 judge 用 judge.base_url 与 api_key 构造客户端；非兼容路径用 model 本身。
- judge 调用抛异常统一吞成 `unverified`，evidence 记录 judgeModel、judgeBaseUrl 和错误原因。
- `hard_gate = require_judge and case.hard_gate`；require_judge 为真时未验证分数不能支撑硬门禁通过。

Judge 缓存路径按 case、trace、judge 配置计算，避免不同 judge / prompt 间复用错误结果。

## MRAG 与内部评分

MRAG 适配同样把依赖或配置缺失转成 unverified，不伪造召回分数。内部 scorer 在运行结束时统一 `scores.extend(...)`，第三方结果与内部指标一起进入报告。

## 关键不变量

- 第三方依赖缺失 = unverified，不是 passed，也不是失败分数。
- Judge 未配置或调用失败 = unverified。
- 所有评分都要归一化成 ScoreRecord。
- require_judge 的硬门禁不能由 unverified 分数通过。
- evidence 必须能定位 judge 配置和失败原因。

## 修改检查清单

- 是否新增第三方评分器？是否统一返回 ScoreRecord？
- 是否改变 verified / unverified 判定？
- 是否改变 judge 缓存键？
- 是否改变 hard_gate 组合规则？
- 是否同步 `test_internal_suites.py`？

## 相关文档

- `docs/architecture/evaluation-gates-and-benchmarks.md`
- `docs/reference/evaluation-trace-contract.md`
- `docs/reference/continuity-and-memory-evaluation-contract.md`
