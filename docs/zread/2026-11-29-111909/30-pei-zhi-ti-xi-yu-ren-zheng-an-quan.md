---
title: 配置体系与认证安全
type: explanation
status: archived
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: zread-import
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---
你当前位于文档目录的 **[配置体系与认证安全](./30-pei-zhi-ti-xi-yu-ren-zheng-an-quan.md)**，这是“深入理解”主线的最后一站。本文只讨论一个核心问题：这个异构多服务系统如何把配置从环境变量、Profile 和 `.env` 汇聚到运行时，又如何围绕账号、JWT、Refresh Cookie、用户上下文和会话归属建立认证安全边界；不涉及 Agent 循环、SSE 事件语义、RAG 或工具链实现细节。Sources: [application.yml](Cute-agent-app/src/main/resources/application.yml)；[docker-compose.yml](docker-compose.yml)

## 阅读假设：先识别边界，再看实现

本章从三个可验证假设展开。第一，**配置体系不是单一 Spring 配置文件**，而是由 Java Boot Profile、Python `.env`、前端 Vite 构建变量和 Compose 注入共同组成；第二，**认证中心在 Java Backend**，Python 工具服务与 Nginx 主要承担转发或内部执行边界，不独立拥有用户账号体系；第三，**认证安全不止“登录”**，还包括 Refresh Token 轮换、JWT 服务端会话复核、用户上下文绑定、会话归属检查和路径/角色边界。Sources: [Cute-agent-app/src/main/resources/application.yml](Cute-agent-app/src/main/resources/application.yml)；[docker-compose.yml](docker-compose.yml)；[cute-tool/server.py](cute-tool/server.py)

```mermaid
flowchart LR
    A[环境变量 / .env / Compose environment] --> B[Java Spring Profile]
    A --> C[Python dotenv 读取]
    A --> D[Vite loadEnv 构建注入]
    B --> E[Spring Boot 后端 8100]
    C --> F[工具服务 1601 / 1602]
    D --> G[前端静态产物]
    G --> H[Nginx 入口]
    H --> E
    H --> F
    E --> F
```

上图先给出配置汇聚方向：运行时变量先进入各服务的配置加载层，再由 Nginx 把浏览器请求分流到 Java 后端和 Python 工具服务；Java 后端在调用工具服务时使用内部地址配置。Sources: [docker/nginx.conf](docker/nginx.conf)；[docker-compose.yml](docker-compose.yml)；[ui/vite.config.ts](ui/vite.config.ts)

## 配置分层：四类配置源各管一段

Java 后端以 `application.yml` 作为基线配置，默认 Profile 是 `dev`，并显式关闭 Spring AI 默认模型自动装配，避免缺少 OpenAI API Key 时启动失败；全局通用配置还包括文件上传上限、Actuator 暴露项、文件产物根目录、HTTP 连接池和执行器容量预算。Sources: [Cute-agent-app/src/main/resources/application.yml](Cute-agent-app/src/main/resources/application.yml)；[Cute-agent-app/src/main/resources/application.yml](Cute-agent-app/src/main/resources/application.yml)

Profile 文件承担环境差异：`application-dev.yml` 偏本地开发，包含本机绝对路径、OpenCLI/BSK 开关和多个明文凭证示例；`application-prod.yml` 更强调环境变量覆盖、共享卷路径、生产安全开关和 `PUBLIC_ORIGIN`；`application-eval.yml` 明确要求只连评测库，并关闭 OpenCLI、host CLI、code mode、浏览器中继、LTM 等外围能力；`application-test.yml` 则排除数据源自动装配，用于无库测试场景。Sources: [Cute-agent-app/src/main/resources/application-dev.yml](Cute-agent-app/src/main/resources/application-dev.yml)；[Cute-agent-app/src/main/resources/application-prod.yml](Cute-agent-app/src/main/resources/application-prod.yml)；[Cute-agent-app/src/main/resources/application-eval.yml](Cute-agent-app/src/main/resources/application-eval.yml)；[Cute-agent-app/src/main/resources/application-test.yml](Cute-agent-app/src/main/resources/application-test.yml)

| 配置层 | 主要入口 | 典型内容 | 安全含义 |
|---|---|---|---|
| Java 基线 | `application.yml` | Profile、执行池、超时、认证 JWT/Refresh Cookie 默认值 | 定义认证基础参数和全局默认值 |
| Java Profile | `application-*.yml` | dev/prod/test/eval 差异、DB、外部服务地址、功能开关 | 生产应通过环境变量覆盖敏感值 |
| Python 工具服务 | `cute-tool/.env`、`util/env.py` | LLM、搜索、E2B、ES/Qdrant、服务角色 | 凭证集中但不应写入 Cookie/Token |
| 前端 | `SERVICE_BASE_URL` 等 Vite 变量 | 后端基址、工具代理基址、构建产物 | 构建期注入，不能承载服务端密钥 |
| Compose / Nginx | `docker-compose.yml`、`docker/nginx.conf` | 服务拓扑、端口、卷、反向代理与头信息 | 定义内部服务边界和公网入口 |

Sources: [Cute-agent-app/src/main/resources/application.yml](Cute-agent-app/src/main/resources/application.yml)；[cute-tool/.env_template](cute-tool/.env_template)；[ui/vite.config.ts](ui/vite.config.ts)；[docker-compose.yml](docker-compose.yml)

Java 数据源配置不是 Spring Boot 自动装配的默认路径，而是 `DataSourceConfig` 显式读取 `spring.datasource.mysql.*` 创建 `mysqlDataSource`，并在 `test` Profile 或缺少必要属性时跳过装配；这意味着切换数据库配置时，需要改 Profile 或环境变量，而不是只依赖默认 `spring.datasource.url`。Sources: [Cute-agent-app/src/main/java/org/wwz/ai/config/DataSourceConfig.java](Cute-agent-app/src/main/java/org/wwz/ai/config/DataSourceConfig.java)；[Cute-agent-app/src/main/java/org/wwz/ai/config/DataSourceConfig.java](Cute-agent-app/src/main/java/org/wwz/ai/config/DataSourceConfig.java)

Python 工具服务通过 `load_dotenv(override=True)` 加载 `.env`，每个 Uvicorn worker 通过 `create_app()` 独立创建 middleware 和 router；配置读取被收敛到 `util/env.py`，其中 `env_bool` 与 `env_bool_strict` 保留了空字符串语义差异。Sources: [cute-tool/server.py](cute-tool/server.py)；[cute-tool/server.py](cute-tool/server.py)；[cute-tool/cute_tool/util/env.py](cute-tool/cute_tool/util/env.py)

Python 侧还有两个与安全边界直接相关的配置族：服务角色由 `CUTE_TOOL_ROLE` 决定，支持 `all/api/sandbox`，`sandbox` 角色强制单 worker；沙箱后端由 `CODE_SANDBOX_BACKEND` 选择 `local` 或 `e2b`，选择 `e2b` 时必须提供 `E2B_API_KEY`。Sources: [cute-tool/cute_tool/service_role.py](cute-tool/cute_tool/service_role.py)；[cute-tool/cute_tool/tool/sandbox_backend_config.py](cute-tool/cute_tool/tool/sandbox_backend_config.py)

敏感配置管理的现实边界比较清晰：`.gitignore` 忽略 `.env`、`.env.*`、`ui/.env`、本地 dev/test YAML 和 JWT secret 文件所在目录，同时重新纳入 `application.yml`、`application-prod.yml`、`application-eval.yml` 等构建必需文件；但 `application-dev.yml` 中仍存在明文凭证示例，因此本地 dev 配置不应被复制为生产配置。Sources: [.gitignore](.gitignore)；[.gitignore](.gitignore)；[Cute-agent-app/src/main/resources/application-dev.yml](Cute-agent-app/src/main/resources/application-dev.yml)；[Cute-agent-app/src/main/resources/application-dev.yml](Cute-agent-app/src/main/resources/application-dev.yml)

## 认证主链路：登录、JWT、Refresh Cookie 与服务端会话

认证入口是 Java 后端的 `/api/auth`，公开端点包括注册、登录、刷新、登出；受保护端点包括 `logout-all`、`me` 和修改密码。`AuthController` 把访问令牌放进业务响应体，把 Refresh Token 写入名为 `cute_refresh_token` 的 HttpOnly Cookie，并根据配置设置 `secure` 与 `SameSite`。Sources: [Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/auth/AuthController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/auth/AuthController.java)；[Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/auth/AuthController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/auth/AuthController.java)；[Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/auth/AuthController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/auth/AuthController.java)

配置层面，JWT 密钥来自 `CUTE_AUTH_JWT_SECRET`，issuer 为 `cute`，访问令牌 TTL 默认 900 秒；Refresh Cookie 的 `secure` 默认来自 `CUTE_AUTH_REFRESH_COOKIE_SECURE`，默认值为 `false`，因此生产环境若要求 HTTPS-only Cookie，需要显式设置该变量。Sources: [Cute-agent-app/src/main/resources/application.yml](Cute-agent-app/src/main/resources/application.yml)

```mermaid
sequenceDiagram
    participant UI as 前端
    participant Filter as AuthenticationFilter
    participant Auth as AuthApplicationService
    participant JWT as JwtTokenService
    participant DB as 账号/会话表

    UI->>Auth: POST /api/auth/login
    Auth->>DB: 校验账号与 BCrypt 密码
    Auth->>DB: 保存 refresh_token_hash 会话
    Auth->>JWT: issue(account, sessionId)
    JWT-->>Auth: accessToken
    Auth-->>UI: accessToken + Set-Cookie refresh_token

    UI->>Filter: Bearer accessToken
    Filter->>Auth: verifyAccessToken
    Auth->>JWT: verify HMAC256 + issuer + claims
    Auth->>DB: 复核账号与会话状态
    Auth-->>Filter: AuthenticatedAccount
    Filter->>Filter: 绑定 UserRequestContext
```

上图是 principal 到业务请求的认证时序：JWT 只负责签名、签发者、声明和有效期验证，应用服务还会继续复核账号是否 active、会话是否属于该账号且未过期/未吊销。Sources: [Cute-agent-case/src/main/java/org/wwz/ai/application/auth/JwtTokenService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/auth/JwtTokenService.java)；[Cute-agent-case/src/main/java/org/wwz/ai/application/auth/AuthApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/auth/AuthApplicationService.java)

`JwtTokenService` 使用 HMAC256 签名，写入 `iss`、`sub`、`sid`、`role`、`token_type`、`iat` 和 `exp` 等声明；验证时要求 `token_type=access` 且 issuer 匹配，并拒绝缺少 userId、sessionId、role、签发时间或过期时间的令牌。Sources: [Cute-agent-case/src/main/java/org/wwz/ai/application/auth/JwtTokenService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/auth/JwtTokenService.java)；[Cute-agent-case/src/main/java/org/wwz/ai/application/auth/JwtTokenService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/auth/JwtTokenService.java)；[Cute-agent-case/src/main/java/org/wwz/ai/application/auth/JwtTokenService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/auth/JwtTokenService.java)

JWT 密钥 provider 优先使用显式配置；未配置时会在 `user.dir/data/auth.jwt.secret` 生成 32 字节 Base64URL 密钥，并尝试以 owner-only 权限写入文件；POSIX 不可用时回退到 ACL，仍不可用时启动失败。Sources: [Cute-agent-case/src/main/java/org/wwz/ai/application/auth/JwtSecretProvider.java](Cute-agent-case/src/main/java/org/wwz/ai/application/auth/JwtSecretProvider.java)；[Cute-agent-case/src/main/java/org/wwz/ai/application/auth/JwtSecretProvider.java](Cute-agent-case/src/main/java/org/wwz/ai/application/auth/JwtSecretProvider.java)；[Cute-agent-case/src/main/java/org/wwz/ai/application/auth/JwtSecretProvider.java](Cute-agent-case/src/main/java/org/wwz/ai/application/auth/JwtSecretProvider.java)

密码策略使用 BCrypt，并显式限制原始密码不能超过 72 字节，避免 BCrypt 截断行为被误用；登录时统一返回 “Invalid credentials”，不区分账号不存在与密码错误。Sources: [Cute-agent-case/src/main/java/org/wwz/ai/application/auth/PasswordPolicy.java](Cute-agent-case/src/main/java/org/wwz/ai/application/auth/PasswordPolicy.java)；[Cute-agent-case/src/main/java/org/wwz/ai/application/auth/AuthApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/auth/AuthApplicationService.java)

Refresh Token 是 32 字节安全随机数经 Base64URL 编码生成，数据库只保存 SHA-256 摘要；刷新时按摘要查找会话，轮换新旧摘要，若旧摘要已被使用则拒绝，从实现上阻止 Refresh Token 重放。Sources: [Cute-agent-case/src/main/java/org/wwz/ai/application/auth/AuthApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/auth/AuthApplicationService.java)；[Cute-agent-case/src/main/java/org/wwz/ai/application/auth/AuthApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/auth/AuthApplicationService.java)

`UserAuthSession` 定义了 365 天绝对生命周期，滑动续期不会超过绝对过期时间；域模型明确不保存原始 Refresh Token，只保存 hash、设备、IP、User-Agent、过期、最后使用时间和吊销时间。Sources: [Cute-agent-domain/src/main/java/org/wwz/ai/domain/auth/entity/UserAuthSession.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/auth/entity/UserAuthSession.java)

数据库迁移把旧 visitor 表原地转为 `user_account`，新增 `login_name`、`password_hash`、`nickname`、`role` 等列，并创建 `user_auth_session` 表；随后另一条迁移把运行态表的 `visitor_id` 统一改名为 `user_id`，使 JWT `sub` 与业务 ownership 使用同一用户标识。Sources: [db/migrations/20261005_auth_account_session.sql](db/migrations/20261005_auth_account_session.sql)；[db/migrations/20261005_user_id_ownership.sql](db/migrations/20261005_user_id_ownership.sql)

| 凭证/状态 | 存储位置 | 生命周期 | 关键安全属性 |
|---|---|---|---|
| accessToken | 前端 Zustand 内存、请求头 | 默认 900 秒 | Bearer、HMAC256、带 `sid`/`role` |
| refreshToken | HttpOnly Cookie | 滑动续期，绝对上限 365 天 | 服务端仅存 SHA-256 hash，刷新即轮换 |
| JWT secret | 环境变量或 `data/auth.jwt.secret` | 手动轮换 | 显式配置优先，自动生成时限 owner-only |
| passwordHash | `user_account.password_hash` | 修改密码时更新 | BCrypt，限制 72 字节 |
| session 状态 | `user_auth_session` | 可过期、可吊销 | 支持 logout、logout-all、改密保留当前会话 |

Sources: [Cute-agent-app/src/main/resources/application.yml](Cute-agent-app/src/main/resources/application.yml)；[Cute-agent-stores/auth.ts](ui/src/stores/auth.ts)；[Cute-agent-case/src/main/java/org/wwz/ai/application/auth/AuthApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/auth/AuthApplicationService.java)；[Cute-agent-domain/src/main/java/org/wwz/ai/domain/auth/entity/UserAuthSession.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/auth/entity/UserAuthSession.java)

## 请求过滤：谁必须登录，谁自带凭证

`AuthenticationFilter` 注册在 CORS 之后，顺序为 CORS=1、认证=2；它对所有 URL 注册，但通过 `shouldNotFilter` 自行决定是否跳过。Sources: [Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/config/BaseFilterConfig.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/config/BaseFilterConfig.java)

过滤器跳过注册、登录、刷新、登出、健康检查、公开精选会话、浏览器 Relay 握手、`/api/agent/browser/bsk-*` 前缀和 `/internal/`；代码注释明确说明 Relay 与 BSK 端点各自在 WebSocket 拦截器、Authorization 头或 `X-Adapter-Secret` 中校验凭证，因此不能套用用户登录态。Sources: [Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/auth/AuthenticationFilter.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/auth/AuthenticationFilter.java)

对需要认证的请求，过滤器从 `Authorization: Bearer <token>` 提取令牌，验证成功后把 principal 写入 request attribute，并把 userId 绑定到 `UserRequestContext`；请求结束在 `finally` 中清理或恢复前一个 userId，避免 ThreadLocal 泄漏。Sources: [Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/auth/AuthenticationFilter.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/auth/AuthenticationFilter.java)；[Cute-agent-types/src/main/java/org/wwz/ai/types/agent/user/UserRequestContext.java](Cute-agent-types/src/main/java/org/wwz/ai/types/agent/user/UserRequestContext.java)

管理端路径 `/api/v1/admin/` 需要 principal 角色为 `ADMIN`；认证失败返回 401 并带 `WWW-Authenticate: Bearer`，角色不足返回 403。Sources: [Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/auth/AuthenticationFilter.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/auth/AuthenticationFilter.java)

```mermaid
flowchart TD
    R[进入 HTTP 请求] --> P{是否白名单?}
    P -- 是 --> N[跳过用户认证]
    P -- 否 --> B[解析 Bearer Token]
    B --> V{JWT + 账号 + 会话有效?}
    V -- 否 --> U[401 WWW-Authenticate]
    V -- 是 --> A{是否 /api/v1/admin/?}
    A -- 是且非 ADMIN --> F[403]
    A -- 其他 --> C[绑定 UserRequestContext]
    C --> X[业务处理]
    X --> CLR[finally 清理/恢复 userId]
```

这个流程图强调过滤器的两个分支：白名单并不等于“无安全”，而是把凭证校验交给对应协议拦截器；非白名单则先完成用户 principal 校验，再进入业务层。Sources: [Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/auth/AuthenticationFilter.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/auth/AuthenticationFilter.java)；[Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/auth/AuthenticationFilter.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/auth/AuthenticationFilter.java)

## 前端登录态：内存令牌加 Cookie 恢复

前端把 accessToken 与 user 放在 Zustand store 中，状态只有 `initializing`、`authenticated`、`anonymous` 三种；token 不落在 localStorage，而是作为当前页面运行时状态被 axios 拦截器和 SSE 客户端读取。Sources: [ui/src/stores/auth.ts](ui/src/stores/auth.ts)

应用启动后，`App` 调用 `restoreAuthSession`；该方法先进入 initializing，再调用 `/api/auth/refresh`，成功后更新 session，必要时补拉 `/api/auth/me`，失败则清空登录态。`RequireAuth` 在 initializing 时显示加载态，非 authenticated 时带 returnUrl 跳转登录页。Sources: [ui/src/App.tsx](ui/src/App.tsx)；[ui/src/services/auth.ts](ui/src/services/auth.ts)；[ui/src/router/RequireAuth.tsx](ui/src/router/RequireAuth.tsx)

普通 HTTP 请求在 request 拦截器中注入 `X-Device-Id` 和 Bearer token；遇到 401 或业务码 401/0003 时，非认证端点会尝试一次 refresh，并把新 token 写回重试请求，重试标记避免无限刷新。Sources: [ui/src/utils/request.ts](ui/src/utils/request.ts)；[ui/src/utils/request.ts](ui/src/utils/request.ts)；[ui/src/utils/request.ts](ui/src/utils/request.ts)

SSE 不经过 axios，而是由 `querySSE` 单独维护：它在 headers 中写 Bearer token，使用 `credentials: 'include'`，并在 401 时调用同一个 `refreshAccessToken` 后重试一次；刷新失败则清空 session 并发出登录态过期事件。Sources: [ui/src/utils/querySSE.ts](ui/src/utils/querySSE.ts)；[ui/src/utils/querySSE.ts](ui/src/utils/querySSE.ts)

刷新客户端使用独立 axios 实例，`withCredentials: true`，请求 `/api/auth/refresh`；同时用 `refreshRequest` 合并并发刷新，避免多个 401 同时触发多次 refresh。Sources: [ui/src/services/authTransport.ts](ui/src/services/authTransport.ts)；[ui/src/services/authTransport.ts](ui/src/services/authTransport.ts)

## 归属授权：认证之后还要检查“能不能访问这个会话”

用户认证解决“你是谁”，会话授权解决“你能不能操作这个 session”。`ConversationSessionAuthorizationService` 对续跑和交互入口要求 userId 与 sessionId 非空、会话存在、会话类型可交互，并校验 session owner 或渠道绑定 owner。Sources: [Cute-agent-case/src/main/java/org/wwz/ai/application/agent/authorization/ConversationSessionAuthorizationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/authorization/ConversationSessionAuthorizationService.java)

只读访问入口允许 owner 读取 history/stream，包含隐藏子会话，但不会自动创建空会话；当 session 的 userId 为空时，会把 ownership 补写为当前用户；当 userId 不一致时，只有 IM 渠道绑定 owner 能放行。Sources: [Cute-agent-case/src/main/java/org/wwz/ai/application/agent/authorization/ConversationSessionAuthorizationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/authorization/ConversationSessionAuthorizationService.java)

会话类型检查采用 fail-closed 策略：只有 `CONVERSATION` 与 `SUBAGENT` 被视为可交互，未知或只读类型会被拒绝；渠道 owner 代聊时，`resolveRunUserId` 会让 run 使用会话原本的 userId，避免长期记忆串到 owner 名下。Sources: [Cute-agent-case/src/main/java/org/wwz/ai/application/agent/authorization/ConversationSessionAuthorizationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/authorization/ConversationSessionAuthorizationService.java)；[Cute-agent-case/src/main/java/org/wwz/ai/application/agent/authorization/ConversationSessionAuthorizationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/authorization/ConversationSessionAuthorizationService.java)

```mermaid
flowchart LR
    U[已认证 userId] --> S{目标 session 存在?}
    S -- 否 --> D[拒绝]
    S -- 是 --> T{类型可交互?}
    T -- 否 --> R[只读/拒绝续跑]
    T -- 是 --> O{owner 或渠道绑定 owner?}
    O -- 否 --> D
    O -- 是 --> OK[允许读取/续跑]
```

这张图把认证与授权分开：认证过滤器只建立稳定的 userId 上下文，真正的资源级访问控制发生在会话授权服务中，尤其覆盖隐藏子会话、渠道会话和续跑场景。Sources: [Cute-agent-types/src/main/java/org/wwz/ai/types/agent/user/UserRequestContext.java](Cute-agent-types/src/main/java/org/wwz/ai/types/agent/user/UserRequestContext.java)；[Cute-agent-case/src/main/java/org/wwz/ai/application/agent/authorization/ConversationSessionAuthorizationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/authorization/ConversationSessionAuthorizationService.java)

## 跨域、代理与工具服务边界

Java CORS 配置只有在提供 `visitor-cookie.allowed-origins` 时才启用 credentials，并把这些来源用于 `/**` 和 `/api/agent/browser/**`；浏览器路径额外允许 `chrome-extension://*`，但配置来源本身是 `autobots.execution.visitor-cookie.allowed-origins`。Sources: [Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/config/BaseFilterConfig.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/config/BaseFilterConfig.java)；[Cute-agent-types/src/main/java/org/wwz/ai/types/agent/config/AgentExecutorProperties.java](Cute-agent-types/src/main/java/org/wwz/ai/types/agent/config/AgentExecutorProperties.java)

`application.yml` 本地默认 allowed-origins 是 localhost:3000 与 127.0.0.1:3000，并把 visitor cookie 的 `secure` 设为 false；`application-prod.yml` 在生产 Profile 中把 `secure` 设为 true，并把 allowed-origins 改为 `${PUBLIC_ORIGIN:http://localhost:3000}`。Sources: [Cute-agent-app/src/main/resources/application.yml](Cute-agent-app/src/main/resources/application.yml)；[Cute-agent-app/src/main/resources/application-prod.yml](Cute-agent-app/src/main/resources/application-prod.yml)

Python 工具服务的 CORS 与 Java 不同：`CORSMiddleware` 直接设置 `allow_origins=["*"]`、`allow_methods=["*"]`、`allow_headers=["*"]` 和 `allow_credentials=True`，不从配置读取允许来源；因此部署时应把工具服务视为内部服务边界，由 Compose 网络和 Nginx 路径控制外部可达性。Sources: [cute-tool/server.py](cute-tool/server.py)；[docker-compose.yml](docker-compose.yml)；[docker/nginx.conf](docker/nginx.conf)

Compose 中 MySQL 要求 `MYSQL_PASSWORD` 和 `MYSQL_ROOT_PASSWORD`，Backend 要求 `ADAPTER_HOST_SECRET`，`KERNEL_API_KEY` 可空；Backend、cute-tool、cute-sandbox 共享 `cute-data` 卷，Backend 同时通过 `env_file: ./cute-tool/.env` 获取其他环境变量。Sources: [docker-compose.yml](docker-compose.yml)；[docker-compose.yml](docker-compose.yml)

Nginx 把 `/tool/` 代理到 cute-tool，把 `/web/`、`/api/`、`/data/` 代理到 cute-backend，并为 `/api/agent/browser/relay` 单独设置 WebSocket Upgrade 头；`/api/` 与 `/web/` 都透传 `X-Forwarded-*`、`X-Real-IP` 和 `X-Forwarded-Proto`，这会影响后端对来源协议和代理地址判断。Sources: [docker/nginx.conf](docker/nginx.conf)；[docker/nginx.conf](docker/nginx.conf)

前端构建时，Vite 通过 `loadEnv` 读取变量，并把 `SERVICE_BASE_URL`、`CUTE_TOOL_BASE_URL` 注入客户端代码；Dockerfile 在 UI 构建阶段把这些值作为 ARG/ENV 传入，因此它们是构建期配置，不应放置服务端秘密。Sources: [ui/vite.config.ts](ui/vite.config.ts)；[ui/vite.config.ts](ui/vite.config.ts)；[Dockerfile](Dockerfile)

`resolveServiceBaseUrl` 会在浏览器位于 localhost/127.0.0.1 且配置的后端地址也是 loopback 时，把 URL hostname 对齐到当前 host，避免 localhost 与 127.0.0.1 混用导致 Cookie 丢失。Sources: [ui/src/utils/origin.ts](ui/src/utils/origin.ts)

## 路径与外部资源安全

Python 工具侧提供统一的路径安全 seam：`safe_path_segment` 拒绝空值、`.`、`..`、隐藏路径段、非法字符和 Windows 保留名；`resolve_within_root` 要求解析后的路径仍在允许根目录内。Sources: [cute-tool/cute_tool/util/path_safety.py](cute-tool/cute_tool/util/path_safety.py)

E2B 代理配置也有显式安全语义：`get_e2b_proxy` 优先读取 `E2B_PROXY`，显式设置 `off/direct/none/false` 时返回直连，只有未设置 `E2B_PROXY` 时才回退到网页代理 `PROXY`。Sources: [cute-tool/cute_tool/tool/sandbox_backend_config.py](cute-tool/cute_tool/tool/sandbox_backend_config.py)

Java 配置文件中对 code mode 的注释明确说明“同 JVM 模式不是强沙箱”，生产 Profile 默认关闭 `cute.opencli.code-mode.enabled`，而 dev/test 默认开启；这条开关应被视为安全边界配置，而不是普通性能优化。Sources: [Cute-agent-app/src/main/resources/application-dev.yml](Cute-agent-app/src/main/resources/application-dev.yml)；[Cute-agent-app/src/main/resources/application-prod.yml](Cute-agent-app/src/main/resources/application-prod.yml)

## 上线检查清单

| 检查项 | 推荐值或动作 | 依据 |
|---|---|---|
| 认证密钥 | 设置 `CUTE_AUTH_JWT_SECRET`，或确保 `data/auth.jwt.secret` 可写且仅 owner 可读 | JwtSecretProvider |
| HTTPS Cookie | 设置 `CUTE_AUTH_REFRESH_COOKIE_SECURE=true` | `auth.refresh-cookie.secure` |
| 跨域来源 | 设置 `PUBLIC_ORIGIN`，并同步 `autobots.execution.visitor-cookie.allowed-origins` | prod Profile + CORS 配置 |
| 数据库口令 | Compose 必须提供 `MYSQL_PASSWORD` 与 `MYSQL_ROOT_PASSWORD` | docker-compose |
| 内部网关 | 设置 `ADAPTER_HOST_SECRET` | docker-compose + BSK/Relay 注释 |
| dev 凭证 | 不复制 dev YAML 中的明文密钥到生产 | application-dev.yml |
| Python .env | 不写 Cookie/Token；按模板填 API Key 与服务端地址 | `.env_template` |
| 沙箱 | `CODE_SANDBOX_BACKEND=e2b` 时提供 `E2B_API_KEY` | sandbox_backend_config |
| 工具服务暴露面 | 仅通过 Compose 内部网络/Nginx 暴露，避免公网直达 | nginx + compose |
| code mode | 生产保持关闭，除非明确接受同 JVM 边界 | application-prod.yml |

Sources: [Cute-agent-case/src/main/java/org/wwz/ai/application/auth/JwtSecretProvider.java](Cute-agent-case/src/main/java/org/wwz/ai/application/auth/JwtSecretProvider.java)；[Cute-agent-app/src/main/resources/application.yml](Cute-agent-app/src/main/resources/application.yml)；[Cute-agent-app/src/main/resources/application-prod.yml](Cute-agent-app/src/main/resources/application-prod.yml)；[docker-compose.yml](docker-compose.yml)；[cute-tool/.env_template](cute-tool/.env_template)；[cute-tool/cute_tool/tool/sandbox_backend_config.py](cute-tool/cute_tool/tool/sandbox_backend_config.py)

## 小结与阅读衔接

配置体系的核心不是“变量多”，而是**每类进程有自己的配置加载边界**：Java 用 Profile 与显式 `@Value` 装配，Python 用 `.env` 与统一 env helper，前端用 Vite 构建期注入，Compose/Nginx 负责把服务拓扑和入口边界固定下来。认证安全的核心也不是单一 JWT，而是**短期访问令牌、服务端 Refresh 会话、ThreadLocal 用户上下文、资源归属授权和多协议凭证分流**共同构成的链路。Sources: [Cute-agent-app/src/main/java/org/wwz/ai/config/DataSourceConfig.java](Cute-agent-app/src/main/java/org/wwz/ai/config/DataSourceConfig.java)；[cute-tool/cute_tool/util/env.py](cute-tool/cute_tool/util/env.py)；[ui/vite.config.ts](ui/vite.config.ts)；[Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/auth/AuthenticationFilter.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/auth/AuthenticationFilter.java)

如果需要把本章放回整体架构，建议回看 [异构多服务架构总览](./6-yi-gou-duo-fu-wu-jia-gou-zong-lan.md) 理解服务位置；如果要追认证头如何进入流式请求，继续阅读 [请求流与 SSE 事件流](./8-qing-qiu-liu-yu-sse-shi-jian-liu.md)；如果要核对 ownership 字段与迁移历史，参考 [数据库 Schema 与迁移](28-shu-ju-ku-schema-yu-qian-yi)；如果要回到分层视角，回看 [Java 后端 DDD 分层](./7-java-hou-duan-ddd-fen-ceng.md)。Sources: [db/migrations/20261005_user_id_ownership.sql](db/migrations/20261005_user_id_ownership.sql)；[ui/src/utils/querySSE.ts](ui/src/utils/querySSE.ts)