---
title: 配置字典
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-23
verified_commit: working-tree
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
| `cute.events` | `EventGatewayProperties` | 内部事件回调与外部 WebHook 共享密钥、时间窗、请求体上限（`max-body-bytes` 默认 256KB） |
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
| `autobots.autoagent.plan-solve-main-tool-list` | `CuteConfig.planSolveMainToolList` | PlanSolve 主 Agent 默认工具白名单，必须使用 canonical snake_case 名称（如 `agent,todo_write,task_stop,agent_list,send_message,enter_plan_mode,exit_plan_mode,ask_user_question,tool_search,tool_describe,tool_call,list_mcp_resources,list_mcp_resource_templates,read_mcp_resource,...`）；旧 PascalCase / `_tool` 名称只在入口经 `ToolNameAliases` 兼容 |
| `autobots.autoagent.web-fetch` | `WebFetchProperties` | WebFetch 智能提炼开关；`smart-extract=false` 时直接返回抓取正文，工具入参只需要 `url` |
| `autobots.autoagent.web-search` | `WebSearchProperties` | WebSearch provider 模式与凭证；精确日期筛选、图片 URL、favicon/author/publishedDate 能力由代码内 provider 能力矩阵声明，没有新增配置开关；见 `docs/reference/websearch-provider-routing-contract.md` |
| `autobots.autoagent.image-generation` | `ImageGenerationProperties` | 图片生成 OpenAI/Grok 上游；见 `docs/reference/file-and-image-tools.md` |
| `autobots.autoagent.workspace` | `AiAgentWorkspaceProperties` | workspace root、启停与 `max-list-entries` |
| `autobots.autoagent.skill` | `AiAgentSkillProperties` | Skill 加载与虚拟路径 |
| `autobots.autoagent.compaction` | `CompactionProperties` | 压缩策略开关 |
| `autobots.autoagent.run-budget` | `RunBudgetProperties` | run 级 token / 工具调用 / 墙钟预算与子 Agent 预扣（默认关闭） |
| `autobots.autoagent.run-settlement` | `RunSettlementWatchdog` / `RunHeartbeatPublisher` | 结算看门狗与运行中心跳租约 |
| `autobots.data-agent` | DataQuerySettings/Qdrant/ES/embedding | 数据查询与向量服务 |
| `memory.ltm` | `LtmProperties` | 长期记忆 provider |
| `thread.pool.executor.config` | `ThreadPoolConfigProperties` | 线程池 |
| `auth.jwt` / `auth.refresh-cookie` | JwtSecretProvider/AuthController | 认证 |
| `hotspot.*` | `HotspotProperties` | 热点业务域数据源、worker、缓存、媒体、预算和启动门禁 |

cute-tool 侧补充：`MRAG_IMAGE_INDEX_MODE` 控制 `multimodal` / `text_proxy`；`SOP_COLLECTION_NAME`、`SOP_QDRANT_ENABLE`、`QDRANT_*`、`EMBEDDING_URL` / `TEXT_EMBEDDING_*` 控制 SOP 工作台和召回。详见 `docs/reference/mrag-workspace-contract.md` 与 `docs/reference/sop-workspace-and-recall-contract.md`。

补充：`memory.ltm.enabled` 默认 `true`，`memory.ltm.provider` 默认 `none`。`provider=none` 只关闭远程 provider，不关闭内置策展 LTM；flush 与 background review 都默认启用。完整字段见 `docs/architecture/ltm-curated-memory-and-forks.md`。

### 工作区五文件工具配置（2026-12-22）

| 配置项 | 默认值 | 作用 |
|---|---|---|
| `autobots.autoagent.workspace.enabled` | `true` | 是否启用 `workspace_*` 工具 |
| `autobots.autoagent.workspace.root-template` | `{repoRoot}/cute-tool/skilloutput/{sessionId}` | 旧会话工作区根模板（无 userId 时降级用） |
| `autobots.autoagent.workspace.home-root` | `{repoRoot}/cute-tool/home-data` | 所有用户 Home 的父目录（单个用户 Home = `<home-root>/<userId>/home`），与 Python `CUTE_HOME_ROOT` 同义；prod 默认 `${CUTE_HOME_ROOT:/data/home-data}` |
| `cute.file-artifact.allowed-root` | `{repoRoot}/cute-tool/home-data` | 产物登记允许读取的根（阶段1起为 Home 父目录）；prod 默认 `${CUTE_HOME_ROOT:/data/home-data}` |
| `autobots.autoagent.workspace.max-list-entries` | `200` | `workspace_list` 单次最大条目数 |

- 旧配置 `max-read-chars`、`max-glob-results`、`max-grep-matches`、`max-write-chars`（workspace 与 skill 两处）已删除；五工具预算改由各自 `ToolContract.resultBudget` 固定声明，见 `docs/reference/workspace-browse-tool-contract.md`。
- `workspace_grep` 默认使用随应用打包的 ripgrep 14.1.1；排查时可用 JVM 系统属性 `cute.workspace.grep.engine=javascript` 强制 Java fallback、用 `cute.workspace.rg=<path>` 指定外部 rg 二进制、用 `cute.workspace.grep.timeoutMs` 覆盖默认 30 秒超时。这些不是 `application.yml` 配置项。
- `workspace_read` 读图片由模型元数据 `ai_client_model.supports_image` 门控（默认 0/false，不是配置键）；为 1 时允许原图媒体块，不缩放/压缩/重编码。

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
| `CUTE_INTERNAL_EVENT_SECRET` | 空（拒绝所有内部事件） | Python 与 Java 共享的内部 HMAC 密钥；同时用于 `/internal/events/ingest` 与 shell completion 控制面签名。Java 读 `cute.events.internal-secret` |
| `CUTE_TOOL_SHARED_SECRET` | 空（cute-tool 仅放行 loopback） | Java -> cute-tool 全局 HMAC 共享密钥，Java/Python 同名环境变量；未配时两侧均回退 `CUTE_INTERNAL_EVENT_SECRET`。Java 读 `cute.tool.shared-secret`。cute-tool 默认绑 `127.0.0.1`（`CUTE_TOOL_HOST` 覆盖），`/health` 与 GET 文件 preview/download 豁免签名 |
| `CUTE_GITHUB_WEBHOOK_SECRET` | 空（拒绝 GitHub WebHook） | GitHub WebHook 验签密钥，对应 `cute.events.github-secret` |
| `CUTE_GENERIC_WEBHOOK_SECRET` | 空（拒绝通用 WebHook） | 通用 HMAC WebHook 密钥，对应 `cute.events.generic-secret` |
| `CUTE_COMPLETION_MAX_ATTEMPTS` | `10` | Python completion Outbox 最大投递次数；401/403/409 等前置条件错误不计入，超过上限才进入 `dead` |
| `CUTE_HOME_ROOT` | `<cute-tool>/home-data` | 所有用户 Home 的父目录，单个用户 Home 为 `<CUTE_HOME_ROOT>/<ownerId>/home`（Home 文件服务阶段 1） |
| `CUTE_HOME_DB_PATH` | `<CUTE_HOME_ROOT>/.cute/home.db` | Home 索引/变更日志 SQLite（`home_file`/`home_change`/`home_replica`/`home_idempotency`），与 Home 磁盘同机 |
| `CUTE_HOME_CHANGE_RETENTION_DAYS` | `30` | `home_change` 裁剪保留期（天）；所有副本水位线越过且过保留期才裁，永不删最新一条 |
| `CUTE_RG_PATH` | PATH 上的 `rg` | Home grep 主引擎 ripgrep 二进制路径（阶段 2 子段 A）；未配且 PATH 无 `rg` 时走 Python fallback。分机部署按架构备 rg（阶段 6） |
| `SKILL_LIBRARY_ROOT` / `SKILL_DIR` | 仓库 `runtime/skills` | 系统技能根；`skills/<name>` 未命中用户 Home 时只读回退（复用 E2B skill 同步既有口径） |

`cute.events.timestamp-window-seconds`（默认 300）同时约束内部 ingest 与 completion 控制面签名的时间窗；两边密钥必须一致，否则 completion 补投会持续 401。

### 热点业务域配置（2026-12-23）

热点（AIHOT 移植）使用独立配置前缀 `hotspot.*`，绑定类为
`Cute-agent-types/src/main/java/org/wwz/ai/types/hotspot/config/HotspotProperties.java`。
本地默认值见 `application-dev.yml`，生产占位见 `application-prod.yml`。热点 worker 与 API 同进程运行，
由后台调度线程消费队列，不再提供独立 worker 进程配置。调度池由
`spring.task.scheduling.pool.size` 控制（默认 8，环境变量 `SPRING_TASK_SCHEDULING_POOL_SIZE`），
避免轮询、租约回收、缓存版本检查与定时任务在单线程上互相阻塞。

| 配置项 | 默认值 / 说明 | 作用 |
|---|---|---|
| `hotspot.datasource.url` / `username` / `password` | 独立 Hikari 连接池 | 热点库连接；不引入 PostgreSQL 或 Redis |
| `hotspot.datasource.maximum-pool-size` / `minimum-idle` | `16` / `4` | 热点连接池大小 |
| `hotspot.site-url` / `site-name` | `http://127.0.0.1:3000` / `AI热点` | 站点地址与对外名称 |
| `hotspot.embedding.model` / `dimensions` | `text-embedding-v4` / `256`（`HOTSPOT_EMBEDDING_MODEL` / `HOTSPOT_EMBEDDING_DIMENSIONS`） | 事件归组文本向量模型与输出维度；与 AIHOT 256 维 int8 契约对齐，经 cute-tool `/v1/tool/embedding/text` 透传，返回数量或维度不符按 embedding 不可用处理并降级到文字签名路径 |
| `hotspot.review-analysis` | `false` | 编辑策略开关：开启后未分析到当前修订的编辑来源资料先隐藏原文与媒体，直到该修订分析落定（对应 AIHOT `editorialPolicy().reviewAnalysis`） |
| `hotspot.x-post-is-full-text` | `true` | 对齐 AIHOT `POLICY.xPostIsFullText`：为 `true` 时 X 帖也需 `bodyMode=full` 才展示帖子媒体；为 `false` 时 X 渠道的公开帖子在摘要模式也展示其媒体 |
| `JINA_API_KEY` / `JINA_BASE_URL`（或系统属性 `jina.api.key` / `jina.base.url`） | 空字符串 / `https://r.jina.ai` | 正文直连与 RSC 提取失败后的 Jina Reader 回退；请求经 SSRF 校验与预算控制 |
| `SOCIALDATA_API_KEY`（环境变量） | 空字符串 | SocialData X 搜索采集与 X 账号改名反查所需密钥；请求经 `HotspotPaidCallPort` 走回执与预算 |
| `hotspot.ingest-token` | 空字符串 | 外部推送接口 Bearer 令牌；生产必须配置 |
| `hotspot.ingest-rate-limit-per-minute` | `10` | `/api/hotspot/ingest/items` 的单客户端每分钟请求上限 |
| `hotspot.feedback-hash-secret` | 空字符串 | 读者反馈来源/网络/邮箱 HMAC 密钥（`HOTSPOT_FEEDBACK_HASH_SECRET`）；为空时回退开发默认值，生产必须配置 |
| `hotspot.worker.poll-interval-ms` / `lease-seconds` / `batch-size` | `1000` / `120` / `10` | 队列轮询、租约与批处理 |
| `hotspot.worker.graceful-shutdown-seconds` | `30` | 应用优雅停机时后台任务等待 |
| `hotspot.worker.heartbeat-interval-ms` | `30000` | 单进程 `api/worker/scheduler` 角色心跳写入间隔 |
| `hotspot.worker.lease-recovery-interval-ms` | `15000` | 过期任务租约回收与死信收敛间隔 |
| `hotspot.recovery.interval-ms` | `600000` | `pending` 回执收敛与 `unknown` 自动放行扫描间隔 |
| `spring.task.scheduling.pool.size` | `8` | 单进程内容器调度线程数，热点后台任务共用 |
| `hotspot.cache.ttl-seconds` / `stale-seconds` / `version-poll-interval-ms` | `30` / `300` / `1000` | Caffeine fresh、stale-while-revalidate 与版本轮询 |
| `hotspot.cache.max-entries` | `20000` | 进程内缓存最大条目数 |
| `hotspot.cache.l0-enabled` / `l0-dir` | `false` / `./runtime/hotspot/l0` | 可选磁盘 L0 缓存；不是 Redis |
| `hotspot.media.cache-dir` / `ttl-days` / `max-total-bytes` / `upstream-budget-per-day` | `./runtime/hotspot/media`、`7`、4 GiB、`1000` | 媒体缓存与上游预算 |
| `hotspot.media.sign-secret` | 空字符串 | 图片代理 URL 的 HMAC 签名密钥；生产必须配置。`/api/hotspot/img-proxy` 校验读取签名，公开详情/列表/报告会把正文、封面、X 头像与媒体改写为签名代理地址；未配置时回退原始 URL |
| `hotspot.mcp-allowed-hosts` | `localhost`、`127.0.0.1` | MCP 出口允许的主机 |
| `hotspot.budget.per-minute` / `per-hour` / `per-day` | `60` / `600` / `5000` | 付费调用滚动预算；`0` 表示停用该服务 |
| `hotspot.fetch.private-hosts` | 空列表 | 显式允许访问的私网信源主机；支持精确主机和通配前缀 |
| `hotspot.fetch.proxy-url` | 空字符串 | 信源抓取可选 HTTP 代理 |
| `hotspot.fetch.connect-timeout-seconds` / `read-timeout-seconds` / `max-bytes` | `10` / `25` / `16 MiB` | 抓取连接、读取超时和响应体积上限 |
| `hotspot.startup.validate` | `false` | 启动时校验迁移表、ngram 索引、worker 配置与公开读路径 |
| `hotspot.seed.enabled` | `false`（开发配置 `application-dev.yml` 为 `true`） | 首次启动导入示范信源且不覆盖已有信源 |
| `hotspot.prerender.enabled` | `false` | 是否由后台 worker 线程执行公开页面预渲染；默认关闭 |
| `hotspot.prerender.output-dir` | `./runtime/hotspot/prerender` | 预渲染 HTML 快照输出目录；Nginx 回退到 SPA `index.html` |
| `hotspot.prerender.timeout-seconds` | `30` | 单页渲染超时 |
| `hotspot.prerender.max-dynamic-per-kind` | `100` | 每类动态页最多预渲染数量 |
| `hotspot.alert.interval-ms` | `600000` | 运维告警扫描间隔；覆盖信源失败、停更、心跳、积压和预算耗尽；NOW 级即时投递、LATER 级进入运营日报、恢复后发恢复通知 |
| `hotspot.evaluation.import-report` / `import-actor` | 空字符串 / `config:import` | 启动时导入指定 JSON 文件或目录到 SelectBench（支持 AIHOT/Java 评测报告格式），并写审计 |
| `hotspot.cleanup.cron` | `0 15 3 * * *` | 每日保留期清理 cron |
| `hotspot.notify.feishu-enabled` / `dingtalk-enabled` | `false` / `false` | 飞书、钉钉通知渠道开关；默认关闭，日志渠道始终可用。通知目标默认带 `config_ref`：`feishu`=`FEISHU_PUSH_WEBHOOK_URL`、`dingtalk`=`DINGTALK_PUSH_WEBHOOK_URL`、`feishu-reports`=`FEISHU_REPORT_WEBHOOK_URL`，启用时写入 `hotspot_notify_target` |
| `hotspot.notify.dingtalk-secret` | 空字符串 | 钉钉机器人加签密钥 |
| `hotspot.backup.enabled` | `false` | 是否启用每日备份调度 |
| `hotspot.backup.dir` | `./runtime/hotspot/backups` | 逻辑备份、媒体和预渲染清单输出目录 |
| `hotspot.backup.retention-days` | `14` | 本地备份保留天数 |
| `hotspot.backup.mysqldump-command` | `mysqldump` | 数据库逻辑备份命令 |
| `hotspot.backup.cron` | `0 30 3 * * *` | 每日备份 cron |
| `hotspot.discovery-push.index-now-enabled` | `false` | IndexNow 推送总开关，后台 `operations/push` 可覆盖 |
| `hotspot.discovery-push.index-now-key` | 空字符串 | IndexNow 32 位十六进制校验 key |
| `hotspot.discovery-push.index-now-endpoint` | `https://api.indexnow.org/indexnow` | IndexNow 提交地址 |
| `hotspot.discovery-push.baidu-push-enabled` | `false` | 百度推送总开关，后台可覆盖 |
| `hotspot.discovery-push.baidu-push-token` | 空字符串 | 百度搜索资源平台推送 token |
| `hotspot.discovery-push.baidu-endpoint` | `http://data.zz.baidu.com/urls` | 百度普通收录提交地址 |

热点独立 Hikari 连接池统一执行 `SET time_zone = '+00:00'`，事务隔离级别为
`TRANSACTION_READ_COMMITTED`，用于避免队列领取、预算行锁和回执重放之间的间隙锁竞争。

热点真实模型质量对拍 runner（测试作用域，不进入生产配置）读取以下环境变量：
`HOTSPOT_QUALITY_EVAL=true` 显式开启，`MAGPIE_API_KEY` 或 `HOTSPOT_EVAL_API_KEY` 提供密钥，
`HOTSPOT_EVAL_BASE_URL` 默认 `http://127.0.0.1:3425/v1`，`HOTSPOT_EVAL_MODEL` 默认 `group/hy`，
`HOTSPOT_EVAL_REASONING_TOKENS` 默认 `4096`，`HOTSPOT_EVAL_ONLY` 默认 `all`（可选 `selection` / `relations`），
`HOTSPOT_EVAL_OUT` 默认 `target/hotspot-eval`。
AIHOT 侧需同步设置 `LLM_REASONING_TOKENS=4096`，否则推理模型会把默认输出预算耗尽。

### run 级预算与结算心跳

| 配置项 | 默认值 | 作用 |
|---|---|---|
| `autobots.autoagent.run-budget.enabled` | `false` | 是否启用 run 级预算；关闭时只记录用量快照，不改变收尾时机 |
| `autobots.autoagent.run-budget.max-total-tokens` | `0`（不限） | 单个 run（含全部子 Agent）的 LLM token 总上限 |
| `autobots.autoagent.run-budget.max-tool-calls` | `0`（不限） | 单个 run 的工具调用次数上限 |
| `autobots.autoagent.run-budget.max-wall-seconds` | `0`（不限） | 单个 run 的墙钟上限 |
| `autobots.autoagent.run-budget.soft-ratio` | `0.8` | 达到该比例进入收尾轮 |
| `autobots.autoagent.run-budget.spawn-reservation-tokens` | `20000` | 每次派发子 Agent 预扣的 token，串行 spawn 也受同一预算约束；失败返回 `TREE_BUDGET_EXHAUSTED` |
| `autobots.autoagent.run-settlement.heartbeat-enabled` | `true` | 是否周期性给自己名下 RUNNING run 写心跳；与看门狗开关解耦 |
| `autobots.autoagent.run-settlement.heartbeat-interval-ms` | `30000` | 心跳间隔 |
| `autobots.autoagent.run-settlement.heartbeat-stale-ms` | `180000` | 心跳超过该时长才允许其他实例回收 |
| `cute.events.max-body-bytes` | `262144`（256KB） | 内部事件 / WebHook 请求体上限；验签前按 `Content-Length` 或有界读取拒绝，返回 413 |

cute-tool 侧补充：`DOCUMENT_FETCH_MAX_RESPONSE_BYTES` 优先覆盖 `WEB_FETCH_MAX_RESPONSE_BYTES`（默认 `2000000`，2MB），文档抓取 provider 先看 `Content-Length` 再流式读，超限抛 `RESPONSE_TOO_LARGE`；`SHELL_MAX_BUFFER_BYTES` 默认 `1048576`（1MB），超过后环形保留头尾并置 `buffer_truncated=true`。

Shell 会话的 `yield_time_ms` 是观察窗口，不是完成判据；`E2B_FILE_UPLOAD_*` 只影响文件传输，不改变沙箱 TTL 或暂停策略。

## 关键默认与不变量

- Spring AI 自动模型配置为 `none`，主链路模型由项目自己的 LLM 配置装配。
- Java 配置类中的虚拟线程缺省值可能为关闭，但当前 `application.yml` 部署默认开启 `autobots.execution.virtual-threads-enabled: true`；Agent 执行器以当前配置文件和 `docs/dev-ops/java21-virtual-threads.md` 为准。
- workspace root：有 userId 时为用户 Home `{repoRoot}/cute-tool/home-data/<userId>/home`（会话 cwd 存 `dialogue_session.cwd_rel`，默认 `workspace`）；无 userId 时降级 `{repoRoot}/cute-tool/skilloutput/{sessionId}`。
- `subagent-isolated-session` 必须与前端 `VITE_SUBAGENT_CHILD_SESSION` 成对。
- `background.reconcile-on-start` 单实例默认 true，重启后收敛上一进程留下的 RUNNING 孤儿；多实例/滚动发布必须覆盖为 false。
- 多实例部署时结算看门狗用心跳租约判断实例存活：`boot_id` 是实例身份，`heartbeat_at` 是存活证据；只回收本实例、历史 NULL 或心跳超过 `heartbeat-stale-ms` 的 run，不会把另一实例正在收尾的 run 误写为 `SERVER_RESTART`。
- `JdbcConnectionConfig` 的 dataAgent 连接池默认值：connectionTimeout=30s、validationTimeout=5s、idleTimeout=10m、maxLifetime=30m、keepAliveTime=5m；`keepAliveTime` 必须小于 `maxLifetime`，否则 Hikari 会禁用 keepalive 并输出告警。
- compaction 开关包含 enabled、llm-enabled、micro-enabled、session-memory-enabled、mid-run-enabled 等多个维度。
- `autobots.autoagent.web_fetch.smart-extract` 默认 `false`；WebFetch 默认不调用二次模型，`prompt` 从工具 schema 移除，结果 `content` 为页面抓取原文，且不再产生 `internalToolExtract` 账本行。生产配置可用 `WEB_FETCH_SMART_EXTRACT=true` 显式恢复模型提炼。
- `web_search` 的时间范围与图片入参不通过配置开关降级：最终是否生效由 provider 能力矩阵写入结果顶层 `timeFilter` / `imageResult`，fallback 后也必须如实标 `mode=query/unsupported`。
- `plan-solve-main-tool-list` 与子 Agent 种子统一写 canonical snake_case；新增原生工具时不得在默认配置中使用 PascalCase 或 `_tool` 后缀。
- auth secret 优先使用环境变量，refresh cookie secure 在开发环境默认 false。

## 修改检查清单

- 是否同步 dev/prod/eval 三套配置？
- 是否引入新的 `@ConfigurationProperties`？
- 是否影响默认行为或回滚开关？
- 是否把 secret 写进了配置文件？
- 是否补配置绑定测试？
