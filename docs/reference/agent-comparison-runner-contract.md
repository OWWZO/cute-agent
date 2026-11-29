---
title: Cute / Codex 对照评测运行器契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: compare dataset, app server, inspect scoring and trace normalization
source_zread:
supersedes:
superseded_by:
---

# Cute / Codex 对照评测运行器契约

## 它解决什么问题

对照评测总览说明有 Cute / Codex compare runner，但没有写清 App Server 事件、软预算收口、Inspect AI 评分方式、数据集 hash 和 workspace 只读路径校验。这些细节决定两边结果是否真的可比。

## 适用范围

- `compare/codex_app_server.py`：Codex App Server JSON-RPC 客户端与运行收口。
- `compare/inspect_task.py`：把已物化 attempts 交给 Inspect AI 评分。
- `compare/dataset.py`：对照数据集加载、hash 与 workspace 约束。
- `compare/scoring.py`：跨 runner trace 归一化和分数生成。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `evals/agent/src/cute_evals/compare/codex_app_server.py`
  - `evals/agent/src/cute_evals/compare/inspect_task.py`
  - `evals/agent/src/cute_evals/compare/dataset.py`
  - `evals/agent/src/cute_evals/compare/scoring.py`
- 保护测试：
  - `evals/agent/tests/test_codex_adapter.py`
  - `evals/agent/tests/test_compare_runner.py`

## Codex App Server

`run_app_server_case` 启动 `<command> app-server --stdio`，配置覆盖以 `-c key=value` 追加。`_AppServerClient` 从 stdout 读 JSON-RPC 事件，stderr 单独收集；关闭时先 terminate，5 秒后再 kill。

运行参数包括 workspace、prompt、finalization prompt、sandbox、approval、model、resume session、ephemeral 与软预算参数。软预算支持 `max_total_tokens`、`max_wall_ms`、`max_tool_calls`、`soft_limit_percent`，并在接近阈值时通过 finalization prompt 收尾，避免无限探索。

客户端累计 baseline token usage 和后续 usage update，记录 threadId、activeTurnId、finalText、toolCalls、tokenUsageUpdates、softReason 与 finalization 状态；事件被收集到 rawEvents 供 trace 审计。

## Inspect AI 评分

`run_compare_inspect` 不重新调用 Agent。它把已有 `CaseResult` 按 caseId 分组，转成 Inspect `Sample`，metadata 保留 agent、caseId、mode 和 attempts。

- `materialized_solver` 只把最后一次 attempt 的 finalText 放进 state，不生成新内容。
- `comparison_scorer` 要求所有 attempts 都 `passed=True` 且 status 为 passed；任一 attempt 为 unverified 时在解释里标出。
- model 使用 `mockllm/model`，日志写到 output_dir/inspect-logs；没有成功日志或 status 非 success 时抛错。

因此 Inspect 在这里是“物化结果的评分与日志容器”，不是执行引擎。

## 数据集与 workspace 约束

对照数据集 JSON 用 `compare-case.schema.json` 校验。每个 case 提供 workspace template、readOnlyPaths 和 expected.workspaceChecks。

`dataset_hash` 对 canonical JSON 取 `sha256:` 前缀摘要。workspace template 路径必须解析到 dataset 目录内，越界直接拒绝；readOnlyPaths 与 workspaceChecks.path 也逐项校验。加载结果记录 `datasetHash`，供 trace 与报告证明数据集没有被偷偷替换。

## Trace 归一化与评分

`normalize_trace` 复制原始 trace，补 `adapter`、workspace 路径、workspaceHash、datasetHash 与 schemaVersion `1.0`，并从 tool invocation 中提取 workspaceSync。写入前用 `compare-trace.schema.json` 校验，失败时给出具体路径。

`build_case_result` 生成统一 CaseResult：

- adapter 未验证时 `passed=None`、`status=unverified`。
- workspace checks 作为独立 scorer 写入证据。
- workspaceSync 无冲突且状态为 ok / 空时通过。
- tool_calls 超过预算时记为未通过。

## 关键不变量

- 对照运行必须使用同一数据集 hash 和 workspace 约束。
- workspace template 不能逃出 dataset 目录。
- Inspect 只评分已物化 attempts，不重跑 Agent。
- 未验证 adapter 不能算通过。
- 跨 runner trace 必须先归一化再评分。

## 修改检查清单

- 是否改变 App Server 参数或软预算收口？
- 是否改变 attempts 通过条件？
- 是否改变 dataset hash 或路径校验？
- 是否改变 trace schema 或证据字段？
- 是否同步 `test_codex_adapter.py` 与 `test_compare_runner.py`？

## 相关文档

- `docs/architecture/benchmark-adapters-and-comparison.md`
- `docs/reference/evaluation-trace-contract.md`
- `docs/reference/ab-experiment-cell-contract.md`
