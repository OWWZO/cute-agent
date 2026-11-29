---
title: 官方 Benchmark 评分器与任务服务器契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: deepresearch + tau2 + bird + gaia official runners and task servers
source_zread:
supersedes:
superseded_by:
---

# 官方 Benchmark 评分器与任务服务器契约

## 适用范围

本文写的是外部 benchmark 的“成绩有效性”边界：什么时候调用了官方 evaluator、
task-server 怎样提供环境和工具、哪些本地检查结果只能作为辅助证据。
manifest、来源校验和预算总表见 `docs/reference/benchmark-source-and-budget-contract.md`。
Docker verifier、官方子集、许可证阻断和 Python HTTP/SSE 契约评分见 `docs/reference/benchmark-adapter-mode-contract.md`。

## DeepResearch：官方 evaluator 与 submission contract

`DeepResearchAdapter` 只有在 `evaluate_official()` 成功写入 `_official_results` 后，
才把 `official_evaluation` 从 `unverified` 提升为可公开状态。
`score()` 会同时输出本地 contract score 和官方 score：

- `article_present`、`citation_count` 等属于本地提交格式检查，不能替代官方分数。
- `official_evaluation` 的值来自官方 evaluator 的 `race.Overall Score`。
- 官方 evaluator 结果缺失时，状态是 `unverified`，理由是 `official evaluator not run`。
- 非 `official-full` split 明确属于兼容子集；limited runs、非官方 judge model 和自定义 judge endpoint
  都不能称为官方 DeepResearch Bench 成绩。
- `apply_official_results()` 负责把最新 evaluator 结果回填到已生成的 CaseResult。

## τ²：task-server、用户模拟器与 NL assertion

`Tau2TaskServer` 是独立进程，负责启动 τ²官方 server、读取启动行、reset 任务环境、
列出工具、推进用户模拟并给出官方 reward。
`Tau2UserSimulator` 通过这个 server 调用官方 user simulator，而不是主仓自己模拟用户。

`evaluate_nl()` 的语义要单独看：

- 没有配置 judge model 时返回 `unverified`，且不调用 server。
- 配置 judge 后，NL assertion 结果来自 server 的 `/evaluate/nl`。
- `official_reward` 是硬门禁；`nl_assertion_reward` 是 advisory，不改变官方 reward。
- `nl_assertion_details` 保留每条断言和 judge 信息，便于人工复核。

因此报告里必须区分“官方 reward”和“自然语言断言辅助分”，不能把两者相加。

## BIRD：SQLite task-server、只读 SQL 与篡改检测

`SqliteTaskServer` 和 `validate_read_only_sql()` 把评测数据库限制为只读查询：

- 只允许 SELECT/CTE 读取相关 action；写操作、尾随语句和危险注释会被拒绝。
- 运行时设置 `PRAGMA query_only=ON`，并用 authorizer 兜底。
- prepare 阶段复制 seed database 到 workspace，避免题目直接改原始库。
- score 阶段检查 workspace database hash；篡改后官方结果为 `unverified`，错误为 `hash mismatch`。
- 提交 SQL 从最后一次 ledger SQL 记录中提取，并同时做 contract 与 SQL validity 检查。

这些检查保护的是“成绩来自同一份题目数据且 SQL 只读”，不是业务系统的数据库权限模型。

## GAIA：官方 scorer 的答案归一化

`official_scorer.question_scorer()` 按 ground truth 类型选择比较策略：

- 数字答案先做数字归一化。
- comma separated list 逐项比较；元素可以是数字或字符串。
- 字符串答案使用归一化字符串比较，默认可移除标点。

主仓不能绕过该 scorer 自行“宽松匹配”后仍标成官方成绩。

## 默认值与不变量

| 不变量 | 含义 |
|---|---|
| 官方 evaluator 必须真实运行 | 未运行只能标 `unverified` |
| split 影响成绩资格 | 子集、limit、自定义 judge 不能冒充 official-full |
| task-server 是环境真相源 | 用户模拟、工具列表、reward 和 NL assertion 都从 server 来 |
| advisory 不改变 hard gate | τ² NL assertion 不覆盖 official_reward |
| 只读数据库必须校验 | BIRD workspace 数据库 hash 不一致则成绩无效 |
| 证据要跟随 CaseResult | score、status、evidence 必须一起保存 |

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `evals/agent/src/cute_evals/benchmarks/deepresearch/adapter.py`
  - `evals/agent/src/cute_evals/benchmarks/tau2/adapter.py`
  - `evals/agent/src/cute_evals/benchmarks/bird/server.py`
  - `evals/agent/src/cute_evals/benchmarks/gaia/official_scorer.py`
- 保护测试：
  - `evals/agent/tests/test_deepresearch_adapter.py`
  - `evals/agent/tests/test_tau2_nl_assertions.py`
  - `evals/agent/tests/test_benchmark_bird.py`
- 修改检查清单：
  - 是否把本地 contract score 写成官方成绩？
  - 是否绕过 official evaluator 或 task-server？
  - 是否让 advisory assertion 改变 hard gate？
  - 是否保留 status、evidence 和 hash 校验？

## 变更记录

- 2026-11-29：第 38 轮审计补充官方 evaluator 与 task-server 运行面。
