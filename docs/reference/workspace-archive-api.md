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
- `WorkspaceArchiveApplicationService.writeArchive`
- 工作区禁用、无权限和路径异常处理。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentWorkspaceController.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/file/WorkspaceArchiveApplicationService.java`
- 保护测试：
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/file/WorkspaceArchiveApplicationServiceTest.java`

## 字段 / 契约来源

Controller 先检查 sessionId 非空，再设置 zip 响应类型和 Content-Disposition。文件名同时提供 ASCII fallback `workspace.zip` 和 UTF-8 编码的 `workspace-<sessionId>.zip`。

Service 先调用 `ConversationSessionAuthorizationService.ensureExistingSessionAccessible`，再检查 `WorkspaceService.isEnabled`。遍历 root 时只取普通文件、跳过符号链接，并要求 `file.toRealPath()` 仍位于真实 root 内。zip entry 使用 `/` 分隔，过滤 absolute path 和 `..` 前缀。

## 默认值与不变量

- 空 sessionId 返回 400。
- 无权限返回 403。
- 工作区未启用返回 503。
- 已提交响应后出错不再覆盖状态码，只记录日志。
- 合法文件名中的双点（如 `a..b.txt`）必须保留。
- 符号链接即使指向 workspace 内文件也不进包，避免路径语义漂移。

## 修改检查清单

- 是否改变状态码语义？
- 是否绕过 owner 校验？
- 是否允许符号链接或绝对路径进入 zip？
- 是否破坏 UTF-8 文件名？
