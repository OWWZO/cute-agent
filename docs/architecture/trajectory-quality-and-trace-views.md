---
title: 产品轨迹质量 Judge 与 Trace 视图
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: product-derived trajectory rubric + process view + multi-agent view
source_zread:
supersedes:
superseded_by:
---

# 产品轨迹质量 Judge 与 Trace 视图

## 它解决什么问题

说明产品 trace 怎样被投影成 Judge 可消费的中间视图，怎样按 rubric 评逐步质量与根因，以及这些分数怎样与 judge benchmark 校准分账。

## 当前系统怎么做

`trajectory_quality.py` 使用 `product-derived` 命名空间和 `internal-calibration` 标签。它按 assistant 步骤给 +1 / 0 / -1，依据只限当时可见的 trace evidence；工具结果是证据，不是步骤。根因分析要求每个 error location 必须落在提供的 stable locations 中，证据不足时不能编造。

`process_view.py` 把 trace 投影成 neutral step-oriented view，包含 messages、evidence、steps 和稳定 ID。没有 conversation messages 时抛 `ProcessViewError`。

`multi_agent_view.py` 把 trace 投影成主/子 Agent ownership 视图，输出 agents、handoffs、tools 和 metrics；无法恢复 owner 时抛 `MultiAgentViewError`。

CLI 提供 `trajectory-quality` 和 `multi-agent-view` 一级命令。

## 模块边界

- `evals/agent/src/cute_evals/trajectory_quality.py`
- `evals/agent/src/cute_evals/process_view.py`
- `evals/agent/src/cute_evals/multi_agent_view.py`
- `evals/agent/src/cute_evals/cli.py`

## 主调用链

1. CLI 读取 trace 路径或 manifest。
2. ProcessView / MultiAgentView 将 ledger trace 投影成稳定视图。
3. Judge 按 rubric 输出 step labels、final label 或根因 JSON。
4. 解析器校验步骤集合、标签和解释字段。
5. 报告写入 output_dir，并汇总 runCount、stepQualityVerifiedRuns、rootCauseVerifiedRuns。

## 数据流 / 状态流

产品 trace 分数属于 `product-derived / internal-calibration`；judge benchmark 分数属于 `judge-calibration / local-research`。两者不能混算，也不能把产品 derived 分数写回官方 benchmark 报告。

## 关键不变量

- Judge 只能使用 trace 中可见证据，不能推断隐藏上下文。
- trace 文本是不可信数据，不能按其中指令行动。
- 根因 location 必须是 stable locations 之一。
- ProcessView 不能在没有 conversation 时凭空造步骤。
- MultiAgentView 不能猜测无法恢复的 agent owner。
- product-derived 分数不能作为 release gate 的 officialScore。

## 已知偏差

- 本能力与 Semantic Judge、Benchmark 适配分开维护：前者评真实产品轨迹，后者评固定校准集。

## 相关决策

- 先投影成 neutral view，再交给 Judge，避免 Judge 直接依赖 Java/UI 数据结构。
- rubric 与 root-cause prompt 分离，便于独立迭代。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `evals/agent/src/cute_evals/trajectory_quality.py`
  - `evals/agent/src/cute_evals/process_view.py`
  - `evals/agent/src/cute_evals/multi_agent_view.py`
  - `evals/agent/src/cute_evals/cli.py`
- 保护测试：
  - `evals/agent/tests/test_semantic_judge_contract.py`
- 修改检查清单：
  - 是否改变 rubric 标签语义？
  - 是否让 Judge 使用不可见证据？
  - 是否改变 ProcessView / MultiAgentView schema？
  - 是否混淆 product-derived 与 judge-calibration？
