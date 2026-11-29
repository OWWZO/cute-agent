---
title: 认证会话与刷新令牌轮换契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: auth session + refresh token rotation + cookie lifecycle
source_zread:
supersedes:
superseded_by:
---

# 认证会话与刷新令牌轮换契约

## 它解决什么问题

认证总览只写了注册、登录、刷新、登出和 refresh cookie。真正容易出错的是服务端会话状态：原始 refresh token 是否落库、刷新是否轮换、旧 token 能否复用、滑动过期和绝对上线的关系、登出全部与改密保留当前会话的差别。本文把这些字段级规则收口。

## 适用范围

- `AuthApplicationService` 的注册、登录、刷新、登出、登出全部、改密和 access token 校验。
- `UserAuthSession` 的会话有效期和归属判断。
- `AuthController` 的 `/api/auth/*` cookie 行为。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/auth/AuthApplicationService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/auth/entity/UserAuthSession.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/auth/AuthController.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/application/auth/AuthApplicationServiceTest.java`

## 令牌与会话状态

- Access token 由 `JwtTokenService` 签发，包含 `userId` 与 `sessionId`。
- Refresh token 是 32 字节安全随机数，经 URL-safe Base64 无填充编码。
- 服务端只保存 refresh token 的 SHA-256 十六进制摘要，字段是 `refreshTokenHash`；原始 refresh token 不进入 `UserAuthSession`。
- 每次刷新都生成新的 refresh token 和新摘要，并通过 `rotate(sessionId, oldHash, newHash, refreshedAt, nextExpiry)` 原子替换。
- 旧摘要复用时 `rotate` 返回 `false`，请求按登录失败处理，错误为“Refresh token was already used”。

## 有效期

- 初次签发：滑动窗口 `REFRESH_SLIDING_DAYS = 30`，`expiresAt = createdAt + 30 天`。
- 每次成功刷新：`expiresAt = min(now + 30 天, createdAt + 365 天)`。
- 绝对上限：`UserAuthSession.ABSOLUTE_LIFETIME_DAYS = 365`，会话无论如何不能活过创建时间后的 365 天。
- `isUsableAt(now)` 要求未撤销、有创建时间和过期时间、当前时间早于滑动过期时间和绝对过期时间。

## HTTP 行为

- Cookie 名称：`cute_refresh_token`。
- 注册、登录、刷新成功时写回新 cookie，`maxAge` 为 30 天；属性为 `httpOnly`、`path=/`，`secure` 和 `sameSite` 由 `auth.refresh-cookie.secure` / `auth.refresh-cookie.same-site` 控制，缺省 `false` / `Lax`。
- 登出和登出全部会写 `maxAge=0` 的清理 cookie。
- `/api/auth/refresh` 从 cookie 读取 refresh token；`/api/auth/logout` 也只依赖该 cookie。
- `/api/auth/logout-all`、`/api/auth/me`、`/api/auth/password` 从 `AuthenticationFilter` 写入的请求属性取当前 principal；principal 缺失返回 401。

## 收口语义

- `logout`：按 refresh token 摘要撤销单个会话；cookie 缺失或为空时服务端仍返回成功并清理 cookie。
- `logoutAll`：撤销该用户的全部会话。
- `changePassword`：先校验旧密码，再更新密码哈希；带合法 `currentSessionId` 时调用 `revokeByUserIdExcept` 保留当前会话，否则撤销全部会话。`currentSessionId` 必须属于该账号，传入他人会话会降级为“撤销全部”。
- `verifyAccessToken`：JWT 有效还不够，还要账号 active、会话存在、会话属于该账号且未过期。

## 关键不变量

- 原始 refresh token 只能出现在响应 cookie 中，不能持久化。
- 刷新即轮换；旧摘要不可复用。
- 滑动续期不能突破 365 天绝对上限。
- access token 必须同时通过 JWT 校验和服务端会话校验。
- 改密保留当前会话时，必须先确认会话归属。

## 修改检查清单

- 是否改变摘要算法、token 长度或编码？
- 是否改变轮换的原子性或失败文案？
- 是否改变滑动 / 绝对过期？
- 是否改变 cookie 名称、属性或清理行为？
- 是否同步 `AuthApplicationServiceTest`？

## 相关文档

- `docs/architecture/auth-and-authorization.md`
- `docs/reference/api-reference.md`
- `docs/reference/api-catalog.md`
