---
title: 评测服务 API
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: task review jobs + evidence + report artifacts
source_zread:
supersedes:
superseded_by:
---

# 评测服务 API

## 它解决什么问题

本文说明 Python 评测服务暴露的异步 Task Review 作业接口：创建、查询、取消、报告、证据和健康检查。

## 适用范围

- `POST /task-review/jobs` 创建作业。
- `GET /task-review/jobs/{id}` 查询状态。
- `report.md` 与 `evidence` 结果读取。
- 取消与 healthcheck。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `evals/agent/src/cute_evals/service/app.py`
  - `evals/agent/src/cute_evals/task_review/jobs.py`
  - `evals/agent/src/cute_evals/task_review/storage.py`
  - `evals/agent/src/cute_evals/task_review/evidence_index.py`
  - `ui/src/services/taskReview.ts`
  - `ui/src/components/TaskReview/DeveloperActionCard.tsx`
- 保护测试：
  - `evals/agent/tests/test_task_review.py`
  - `evals/agent/tests/test_task_review_evidence.py`

## 契约与流程

1. 前端创建 task review job。
2. 服务端持久化 job 状态和输入。
3. 异步执行 judge / evidence 流程。
4. 前端轮询 job 状态。
5. 完成后读取报告和证据索引。
6. 用户可取消尚未完成的 job。

## 默认值与不变量

- job id 必须稳定且可查询。
- 证据引用必须能在 evidence bundle 中找到原句。
- 报告文件是产物，不应被前端重新计算。
- 取消后不能继续写成功结果。
- healthcheck 只表示服务可用，不表示某个 job 成功。
- 错误码要能区分参数错误、执行失败和证据校验失败。

## 修改检查清单

- 是否新增或修改 API 路径？
- 是否改变 job 状态机？
- 是否影响证据引用校验？
- 是否同步前端 `taskReview.ts`？
- 是否补 service / storage 测试？
