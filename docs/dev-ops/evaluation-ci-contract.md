---
title: 评测 CI 触发、发布确认与证据产物契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: agent eval PR/nightly/release workflows + ops gate
source_zread:
supersedes:
superseded_by:
---

# 评测 CI 触发、发布确认与证据产物契约

## 它解决什么问题

评测门禁文档列出了 PR、nightly、release 三类工作流，但没有把触发条件、人工确认、统一 `ops gate` 和证据上传路径写成稳定契约。本文记录可操作边界，便于排障和审计。

## 适用范围

- `.github/workflows/agent-eval-pr.yml`
- `.github/workflows/agent-eval-nightly.yml`
- `.github/workflows/agent-eval-release.yml`
- `evals/agent` 的 `ops gate`、`ops release` 与 `.eval-runs/` 证据目录。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `.github/workflows/agent-eval-pr.yml`
  - `.github/workflows/agent-eval-nightly.yml`
  - `.github/workflows/agent-eval-release.yml`
  - `docs/architecture/evaluation-gates-and-benchmarks.md`
- 保护测试：
  - 无独立单测；验收入口是 workflow 运行日志和上传的 `.eval-runs/` 证据。

## PR 工作流

触发条件：PR 改动命中 `evals/agent/**`、`Cute-agent-*/**`、`pom.xml` 或该 workflow 自身；也支持手动 `workflow_dispatch`。权限为 `contents: read`，并发组按 PR number 或 ref 分组并 `cancel-in-progress: true`。

主 job `cute-agent-bench`：

1. checkout 含 submodules，安装 Java 21 与 uv。
2. `uv sync --frozen --extra dev --extra frameworks`。
3. `uv run pytest`。
4. 跑 `pr-contract-ab.yaml` 的 A/B smoke。
5. 跑指定 Java 测试：trace sanitizer、trace export、ledger time range、fixture runner。
6. `cute-evals run --profile pr --suite all --out .eval-runs/pr`。
7. `skill-sim` 本地技能模拟。
8. 无论成功失败都上传 PR 证据：PR 与 A/B 的 report / html / attempts，以及 skill-sim 报告。

`judge-gate` 只在 `workflow_dispatch` 且 ref 为 `master` 时运行，需要 judge model、base URL 和 API key；执行 `--profile pr --suite all --require-judge`，输出上传到 `cute-agent-eval-judge`。

## Nightly 工作流

定时触发：`cron: 30 18 * * *`；也支持手动选择 LongMemEval split，缺省 `official-subset`。

流程包括：初始化 MySQL 与 schema、安装依赖、确定性 Java 契约测试、Python pytest、LongMemEval、MemoryAgentBench、memory isolation / update、两个 cache A/B。所有长评测步骤 `continue-on-error: true`，最后 `if: always()` 执行 `ops gate --min-pass-at-k 1.0`，统一收口后上传 nightly 证据。

## Release 工作流

仅手动触发，且输入 `confirmation` 必须逐字等于 `SHIP`；job 条件也再次检查该值。并发组 `agent-eval-release` 不取消进行中的运行，超时 720 分钟。

前置校验要求 LLM 与 judge 的 model、base URL、API key 全部存在。随后：

1. 初始化 MySQL schema。
2. 跑 release Java 契约测试与 Python pytest。
3. 跑 LongMemEval release split（可手动选 official-full）、MemoryAgentBench subset、memory isolation / update、两个 cache A/B。
4. `if: always()` 执行 `ops gate` 汇总 gate 报告。
5. `ops release` 记录版本、commit、模型和 `--min-pass-at-k 1.0`。
6. 上传所有 release、gate、release decision 证据。

##ops gate 语义

`ops gate` 是三类工作流的统一收口点：读取多份 report，检查门禁阈值，输出 gate 报告。长评测步骤允许 `continue-on-error`，但是否通过由 gate 决定，而不是由单个评测步骤的返回码决定。证据统一放在 `evals/agent/.eval-runs/`，并通过 `actions/upload-artifact@v4` 上传；缺失文件时 `if-no-files-found: warn`。

## 关键不变量

- release 必须显式 `SHIP`，没有自动发布。
- judge gate 只能在 master 手动触发。
- nightly 是定时巡检，release 是人工确认门禁。
- `ops gate` 是统一判定口，不能绕过。
- 失败也要上传证据，方便追溯。

## 修改检查清单

- 是否改变触发条件、路径过滤或并发策略？
- 是否改变 release 确认短语？
- 是否改变 judge gate 的分支 / 事件限制？
- 是否改变 `ops gate` 报告集合或阈值？
- 是否改变上传证据目录？

## 相关文档

- `docs/architecture/evaluation-gates-and-benchmarks.md`
- `docs/architecture/evaluation-and-task-review.md`
- `docs/reference/ab-experiment-cell-contract.md`
- `docs/dev-ops/observability.md`
