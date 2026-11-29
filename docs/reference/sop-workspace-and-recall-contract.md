---
title: SOP 工作台与 PlanSOP 召回契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: SOP CRUD + Qdrant vectors + PlanSOP semantic recall
source_zread:
supersedes:
superseded_by:
---

# SOP 工作台与 PlanSOP 召回契约

## 它解决什么问题

说明 SOP 管理接口如何把 SOP 写入 Qdrant，以及 PlanSOP 如何基于名称/步骤双向量召回并生成计划提示词。

## 适用范围

- `/v1/sop/list|get|upsert|delete|status|recall_test`。
- `SopWorkspaceService`。
- `PlanSOP.sop_choose`。
- 前端 SOP 工作台与 service 映射。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `cute-tool/cute_tool/api/sop.py`
  - `cute-tool/cute_tool/tool/sop_workspace.py`
  - `cute-tool/cute_tool/tool/plan_sop.py`
  - `ui/src/pages/WorkspaceSop/index.tsx`
  - `ui/src/services/sopWorkspace.ts`
- 保护测试：
  - `cute-tool/tests/test_web_fetch_api.py`

## 字段 / 契约来源

SOP 管理接口统一返回 `{ code: 200, data, requestId }`。状态支持 `online`、`offline`、`draft`；upsert 接收 `sopName`、`sopDesc`、`sopType`、`sopSteps` 和 `status`。前端 service 负责 snake_case / camelCase 映射与错误归一。

Qdrant 是 SOP 的唯一存储。`build_sop_string` 用固定顺序拼接名称、描述、步骤标题和子步骤，保证重建向量输入稳定。每个 SOP 有 `name` 与 `sop_string` 两类 point，`vector_type`、`sop_id`、`status` 必须有 payload index。

PlanSOP 在未启用 Qdrant 且显式传入候选时走 rerank；否则分别召回 name 和 sop_string 两路，按 `sop_id` 去重、排序并截取候选。模式分为 `HIGH_MODE`、`COMMON_MODE`、`NO_SOP_MODE`，最终把选中 SOP 展平成顺序文本注入计划 prompt。

## 默认值与不变量

- `SOP_COLLECTION_NAME` 默认 `sop_plan`，向量维度默认 1024，距离使用 COSINE。
- Qdrant 配置优先 `QDRANT_URL`，否则 `QDRANT_HOST/QDRANT_PORT`。
- Embedding 优先 `EMBEDDING_URL`，否则复用 `TEXT_EMBEDDING_*`。
- `SOP_QDRANT_ENABLE` 解析必须把 `false` 当假，不能做非空字符串真值判断。
- 召回按 `sop_id` 去重，低相关候选不能无限进入 prompt。
- 管理台保存前清洗空步骤，服务端只接收可召回内容。

## 修改检查清单

- 是否改变 sop_string 拼装顺序？
- 是否改变双向量 or rerank 路径？
- 是否改变状态语义？
- 是否同步前端字段映射？
- 是否补齐 payload index？
