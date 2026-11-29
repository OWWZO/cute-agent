---
title: Semantic Judge 判定契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: judge packet + evidence verification + cache hash + verdict
source_zread:
supersedes:
superseded_by:
---

# Semantic Judge 判定契约

## 它解决什么问题

本文说明 Semantic Judge 如何把不可信证据、rubric、prompt、模型和缓存哈希组织成可追溯 verdict。

## 当前系统怎么做

`contract.py` 规范化 JudgePacket；`runner.py` 负责 JSON 抽取、一次自动修复、缓存哈希；`evidence.py` 校验 evidence 原句；`judge-verdict.schema.json` 固化输出，包括 `verified`、`partially_verified`、`unverified` 和 `promptInjectionSuspected`。

## 模块边界

- `evals/agent/src/cute_evals/semantic_judge/contract.py`
- `evals/agent/src/cute_evals/semantic_judge/runner.py`
- `evals/agent/src/cute_evals/semantic_judge/evidence.py`
- `evals/agent/schemas/judge-verdict.schema.json`

## 主调用链

1. JudgePacket 规范化 JSON。
2. 对 rubric / prompt / evidence / model 计算缓存哈希。
3. 调用 judge 模型。
4. 抽取 JSON，失败时做一次自动修复。
5. 校验 evidence 原句是否真实存在。
6. 输出 verdict 和失败归因。

## 关键不变量

- Judge 输入默认不可信，必须防 prompt injection。
- evidence 原句校验不能省略。
- JSON 自动修复只允许一次。
- 缓存哈希覆盖 rubric、prompt、evidence 和 model。
- verdict 不只是分数，还要有归因。

## 已知偏差

- 旧评测计划只写了 verdict schema，没有写规范化、哈希和修复闭环。

## 相关决策

- 证据校验与评分分离。
- 输入规范化后再进入模型。
- 缓存以完整判定输入为单位。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `evals/agent/src/cute_evals/semantic_judge/contract.py`
  - `evals/agent/src/cute_evals/semantic_judge/runner.py`
  - `evals/agent/src/cute_evals/semantic_judge/evidence.py`
  - `evals/agent/schemas/judge-verdict.schema.json`
- 保护测试：
  - `evals/agent/tests/test_semantic_judge_contract.py`
  - `evals/agent/tests/test_semantic_judge_evidence.py`
- 修改检查清单：
  - 是否改变 verdict 枚举？
  - 是否绕过 evidence 原句校验？
  - 是否改变缓存哈希输入？
  - 是否允许多次自动修复？
