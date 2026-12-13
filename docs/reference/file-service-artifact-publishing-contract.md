---
title: 文件服务与产物发布契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: file manage api + etag/range + upload + browser url normalization
source_zread:
supersedes:
superseded_by:
---

# 文件服务与产物发布契约

## 它解决什么问题

本文说明文件服务的 `/get_file`、`/upload_file`、`/register_file`、`/download`、`/preview` 等接口语义，以及 ETag、Range、HTML CSP 和浏览器 URL 归一化规则。

## 适用范围

- 文件读取、上传、注册、列表、下载、预览。
- ETag / If-None-Match / Range。
- HTML 预览 CSP sandbox。
- Java 产物注册与 multipart 上传。
- 前端下载 URL 到预览 URL 的归一化。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `cute-tool/cute_tool/api/file_manage.py`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceFileRegistration.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/gateway/CuteFileGateway.java`
  - `ui/src/utils/fileUrl.ts`
- 保护测试：
  - `cute-tool/tests/test_file_manage_api.py`
  - `ui/src/utils/fileUrl.test.ts`
  - `ui/src/utils/markdownArtifacts.test.ts`

## 字段 / 契约来源

`cute-tool/cute_tool/api/file_manage.py` 定义七类接口和 ETag / Range / HTML 预览行为。Java 侧 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceFileRegistration.java` 登记本地产物，`Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/gateway/CuteFileGateway.java` 通过 multipart 上传。前端 `ui/src/utils/fileUrl.ts` 把下载 URL 归一化为可预览 URL。

## 默认值与不变量

- ETag 与 Starlette 行为一致，兼容弱校验和多值 If-None-Match。
- Range 请求不能被 304 吞掉，PDF 分段加载依赖此行为。
- HTML 预览必须设置 CSP sandbox。
- 上传路径与 register root 必须隔离。
- `fileListOnly` 事件只填充文件列表，不自动打开预览；CLI / browser / code_mode /
  workspace write/edit 的产物都属于这一类，不得生成时间线 `artifact` 行。
- 可展示的文档产物事件必须带完整 `fileInfo`（`fileName / relativePath / domainUrl /
  ossUrl / fileSize`）；`artifact` 行只能从这份自包含数据渲染文件卡。
- 下载 URL 与预览 URL 的转换不能跨 origin。

## 修改检查清单

- 是否改变 ETag 或 Range 语义？
- 是否放宽 HTML CSP？
- 是否影响上传路径隔离？
- 是否改变浏览器 URL 归一化？
- 是否同步 file manage 测试？
