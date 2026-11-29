---
title: Agent Browser 云端会话与凭证脱敏契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: kernel browser session + live view + credential redaction
source_zread:
supersedes:
superseded_by:
---

# Agent Browser 云端会话与凭证脱敏契约

## 它解决什么问题

Agent Browser 是一套按用户隔离的云端 Kernel 浏览器生命周期，和用户本机浏览器配对 / BSK relay 不是同一条链路。本文说明会话创建、复用、重置、live view 打开，以及 CDP 地址与 API Key 不得落库、回包或进入日志的边界。

## 适用范围

- `/api/agent/agent-browser` 的 ensure / status / reset。
- Kernel 浏览器 session 的创建、读取、复用和删除。
- 前端 Agent Browser chip 的 live view 打开与重置。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/port/AgentBrowserSessionAdapter.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/port/AgentBrowserCredentialRedactor.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentBrowserController.java`
  - `ui/src/components/GeneralInput/AgentBrowserChip.tsx`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentBrowserSessionServiceTest.java`
- 已知漂移：
  - `docs/architecture/browser-relay.md` 覆盖本机 relay 配对链路，不覆盖 Kernel 云端浏览器会话。

## 生命周期

- `ensure()`：按 `UserRequestContext.requireUserId()` 获取或创建该用户的 Kernel 浏览器，并返回 `AgentBrowserLiveView`。响应的 `Cache-Control` 为 `no-store`。
- `status()`：返回 `AgentBrowserSessionStatus`，只表达状态，不泄漏 CDP 端点。
- `reset()`：显式删除当前用户浏览器 session；Kernel 返回 404 时按幂等成功处理。

持久化行只保存稳定的 `owner_key` 与浏览器映射。CDP 地址每次从 Kernel 成功解析时读取，不写入 MySQL。事务边界只包住读-改-写，Kernel HTTP 调用在事务外完成。

## 凭证脱敏

`AgentBrowserCredentialRedactor` 在异常跨越 adapter 边界前处理：

- 直接替换完整 API Key。
- 脱敏 `Bearer <token>`。
- 脱敏 `cdp_ws_url`、`jwt`、`api_key`、`access_token`、`refresh_token`、`token`、`password`、`secret` 等具名字段。
- 脱敏所有 `ws://` / `wss://` endpoint。
- 脱敏 query string 中的 `jwt` / token 类参数。

测试验证：持久化 JSON 不含 `cdp_ws_url`；live view 返回字段不含 `cdpWsUrl`；异常消息不含 CDP URL 或 JWT。

## 关键不变量

- 用户维度严格隔离，不能跨 owner 复用浏览器 session。
- CDP 地址不得落库、不得进入公开响应、不得出现在异常文案。
- live view URL 必须存在且可解析后才能交给前端。
- 重置是用户显式动作，404 按幂等成功。
- ensure 响应必须 `no-store`，避免浏览器缓存带凭证的页面。

## 修改检查清单

- 是否改变 owner_key 的生成或解析？
- 是否把 CDP URL 写进数据库或日志？
- 是否新增可能带凭证的响应字段？
- 是否绕过 `AgentBrowserCredentialRedactor` 抛异常？
- 是否同步 `AgentBrowserSessionServiceTest` 的脱敏断言？

## 相关文档

- `docs/architecture/browser-relay.md`
- `docs/reference/api-catalog.md`
- `docs/reference/configuration-catalog.md`
- `docs/reference/test-suite-map.md`
