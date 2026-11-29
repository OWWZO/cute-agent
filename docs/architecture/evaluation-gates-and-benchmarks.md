---
title: 评测门禁与 Benchmark 契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: eval gates + benchmarks + CI release gates
source_zread:
supersedes:
superseded_by:
---

# 评测门禁与 Benchmark 契约

## 它解决什么问题

`evaluation-and-task-review.md` 讲 Task Review 证据链，本文补上另一半：benchmark、gate、profile、CI 门禁怎样决定一次评测能不能通过。

## 当前系统怎么做

评测 CLI 在 `evals/agent/src/cute_evals/cli.py`，运行编排在 `ops.py`，门禁判断在 `gate.py`。用例与 benchmark 配置在 `cases/`、`benchmarks/`、`experiments/`。GitHub Actions 提供 PR、nightly、release 三类入口。

门禁不是单纯看 pass rate，还要看 schema、token budget、tool call、失败归因、基线对比和 runner 是否成功结束。失败运行不能被当成低分通过。

## 模块边界

- `evals/agent/src/cute_evals/cli.py`：命令入口。
- `evals/agent/src/cute_evals/ops.py`：运行与报告编排。
- `evals/agent/src/cute_evals/gate.py`：门禁判断。
- `evals/agent/schemas/`：报告、verdict、experiment、compare schema。
- `.github/workflows/agent-eval-pr.yml`、`agent-eval-nightly.yml`、`agent-eval-release.yml`：CI 入口。

## 主调用链

1. CLI 解析 benchmark / case / profile / output dir。
2. Ops 层启动 runner，收集每个 case 的 verifier、test pass rate、tokens、tool calls、status。
3. 报告写入 schema 约束的 JSON。
4. Gate 读取报告和基线配置，判断是否通过。
5. PR workflow 给出 PR 级门禁；nightly 和 release 使用更完整或更严格的门禁。

## 关键不变量

- token limit 或 runner 失败必须显式标注，不能算通过。
- 基线比较必须基于同一命令、只改命名参数、写到新的 `-vN` 输出目录。
- 门禁结果必须能回溯到 case 级证据。
- schema 变更必须同步 CLI、gate、workflow 和报告消费者。
- 不要把历史 baseline 当作当前通过证明。

## 已知偏差

- `docs/plans/active/` 中评测计划很多，代表期望状态；当前门禁以 `gate.py` 和 workflow 为准。
- `evals/agent/cases/` 数量大，不应逐 case 写文档，只维护套件说明。

## 相关决策

- 评测编排与门禁分离。
- PR / nightly / release 使用不同 workflow，但共享同一套 CLI 和 schema。
- 报告以 schema 作为跨语言契约。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `evals/agent/src/cute_evals/gate.py`
  - `evals/agent/src/cute_evals/ops.py`
  - `evals/agent/src/cute_evals/cli.py`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentTaskReviewController.java`
- 保护测试：
  - `evals/agent/tests/test_gate.py`
  - `evals/agent/tests/test_ops.py`
  - `evals/agent/tests/test_cli.py`
- 修改检查清单：
  - 是否改变通过/失败语义？
  - 是否影响 baseline 对比？
  - 是否保持 case 级证据可回溯？
  - 是否同步 workflow 参数？

