---
title: 连续性与长期记忆评测适配器契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: CompactBench, LongMemEval and MemoryAgentBench adapters
source_zread:
supersedes:
superseded_by:
---

# 连续性与长期记忆评测适配器契约

## 它解决什么问题

通用 benchmark 总览说明有记忆类评测，但没有写清 CompactBench、LongMemEval、MemoryAgentBench 各自如何运行、如何判定、哪些是官方口径。本文记录三条适配器的边界，回答“压缩后是否还能做事、跨会话是否真能记住”。

## 适用范围

- CompactBench：Java compactor 接入官方 runner。
- LongMemEval：OpenAI 兼容 judge yes/no 判定。
- MemoryAgentBench：官方文本指标移植。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `evals/agent/src/cute_evals/benchmarks/compactbench/adapter.py`
  - `evals/agent/src/cute_evals/benchmarks/longmemeval/judge.py`
  - `evals/agent/src/cute_evals/benchmarks/memoryagentbench/official_metrics.py`
- 保护测试：
  - `evals/agent/tests/test_compactbench_adapter.py`
  - `evals/agent/tests/test_longmemeval_adapter.py`
  - `evals/agent/tests/test_memoryagentbench_adapter.py`

## CompactBench

`CompactBenchAdapter` 读取 `manifest.yaml`，记录 version、upstream、scoreLabel、suiteVersion，并暴露 `java_method.py:<methodClass>` 作为官方 runner 的 method。

运行前检查官方包：必须有 `compactbench` 模块，且 `Compactor.compact(request)` 是新协议；PyPI 0.1.0 使用旧协议，必须安装 manifest 指定的 0.3 源码快照。

命令构造包含 suite、provider=mock、model=mock-deterministic、budget（缺省 2048）、output、可选 traces、cases、drift-cycles、controls、reader-provider、reader-model。本地 source 用 `uv run --with` 注入，官方包直接用 `python -m compactbench`。`run` 返回 returncode、output path、traces path 和实际 command，便于复现。

## LongMemEval

`judge_longmemeval_answer` 要求 judge model、base URL、API key 都配置。它用官方 anscheck prompt 构造一条 user 消息，`temperature=0`、`n=1`、`max_tokens=512`。

响应解析只接受内容中的 yes / no；空串、none、null 和无 yes/no 的内容会重试，缺省最多 5 次，退避上限 10 秒。HTTP 错误抛出包含前 1000 字符响应体的错误；URL / 超时 / JSON 错误也转成明确 RuntimeError。

返回对象包含 official label、rawLabel、prompt 和 model，保留原始判定证据。

## MemoryAgentBench

`official_metrics.py` 从 manifest 固定的上游 revision 复制 normalize / exact match / substring match 实现：

- normalize：小写、去标点、去 a/an/the、压缩空白。
- `exact_match`：归一化后完全相等。
- `substring_exact_match`：ground truth 归一化后是 prediction 子串。
- `max_over_ground_truths`：支持字符串、列表和嵌套答案组，任一答案命中即通过。
- `eventqa_recall`：所有答案都在 prediction 中才通过。
- `ruler_recall`：命中答案占比。

不支持的 metric name 直接抛错，避免悄悄按 0 分处理。

## 结果边界

三条适配器的输出是评测证据，不等同于产品线上行为：

- CompactBench 依赖固定官方包协议和 manifest。
- LongMemEval 依赖外部 judge，判定失败必须表现为错误或重试，不能默认为正确。
- MemoryAgentBench 的指标口径来自官方实现，不允许本地随意“放宽”。

## 关键不变量

- 官方包 / manifest / 上游 revision 必须可追溯。
- judge 无效响应必须重试或失败，不能吞成 yes。
- 文本指标必须按官方 normalize 口径。
- benchmark 结果要能凭 command / prompt / rawLabel 复现。

## 修改检查清单

- 是否改变 manifest / upstream / 协议版本？
- 是否改变 judge prompt 或重试次数？
- 是否改变 yes/no 解析？
- 是否改变官方指标实现？
- 是否同步对应 benchmark 测试？

## 相关文档

- `docs/architecture/benchmark-adapters-and-comparison.md`
- `docs/reference/agent-comparison-runner-contract.md`
- `docs/dev-ops/evaluation-ci-contract.md`
