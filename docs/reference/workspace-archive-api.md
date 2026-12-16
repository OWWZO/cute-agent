---
title: 会话工作区整包下载 API
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: workspace zip download endpoint
source_zread:
supersedes:
superseded_by:
---

# 会话工作区整包下载 API

## 它解决什么问题

说明前端“下载全部工作区”接口怎样校验会话归属、打 zip、排除符号链接，并给出哪些 HTTP 状态。

## 适用范围

- `GET /api/agent/workspace/{sessionId}/archive`
- `GET /api/agent/workspace/files/tree?sessionId=...&path=...`
- `GET /api/agent/workspace/files/stat?sessionId=...&path=...`
- `GET /api/agent/workspace/{sessionId}/content?path=...&v=...`
- `WorkspaceArchiveApplicationService.writeArchive`
- `WorkspaceFileApplicationService.listTree / stat / openContent`（存储由
  `WorkspaceProvider` 端口负责；本地实现 `LocalFsWorkspaceProvider`）
- 工作区禁用、无权限和路径异常处理。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentWorkspaceController.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/file/WorkspaceArchiveApplicationService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/file/WorkspaceFileApplicationService.java`
- 保护测试：
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/file/WorkspaceArchiveApplicationServiceTest.java`
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/file/WorkspaceFileApplicationServiceTest.java`
  - `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/agent/AgentWorkspaceControllerTest.java`

## 字段 / 契约来源

Controller 先检查 sessionId 非空，再设置 zip 响应类型和 Content-Disposition。文件名同时提供 ASCII fallback `workspace.zip` 和 UTF-8 编码的 `workspace-<sessionId>.zip`。

Service 先调用 `ConversationSessionAuthorizationService.ensureExistingSessionAccessible`，再解析 `WorkspaceRef` 并委托给对应 `WorkspaceProvider.writeArchive`。本地实现的遍历规则不变：只取普通文件、跳过符号链接，要求 `file.toRealPath()` 仍位于真实 root 内，zip entry 使用 `/` 分隔并过滤 absolute path 和 `..` 前缀。

## 默认值与不变量

- 空 sessionId 返回 400。
- 无权限返回 403。
- 工作区未启用返回 503。
- 已提交响应后出错不再覆盖状态码，只记录日志。
- 合法文件名中的双点（如 `a..b.txt`）必须保留。
- 符号链接即使指向 workspace 内文件也不进包，避免路径语义漂移。

## workspace 文件读取面

- 读取面只依赖 `WorkspaceProvider`（list / stat / open / writeArchive / watch）；
  本地磁盘、远端沙箱和对象存储通过新增实现扩展，`WorkspaceFileApplicationService`
  不再直接依赖 `Path`。`WorkspaceProviderRegistry` 按 `providerId` 选实现。
- `files/tree` 和 `files/stat` 先做会话归属校验，再通过
  `LocalFsWorkspaceProvider` 解析根 workspace；子会话沿
  `parent_session_id` 上溯到根，因此主 Agent、子 Agent、后台 Agent 共享文件树。
- 内容下发支持三态：本地 `StreamContent` 走流式响应，远端
  `RedirectContent` / `SignedUrlContent` 返回 302 + `Location`；重定向响应不参与
  本地 ETag / 304 判断。
- `files/tree` 支持可选 `path`、`limit`、`maxDepth` 与 `includeDirectories`（默认
  `false` 只返回文件，保持旧调用兼容）；传 `includeDirectories=true` 时当前遍历层
  的目录也作为条目返回（`directory=true`、`size=0`、`contentType=null`）。右侧工作区
  显式传 `maxDepth=1&includeDirectories=true`，展开文件夹时再带 `path` 请求下一层。
- 遍历默认最多 2000 个文件、12 层目录；每次请求上限 5000 个文件、24 层。
- 跳过 `.git`、`.svn`、`.hg`、`.cute`、`node_modules`、`.venv`、`__pycache__`、
  `.cache` 和符号链接。
- 内容 URL 不带 token：拿到 `sessionId + 精确相对路径` 即可读取，供 iframe /
  img / 外部分享直接打开。路径仍受 workspace 根约束，不能穿越到根外；
  读取侧不创建目录，未知 sessionId 只返回 404。文件内容不依赖文件服务索引
  或会话产物登记。
- `files/tree` / `files/stat` 返回 `version`，内容 URL 带 `v`。`v` 与当前版本
  一致时返回 `Cache-Control: private, max-age=31536000, immutable` 和 `ETag`；
  `v` 缺失或与当前版本不一致时返回 `private, no-cache` 和最新内容；
  `If-None-Match` 命中时返回 304。旧版本 URL 不会被长期缓存。

## 修改检查清单

- 是否改变状态码语义？
- 是否绕过 owner 校验？
- 是否允许符号链接或绝对路径进入 zip？
- 是否破坏 UTF-8 文件名？
