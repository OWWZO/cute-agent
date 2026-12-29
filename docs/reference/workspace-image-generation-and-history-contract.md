---
title: 工作台图片生成与历史分页契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: image generation workspace + history
source_zread:
supersedes:
superseded_by:
---

# 工作台图片生成与历史分页契约

## 适用范围

本文覆盖独立图片生成工作台的 HTTP 入口、应用服务、批次持久化、历史分页和前端状态。`docs/reference/file-and-image-tools.md` 负责 Agent 图片工具与上游路由。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/image/AgentImageGenerationController.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/image/WorkspaceImageGenerationApplicationService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/image/service/IImageGenerationExecutionKernel.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/image/model/WorkspaceImageGenerationHistoryBatch.java`
  - `ui/src/pages/WorkspaceImageGeneration/index.tsx`
  - `ui/src/pages/WorkspaceImageGeneration/batch.ts`
  - `ui/src/pages/WorkspaceImageGeneration/useImageEditor.ts`
  - `ui/src/pages/WorkspaceImageGeneration/useImageGenerationHistory.ts`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentImageGenerationControllerTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/WorkspaceImageGenerationServiceTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/image/ImageGenerationBatchPersistenceServiceImplTest.java`
  - `ui/src/pages/WorkspaceImageGeneration/utils.test.ts`
- 已知漂移：
  - 历史计划里有大量设计描述，稳定文档只以当前代码为准。

## HTTP 入口

- `POST /api/agent/image-generation/generate`：提交生成请求，返回 `WorkspaceImageGenerationRespVO`。
- `GET /api/agent/image-generation/history`：按 `pageNo`、`pageSize` 分页，默认 1 / 10。

Controller 负责 VO 映射和错误包装，不承载生成逻辑。

## 应用服务与持久化

`WorkspaceImageGenerationApplicationService`：

- `generate()` 调用领域执行内核，返回 view。
- `queryHistory()` 把分页 query 交给领域服务，再映射成 history page view。

历史批次 `WorkspaceImageGenerationHistoryBatch` 保存批次内的生成数量、源图数量、mask 图数量、fallback 标记等摘要字段，避免前端重新解析大 payload。

## 前端状态

- `index.tsx` 组织工作台页面。
- `batch.ts` 决定是否处于 edits 批量模式，以及是否按多图提交。
- `useImageEditor.ts` 管理编辑器状态。
- `useImageGenerationHistory.ts` 管理 `historyBatches`、`historyTotal`、`historyPageNo`、loading / loadingMore / error，并支持替换式加载与追加式加载更多。

## 关键不变量

- 生成结果要转成 artifacts，不能只停留在前端内存。
- 历史按批次分页，前端追加时不能重复覆盖。
- 批量 edits 只有在 `mode=edits`、`batchMode=true`、图片数大于 1 时成立。
- Controller 只做协议适配。
- fallback 信息需要随批次保存。

## 变更记录

- 2026-11-29：根据第 35 轮只读审计新增。

## Owner isolation (2026-12-29)

- History is owner-isolated: `owner_user_id` is persisted with each
  workspace batch and `GET /api/agent/image-generation/history` only
  returns rows owned by the authenticated user. No identity means no
  rows (fail closed).
- Legacy rows with `owner_user_id IS NULL` are not shown to anyone and
  are not migrated to an admin gallery.
- Migration: `Cute-agent-app/src/main/resources/db/migrations/20261229_image_generation_history_owner.sql` (idempotent).
