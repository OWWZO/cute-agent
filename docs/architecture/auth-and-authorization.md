---
title: 认证、授权与安全边界
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-15
verified_commit: working-tree
scope: auth + session ownership + channel binding + outbound security
source_zread:
supersedes:
superseded_by:
---

# 认证、授权与安全边界

## 它解决什么问题

本文说明“能登录”和“能访问某个资源”是两件事：前者由 JWT / refresh token 完成，后者由 session ownership、channel binding ownership、浏览器连接 ownership 和外部 URL 安全边界共同完成。

## 当前系统怎么做

认证入口是 `AuthController` 和 `AuthenticationFilter`。`AuthApplicationService` 负责注册、登录、刷新、登出、全部登出、me 和修改密码；`JwtTokenService` 负责签发和验证 access token；`JwtSecretProvider` 支持配置 secret 或 secret file。

refresh token 使用 cookie `cute_refresh_token`；服务端只存 SHA-256 摘要，刷新即轮换，旧摘要不可复用，滑动续期受 365 天绝对上限约束。字段级契约见 `docs/reference/auth-session-and-refresh-contract.md`。access token 是 Bearer token，前端请求失败后会刷新再重试。

业务授权分散在多个边界：

- session 访问由 `ConversationSessionAuthorizationService` 一类服务判断。
- channel binding 由 `ChannelBindingOwnershipAdapter` 判断 owner。
- browser / BSK session 由 relay 层判断 session 是否属于用户。
- 外部 URL 访问由 domain 的 `OutboundUrlGuard` 做校验，并通过端口交由 infrastructure 的 `PinnedHttpFetcher` 钉住已校验 IP，阻止 SSRF 与危险地址。

## 模块边界

- `Cute-agent-domain/.../auth/`：用户账号、认证 session 实体与仓储接口。
- `Cute-agent-case/.../auth/`：认证用例、JWT、密码策略。
- `Cute-agent-trigger/.../http/auth/`：HTTP 入口与过滤器，含 `AuthController.java`。
- `Cute-agent-domain/.../agent/security/`：外部 URL 校验规则；`SkillPackageDownloadPort` 声明下载端口。
- `Cute-agent-infrastructure/.../http/`：`PinnedHttpFetcher` 的 OkHttp 连接与 IP 钉住实现。
- `Cute-agent-infrastructure/.../channel/`：渠道绑定与 QQ Bot 接入安全。
- `Cute-agent-trigger/.../browser/bsk/`：浏览器连接鉴权。

## 主调用链

1. 用户登录，服务端校验账号密码并创建 auth session。
2. `JwtTokenService` 签发 access token，refresh token 写入 cookie。
3. 后续请求经过 `AuthenticationFilter`，解析 Bearer token 并写入 request attribute。
4. 业务接口在处理 session、channel、browser 或 task review 前，再次做资源级 owner 校验。
5. 如果工具访问外部 URL，`OutboundUrlGuard` 校验协议、host、解析 IP 与重定向风险。

## 数据流 / 状态流

安全相关状态包括：

- UserAccount：状态与角色。
- UserAuthSession：滑动过期、绝对过期、用户归属。
- channel binding：appId / ownerUserId / 连接状态。
- browser connection：userId / browserId / connectionId。
- BSK token / adapter secret：握手和 CLI 连接凭据。

## 关键不变量

- access token 只能证明身份，不能直接证明对某个 session 有权限。
- refresh token 必须绑定 auth session，logout / logoutAll 要让会话失效。
- 渠道绑定只能由 owner 操作。
- 浏览器 session 只能由所属用户控制。
- 外部 HTTP 访问要防 localhost、内网地址、DNS rebinding 和危险重定向。
- 领域层不得直接依赖技术 HTTP 客户端；需要下载时必须经端口注入，由基础设施实现 IP 钉住。
- 敏感字段不能进入 toString、日志或评测 bundle。
- 管理角色与普通用户权限边界不能混在前端隐藏逻辑里。

## 已知偏差

- 认证代码在 `case`、`trigger`、`domain` 三个模块都有，不能只在 controller 层检查。
- QQ Bot 渠道既有主动推送也有被动窗口回复，安全边界不完全等同于普通 Web 请求。
- BSK 的 token/subprotocol 校验是独立路径，不复用普通页面登录态的所有细节。

## 相关决策

- 认证与资源授权分离。
- JWT secret 支持配置和文件两种来源。
- 外部 URL 安全放在 domain 层，确保所有工具路径都能复用。
- 校验规则与具体 HTTP 客户端分离：domain 保留规则和端口，infrastructure 承载 OkHttp 与连接钉住实现。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/auth/AuthApplicationService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/auth/JwtTokenService.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/auth/AuthenticationFilter.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/security/OutboundUrlGuard.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPackageDownloadPort.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/http/PinnedHttpFetcher.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/channel/ChannelBindingOwnershipAdapter.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AuthenticationFilterTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ConversationSessionAuthorizationServiceTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/security/OutboundUrlGuardTest.java`
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/http/OutboundUrlGuardPinnedFetchTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/channel/ChannelBindingOwnershipAdapterTest.java`
- 修改检查清单：
  - 是否只验证了身份而漏掉资源 owner？
  - 是否影响 token 刷新、登出或绝对过期？
  - 是否影响渠道、浏览器、BSK 的 owner 校验？
  - 是否新增外部 URL 能力但未过 SSRF guard？
  - 是否把敏感字段写入日志、toString 或评测 bundle？
