---
title: 外部 Benchmark 适配器模式契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: skillsbench + spider2 + marble + rag adapters
source_zread:
supersedes:
superseded_by:
---

# 外部 Benchmark 适配器模式契约

## 适用范围

`docs/reference/benchmark-official-runners-and-task-servers.md` 解释 DeepResearch、τ²、BIRD、GAIA
的官方 evaluator / task-server 成绩边界。本文补齐另外四类运行模式：
Docker verifier、官方子集只读执行、许可证阻断、Python HTTP/SSE 契约评分。

## SkillsBench：Docker verifier 模式

`SkillsBenchAdapter` 的 manifest 标记 `runnerMode: docker-verifier`、`officialEvaluator: true`。

- `DockerVerifier.materialize()` 把任务目录的 environment 与 verifier 准备好。
- 运行容器时把 workspace 内容复制进容器，不把宿主 workspace 根目录直接挂载进去。
- verifier 目录以只读方式挂载，执行 `/verifier/test.sh`。
- 官方结果来自 `logs/verifier/reward.txt`；只有退出码为 0 且 reward 文本为 `1` 才算通过。
- 没有写出 reward.txt 时结果 unverified，不能补一个默认通过值。

## Spider2：官方子集与只读 SQL

`Spider2Adapter` 的 `scoreLabel` 是 `official-subset`，manifest 标记 `officialEvaluator: true`。

- `official-full` 依赖完整 assets；不完整时直接 fail-closed，不能降级成子集后仍标 full。
- prepare 阶段复制数据库快照，评分时校验 hash，避免 Agent 改库影响结果。
- 提交 SQL 与 gold SQL 都经过 `validate_read_only_sql()`；写 SQL 不能拿官方分。
- 官方分数来自 `evaluation_suite/evaluate.py:compare_pandas_table`，证据里保留 actualSql。

## MARBLE：许可证阻断

`MarbleAdapter` 当前 manifest 是 `licenseStatus: blocked-license`、`scoreLabel: blocked-license`。

- `assert_run_allowed()` 在许可证未批准前拒绝运行。
- `verify_assets()` 校验官方资产路径，阻止 "../" 逃出 source 目录。
- runner 的 timeout 会写 unverified report，而不是静默成功。
- 许可证状态是成绩资格门禁，不能只靠源码可编译就放行。

## RAG：Python HTTP/SSE 契约评分

`RagAdapter` 的 `scoreLabel` 是 `mrag-python-contract`、`officialEvaluator: false`。

- 这是 MRAG Python 服务的契约评测，不是外部官方成绩。
- `citation_recall` 需要完整 retrieval trace；没有 trace 时是 unverified hard gate。
- `expected_facts` 检查答案是否包含预期事实且不含禁止文本。
- token、wall time、status 等分数按预算和 trace 状态计算。

## 默认值与不变量

| 不变量 | 含义 |
|---|---|
| runnerMode 决定成绩边界 | Docker、官方子集、许可证阻断、契约评分不能混称 |
| 官方 verifier 必须留下证据 | reward.txt 缺失即 unverified |
| 只读 SQL 是硬门禁 | 写 SQL 与 hash 不匹配不能得官方分 |
| 许可证阻断先于运行 | blocked-license 不产生可公开成绩 |
| Python HTTP/SSE 是内部契约 | 不能标成官方 benchmark 成绩 |

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `evals/agent/src/cute_evals/benchmarks/skillsbench/adapter.py`
  - `evals/agent/src/cute_evals/benchmarks/spider2/adapter.py`
  - `evals/agent/src/cute_evals/benchmarks/marble/adapter.py`
  - `evals/agent/src/cute_evals/benchmarks/rag/adapter.py`
- 保护测试：
  - `evals/agent/tests/test_benchmark_skillsbench.py`
  - `evals/agent/tests/test_benchmark_spider2.py`
  - `evals/agent/tests/test_marble_runner.py`
  - `evals/agent/tests/test_rag_adapter.py`
- 修改检查清单：
  - 是否把 contract score 写成官方成绩？
  - 是否绕过 Docker verifier、只读 SQL、hash 或许可证门禁？
  - 是否保留 unverified 状态而不是默认通过？
  - 是否同步 manifest 的 runnerMode / licenseStatus？

## 变更记录

- 2026-11-29：第 40 轮审计补充四类 benchmark 适配器运行模式。
