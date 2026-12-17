---
title: 评测与任务审查架构
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: evals + task review + trace export + judge
source_zread:
supersedes:
superseded_by:
---

# 评测与任务审查架构

## 它解决什么问题

本文说明项目怎样把一次 Agent 运行变成可评测证据：后端导出脱敏 trace bundle，Python eval 系统运行 case / benchmark / judge，前端 Task Review 页面展示报告与证据。

## 当前系统怎么做

后端入口是 `AgentTaskReviewController` 和 `TaskReviewApplicationService`，负责 preflight、单 session bundle、tree bundle、模型配置查询。`TaskReviewTraceExportService` 从 execution ledger 详情构建 bundle，`TaskReviewTraceSanitizer` 做敏感值扫描和脱敏。

评测主体在 `evals/agent/`。它有 cases、schemas、benchmarks、experiments、src 和 tests，覆盖 task review、semantic judge、WorkBuddyBench、RAG、react、production 等套件。启动脚本是 `scripts/start-eval.ps1`，CI 里有 PR / nightly / release workflow。

## 模块边界

- `Cute-agent-case/.../agent/review/`：后端任务审查用例层。
- `Cute-agent-trigger/.../http/agent/AgentTaskReviewController.java`：HTTP 入口。
- `Cute-agent-app/src/test/java/.../eval*`：Java 侧 CLI 与 trace 工具。
- `evals/agent/src/cute_evals/`：Python 评测实现。
- `evals/agent/cases/`：评测用例。
- `evals/agent/schemas/`：证据、诊断、报告、verdict schema。
- `ui/src/pages/TaskReview/`、`ui/src/components/TaskReview/`、`ui/src/services/taskReview.ts`：前端展示和调用。
- `ui/src/pages/TaskReview/runSelection.ts`：运行选择、续跑归并和回合分组。

## 主调用链

1. 用户在 Task Review 页面选择 session 或 tree。
2. 前端调用 preflight，确认 session 存在且有足够证据。
3. 后端 `exportBundle` / `exportTreeBundle` 读取 ledger，构建 trace。
4. `TaskReviewTraceSanitizer` 扫描敏感信息并脱敏。
5. 前端把 bundle 或服务端评测结果交给评测链。
6. Python eval 系统按 case schema 运行 judge / verifier / scorer。
7. 输出通过 schema 约束，前端展示 pass rate、证据、失败归因和修复建议。

## 数据流 / 状态流

关键产物包括：

- execution ledger detail：原始运行事实。
- trace bundle：脱敏后的审查证据。
- task-review schema：结构化报告。
- evidence schema：证据片段。
- diagnostics schema：失败归因。
- judge verdict：判定结果。

这套链路的核心不是“打分”，而是让每个分数能回溯到具体事件、工具调用、消息或文件产物。

## 关键不变量

- trace 必须先脱敏再导出或展示。
- tree review 保持单一全局 Judge 边界，不能把每个子 session 当成完全独立项目。
- 子 session 可以独立回放，但最终报告要保留父子关系。
- 前端详情页的轮询必须能跨过瞬时失败：单次 `getTaskReviewJob` 失败不能永久停掉
  轮询，只退避后继续；超过上限仍无终态时显示“仍在进行，请稍后刷新”，不能永远
  停在“进行中”。
- tree 范围的口径以 `fast.subject` 为准：会话数取 `subject.sessions.length`，Run 数
  取 `subject.runCount`；不能把单次 `requestIds[0]` 或截断后的 `runs` 长度当成整棵树。
- schema 变更必须同步 Python schema、Java bundle 和前端类型。
- 评测命令必须记录模型、case、参数和输出目录，便于复现。
- Task Review 的回合分组把 `resume_` 前缀和无 queryPreview 的后续 run 归并到当前回合；`RUNNING` / `WAITING_INPUT` 未结束的运行不能提交审查。
- 不能把失败评测误报为通过；token limit 或执行失败必须显式标注。

## 已知偏差

- `docs/plans/active/` 中有大量评测计划，代表演进方向，不等于当前稳定契约。
- `evals/` 文件数量很大，其中很多是 case / baseline / fixture，不应逐文件写文档。
- Java CLI 与 Python eval 系统都属于评测链，入口不同但语义必须一致。

## 相关决策

- 证据先脱敏，再进入 judge 或前端。
- 用 schema 固化评测输出，避免报告格式漂移。
- Java 负责从 ledger 提取事实，Python 负责评测编排和判定。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/review/TaskReviewApplicationService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/review/TaskReviewTraceExportService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/review/TaskReviewTraceSanitizer.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentTaskReviewController.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/EvalBenchmarkLiveRunnerCli.java`
  - `scripts/start-eval.ps1`
  - `evals/agent/README.md`
  - `ui/src/pages/TaskReview/runSelection.ts`
  - `ui/src/pages/TaskReview/detail.tsx`
  - `ui/src/components/TaskReview/TaskReviewReport.tsx`
  - `evals/agent/schemas/task-review-evidence.schema.json`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/application/agent/review/TaskReviewApplicationServiceTest.java`
  - `evals/agent/tests/test_task_review.py`
  - `evals/agent/tests/test_task_review_evidence.py`
  - `evals/agent/tests/test_semantic_judge_evidence.py`
  - `ui/src/components/TaskReview/TaskReviewReport.test.tsx`
- 修改检查清单：
  - 是否影响 trace 脱敏？
  - 是否改变 tree review 的 Judge 边界？
  - 是否同步 schema / Java VO / 前端类型？
  - 是否保留失败归因证据？
  - 评测输出是否可复现且未被误报为通过？
