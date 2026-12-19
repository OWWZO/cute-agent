---
title: 配置字典
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-19
verified_commit: 86e17304
scope: application yml + configuration properties
source_zread:
supersedes:
superseded_by:
---

# 配置字典

## 它解决什么问题

本文列出主要配置来源、配置类前缀和最重要的配置项。字段级默认值以 `application*.yml` 和配置类为准。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-12-12
- 主要代码入口：
  - `Cute-agent-app/src/main/resources/application.yml`
  - `Cute-agent-app/src/main/resources/application-prod.yml`
  - `Cute-agent-app/src/main/resources/application-eval.yml`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/dataagent/CloudVectorConfigBindingTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/dataagent/DataQueryConfigurationMappingTest.java`
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/auth/JwtSecretProviderTest.java`

## 配置来源

- `application.yml`：默认配置，包含 Spring、management、cute、autobots、agent、auth。
- `application-dev.yml`：本地可能存在但未跟踪，不作为稳定文档证据源；配置口径以 `application.yml`、配置类和 `docs/reference/config-reference.md` 为准。
- `application-prod.yml`：生产覆盖，包含生产外部服务地址、Bsk、数据 Agent 等。
- `application-eval.yml`：评测运行配置。
- 环境变量：敏感值和部署差异，例如 `CUTE_AUTH_JWT_SECRET`。

## 顶层配置域

| 前缀 | 配置类/入口 | 作用 |
|---|---|---|
| `spring.*` | Spring Boot | Web、AI none、multipart、profile |
| `management.*` | Spring Boot Actuator | health/info/metrics/prometheus |
| `cute.file-artifact` | artifact 配置 | 本地文件模式与 allowed root |
| `cute.events` | `EventGatewayProperties` | 内部事件回调与外部 WebHook 共享密钥、时间窗 |
| `cute.opencli` | `OpenCliProperties` | OpenCLI 工具 |
| `cute.host-cli` | `HostCliProperties` | host CLI |
| `cute.code-mode` | `CodeModeProperties` | Code Mode 执行 |
| `cute.channel` | `ChannelProperties` | QQ Bot/渠道 |
| `cute.browser-relay` | `BrowserRelayProperties` | 浏览器中继 |
| `cute.agent-browser` | `AgentBrowserProperties` | 内置浏览器 |
| `cute.browser-bsk` | `BskProperties` | BSK 协议与 session 队列 |
| `autobots.http` | HTTP 客户端配置 | 连接池与限制 |
| `autobots.execution` | `AgentExecutorProperties` | 虚拟线程、并发、超时 |
| `autobots.agent` | 主 Agent 配置 | 子 Agent session 模式 |
| `autobots.agent.session-title` | `SessionTitleProperties` | 会话标题 AI 命名开关、专用模型、超时、最短输入与标题长度上限 |
| `autobots.autoagent` | Agent 运行配置 | workspace、skill、compaction、web fetch |
| `autobots.autoagent.web-fetch` | `WebFetchProperties` | WebFetch 智能提炼开关；`smart-extract=false` 时直接返回抓取正文，工具入参只需要 `url` |
| `autobots.autoagent.web-search` | `WebSearchProperties` | WebSearch provider 模式与凭证；见 `docs/reference/websearch-provider-routing-contract.md` |
| `autobots.autoagent.image-generation` | `ImageGenerationProperties` | 图片生成 OpenAI/Grok 上游；见 `docs/reference/file-and-image-tools.md` |
| `autobots.autoagent.workspace` | `AiAgentWorkspaceProperties` | workspace root 与写入边界 |
| `autobots.autoagent.skill` | `AiAgentSkillProperties` | Skill 加载与虚拟路径 |
| `autobots.autoagent.compaction` | `CompactionProperties` | 压缩策略开关 |

cute-tool 侧补充：`MRAG_IMAGE_INDEX_MODE` 控制 `multimodal` / `text_proxy`；`SOP_COLLECTION_NAME`、`SOP_QDRANT_ENABLE`、`QDRANT_*`、`EMBEDDING_URL` / `TEXT_EMBEDDING_*` 控制 SOP 工作台和召回。详见 `docs/reference/mrag-workspace-contract.md` 与 `docs/reference/sop-workspace-and-recall-contract.md`。
| `autobots.data-agent` | DataQuerySettings/Qdrant/ES/embedding | 数据查询与向量服务 |
| `memory.ltm` | `LtmProperties` | 长期记忆 provider |

补充：`memory.ltm.enabled` 默认 `true`，`memory.ltm.provider` 默认 `none`。`provider=none` 只关闭远程 provider，不关闭内置策展 LTM；flush 与 background review 都默认启用。完整字段见 `docs/architecture/ltm-curated-memory-and-forks.md`。
| `thread.pool.executor.config` | `ThreadPoolConfigProperties` | 线程池 |
| `auth.jwt` / `auth.refresh-cookie` | JwtSecretProvider/AuthController | 认证 |

### BSk 扩展窗口设置

Agent Window 的窗口/会话行为由浏览器扩展读取 `chrome.storage.local` 的 `agentWindowPreferences`，不是 Java `application.yml` 配置：

| 字段 | 默认值 | 作用 |
|---|---|---|
| `mode` | `pool` | `pool`：默认窗口 + Window 1:N Session；`per-session`：每个 Session 一个独立窗口，用于回滚旧行为 |
| `maxWindows` | `5` | 每个用户最多允许的 Agent Window 数量；超过返回 `window_limit_reached` |

扩展代码入口：`Cute-BrowserStack/BrowserSkill/apps/extension/src/lib/agent-window-preferences.ts`、`session-manager/window-manager.ts`。当前没有独立设置 UI，写入 storage 后由 `entrypoints/background.ts` 的 storage 监听即时生效。

### cute-tool E2B 同步与 Shell 环境变量

| 环境变量 | 默认值 | 作用 |
|---|---|---|
| `E2B_FILE_UPLOAD_MAX_BYTES` | `524288`（512 KiB，最小 64 KiB） | 小文件批量上传体积阈值；超过该值的单文件独立成批走流式上传 |
| `E2B_FILE_UPLOAD_CHUNK_BYTES` | `65536`（64 KiB，范围 16 KiB–4 MiB） | 大文件流式上传的本地分块大小 |
| `E2B_FILE_UPLOAD_TIMEOUT_SEC` | `300`（最小 60） | 单次上传请求超时 |
| `E2B_SYNC_MAX_FILE_BYTES` | `419430400`（400 MiB） | workspace 单文件同步上限；超大本地文件拒绝上传，超大远端文件只告警并跳过下载 |
| `E2B_WORKSPACE_DELETE_SYNC_ENABLED` | `true` | 是否在 workspace reconcile 中传播删除 |
| `E2B_SYNC_HASH_ON_MISMATCH` | `false` | 同 size + mtime 时是否额外做全量 SHA-256 复核 |
| `E2B_SANDBOX_DB_PATH` | 回退 `SQLITE_DB_PATH` 或 `autobots.db` | SQLite 账本位置；同时保存 `e2b_shell_session` / `e2b_shell_completion` |
| `CUTE_JAVA_INGEST_URL` | 空（关闭主动回调） | Python 回调 Java 的基地址，如 `http://127.0.0.1:8100`；留空时只靠 Java 30 秒低频补投 |
| `CUTE_INTERNAL_EVENT_SECRET` | 空（拒绝所有内部事件） | Python 与 Java 共享的内部事件 HMAC 密钥；Java 读 `cute.events.internal-secret` |
| `CUTE_GITHUB_WEBHOOK_SECRET` | 空（拒绝 GitHub WebHook） | GitHub WebHook 验签密钥，对应 `cute.events.github-secret` |
| `CUTE_GENERIC_WEBHOOK_SECRET` | 空（拒绝通用 WebHook） | 通用 HMAC WebHook 密钥，对应 `cute.events.generic-secret` |
| `CUTE_COMPLETION_MAX_ATTEMPTS` | `10` | Python completion Outbox 最大投递次数，超过进入 `dead` |

Shell 会话的 `yield_time_ms` 是观察窗口，不是完成判据；`E2B_FILE_UPLOAD_*` 只影响文件传输，不改变沙箱 TTL 或暂停策略。

## 关键默认与不变量

- Spring AI 自动模型配置为 `none`，主链路模型由项目自己的 LLM 配置装配。
- Java 配置类中的虚拟线程缺省值可能为关闭，但当前 `application.yml` 部署默认开启 `autobots.execution.virtual-threads-enabled: true`；Agent 执行器以当前配置文件和 `docs/dev-ops/java21-virtual-threads.md` 为准。
- workspace root 使用 `{repoRoot}/cute-tool/skilloutput/{sessionId}`。
- `subagent-isolated-session` 必须与前端 `VITE_SUBAGENT_CHILD_SESSION` 成对。
- `background.reconcile-on-start` 单实例默认 true，重启后收敛上一进程留下的 RUNNING 孤儿；多实例/滚动发布必须覆盖为 false。
- `JdbcConnectionConfig` 的 dataAgent 连接池默认值：connectionTimeout=30s、validationTimeout=5s、idleTimeout=10m、maxLifetime=30m、keepAliveTime=5m；`keepAliveTime` 必须小于 `maxLifetime`，否则 Hikari 会禁用 keepalive 并输出告警。
- compaction 开关包含 enabled、llm-enabled、micro-enabled、session-memory-enabled、mid-run-enabled 等多个维度。
- `autobots.autoagent.web_fetch.smart-extract` 默认 `false`；WebFetch 默认不调用二次模型，`prompt` 从工具 schema 移除，结果 `content` 为页面抓取原文，且不再产生 `internalToolExtract` 账本行。生产配置可用 `WEB_FETCH_SMART_EXTRACT=true` 显式恢复模型提炼。
- auth secret 优先使用环境变量，refresh cookie secure 在开发环境默认 false。

## 修改检查清单

- 是否同步 dev/prod/eval 三套配置？
- 是否引入新的 `@ConfigurationProperties`？
- 是否影响默认行为或回滚开关？
- 是否把 secret 写进了配置文件？
- 是否补配置绑定测试？
