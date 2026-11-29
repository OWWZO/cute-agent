---
title: Composer 附件上传队列状态机契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: composer attachment upload queue + file normalization
source_zread:
supersedes:
superseded_by:
---

# Composer 附件上传队列状态机契约

## 它解决什么问题

输入区附件上传是一个小型但容易出错的状态机：`pending`、`uploading`、`success`、`error` 四个状态要稳定显示，异步回调不能创建幽灵附件，会话切换要清空旧附件，重试必须读取最新 File。

## 适用范围

- `uploadQueue.ts` 的纯状态更新。
- `useAttachmentUploads.ts` 的 React hook。
- `agentFile.ts` 的上传响应归一化。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `ui/src/components/GeneralInput/uploadQueue.ts`
  - `ui/src/components/GeneralInput/useAttachmentUploads.ts`
  - `ui/src/components/GeneralInput/UploadAttachmentChip.tsx`
  - `ui/src/services/agentFile.ts`
- 保护测试：
  - `ui/src/components/GeneralInput/uploadQueue.test.ts`
- 已知漂移：
  - `docs/reference/file-service-artifact-publishing-contract.md` 覆盖文件服务与 URL 归一化，但不覆盖输入区队列状态机。

## 状态机

| 状态 | 含义 | 进入方式 |
|---|---|---|
| `pending` | 已入队，尚未开始上传 | `addAttachmentUploads` |
| `uploading` | 正在上传 | `uploadAttachment` 开始 |
| `success` | 上传成功，带 `uploadedFile` | `markUploadSuccess` |
| `error` | 上传失败，带 error 文案 | `markUploadError` |

`updateUpload` 对所有状态更新返回新 queue；未知 id 原样返回，防止异步回调在附件已删除后重新创建条目。

## 队列与顺序

- `attachmentUploads` 用 id 索引状态。
- `attachmentOrder` 单独维护用户看到的稳定顺序。
- 同一 id 只入队一次，不会重复新增。
- 删除附件同时移除 state 和 order 中的 id。
- 会话切换时同时清空 queue 和 order，避免旧会话附件出现在新会话。

`attachmentUploadsRef` 只用于 retry 等异步回调读取最新 File；渲染仍以 React state 为准。

## 上传与归一化

上传调用 `agentFileApi.uploadConversationFile(sessionId, file)`，POST 到 `/api/agent/file/upload`，form data 带 `sessionId`。

成功后 `normalizeUploadedFile` 统一：

- `previewUrl`：`previewUrl || url || downloadUrl`，再走 `normalizeFileUrlForBrowser`。
- `downloadUrl`：`downloadUrl || url`，再归一化。
- `type`：`file.type` 或按文件名扩展名 / mimeType 推断。
- `size`：`Number(file.size) || 0`。
- 保留 `resourceKey`、`mimeType`、`originFileName`。

失败时优先用 Error.message，否则显示“上传失败，请稍后重试”。

## 关键不变量

- 状态更新不可变，未知 id 不产生幽灵附件。
- 顺序数组与状态表同步维护。
- 多文件可并行上传，结果按 id 合并。
- sessionId 变化时清空全部本地附件状态。
- retry 读取 ref 中的最新 File。
- 后端不同字段优先级统一在归一化层消化。

## 修改检查清单

- 是否新增状态或改变状态名？
- 是否让未知 id 重新创建附件？
- 是否改变 order 去重 / 删除逻辑？
- 是否漏掉 session 切换清理？
- 是否改变 URL 字段优先级？
- 是否同步 `uploadQueue.test.ts`？

## 相关文档

- `docs/reference/file-service-artifact-publishing-contract.md`
- `docs/architecture/frontend-architecture.md`
- `docs/reference/api-reference.md`
