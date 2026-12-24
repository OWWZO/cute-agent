# Phase 0 Research: AIHOT 全量迁移到 Cute-agent（Java + MySQL）

**Feature**: `033-aihot-java-port`  
**Date**: 2026-12-22  
**Status**: Complete — no `NEEDS CLARIFICATION` remains.

## 1. 已核对的基线

### 1.1 参照系统 AIHOT

以 `D:\aihot\AIHOT-main` 当前源码为准，而不是只看 README：

| 项目 | 源码事实 |
|---|---|
| 运行时 | Node.js 24 + TypeScript |
| API | Fastify；`apps/api/src/main.ts` 已把网页 SSR 合并进 API 进程 |
| 常驻进程 | 当前代码实际为 `api`（API + SSR）+ `worker`；`setup` 是一次性迁移/种子进程；`db` 为 PostgreSQL 17 |
| 任务队列 | `pg-boss`，队列定义在 `packages/backend/src/jobs/queue.ts` |
| 公开读取层 | `packages/backend/src/publication/`，网页、RSS、API v1、MCP、Agent Markdown、sitemap、分享图共用 |
| 搜索 | 当前 AIHOT 用 `node:sqlite` 只读磁盘索引（`publication/search-index.ts`），不是 PostgreSQL 全文索引 |
| 缓存 | 进程内缓存 + 统一源站响应缓存 + 可选 L0 磁盘快照；跨进程失效用 PostgreSQL `LISTEN/NOTIFY`，没有 Redis |
| 数据库 | 166 个迁移文件；历史上创建约 60 张表，后续删除了 `topics`、`regroup_pending`、`stored_files` 和线上专属表 |
| 媒体 | `sharp`（libvips）+ `ffmpeg` 处理图片/动图/视频；图片代理使用 30 天签名窗口 |
| 前端 | React 19 + React Router 8 SSR；20 个公开页面路由 |

> 注意：`docs/architecture.md` 仍把 `web` 写成独立进程，但 `docs/deploy.md` 的更新记录和 `apps/api/src/main.ts` 已确认 SSR 合并进 `api`。本计划以当前代码为准。

### 1.2 目标系统 Cute-agent

以当前 `pom.xml` 和模块源码为准：

| 项目 | 当前事实 |
|---|---|
| Java | 21 |
| 后端框架 | Spring Boot 4.2.0 |
| AI 框架 | Spring AI 2.1.0（已有 OpenAI 兼容模型、MCP 客户端） |
| 持久层 | MyBatis-Plus 3.5.15 |
| 数据库 | MySQL 8.4 主库；`Cute-agent-app/src/main/resources/db/schema.sql` 为参考快照，迁移文件在 `db/migrations/` 手工执行 |
| 向量 | Qdrant Java Client 1.10.0；当前主链路以 Qdrant 为主 |
| 鉴权 | `AuthenticationFilter` + `IAuthApplicationService`；`user_account.role` 已有 `USER` / `ADMIN` |
| 出站安全 | `OutboundUrlGuard` + `PinnedHttpFetcher` |
| 前端 | React 19 + TypeScript 5.7 + Vite 6 + React Router DOM 7.6.2 + Ant Design + Tailwind CSS 4.1 + Zustand |
| 设计系统 | `docs/product/DESIGN.md` + `ui/src/global.css` 的 `--apple-*` / 语义 token |

### 1.3 最终需要移植的表

最终口径是 **46 张开源业务表 + 3 张 Java 专用表**：

- 移植：`sources`、`fetch_runs`、`articles`、`article_revisions`、`article_discoveries`、`translations`、`translation_attempts`、`quote_translations`、`english_copy`、`analyses`、`editorial_overrides`、`grouping_decisions`、`grouping_overrides`、`facts`、`fact_articles`、`stories`、`story_aliases`、`story_links`、`story_digests`、`story_signals`、`story_heat_hourly`、`hot_rankings`、`embeddings`、`publications`、`selected_ledger`、`selected_state`、`reports`、`report_revisions`、`receipts`、`receipt_attempts`、`budgets`、`job_runs`、`settings`、`audit_log`、`ingest_events`、`feedback`、`feedback_bans`、`feedback_submission_state`、`notify_targets`、`deliveries`、`delivery_leases`、`media_displays`、`media_revocations`、`selectbench_runs`、`selectbench_results`、`discovery_push_state`。
- Java 专用：`hotspot_job`（替代 `pg-boss`）、`hotspot_search_document`（替代 `pool_search` + SQLite 索引）、`hotspot_cache_version`（替代 `LISTEN/NOTIFY`）。
- 不移植：`admin_users`、`admin_sessions`（复用 Cute-agent 账号）；`topics`（改为行业包配置）；`regroup_pending`（改为任务载荷）；`stored_files`（改为磁盘文件 + 业务表引用）；`pool_search`（由 `hotspot_search_document` 替代）；`lb_*`、`monitor_*`、`fx_rates`、`service_prices`（线上专属或无开源引用）。

## 2. 技术决策

### D1. 两个运行角色，同一份 Java 产物

**Decision**: 默认启动为 `api` 角色；`--spring.profiles.active=hotspot-worker` 启动为 worker 角色。worker profile 设置 `spring.main.web-application-type=none`，不监听业务 HTTP，只运行调度器和队列消费者。开发期可通过 `hotspot.roles.single-process=true` 在同一个进程同时开启两角色。

**Rationale**:
- 读者请求永远只读数据库/缓存/快照，不触发模型调用；采集、模型、归组、报告全部在 worker 中完成。
- 与 AIHOT 的 `api` / `worker` 分离一致，避免抓取和长模型调用挤占公开读与对话 SSE 的资源。
- 同一份代码避免两套业务实现；生产拆分、开发单进程降低本地启动成本。

**Alternatives considered**:
- 拆成两个 Maven 工程：增加构建与依赖同步成本，且共享大量 domain/case 代码。
- 始终单进程：实现简单，但无法隔离重任务与公开读，生产风险高。

### D2. MySQL 8.4 作为唯一关系库

**Decision**: 所有热点表统一 `hotspot_` 前缀，使用独立 Hikari 连接池（建议 10～15 连接）。迁移文件放 `Cute-agent-app/src/main/resources/db/migrations/`，按现有仓库惯例提供幂等 SQL，并同步 `schema.sql` 快照；不引入 Flyway/Liquibase。

**PostgreSQL → MySQL 映射**:

| AIHOT / PostgreSQL | Java / MySQL |
|---|---|
| `jsonb` | `JSON`；复杂计算读回应用层 |
| `text[]` / `ANY(...)` | 关联表，或 `JSON` + 应用层过滤；常用过滤维度建索引 |
| `timestamptz` | `DATETIME(3)`，统一存 UTC |
| `bigserial` / `uuid` | `BIGINT AUTO_INCREMENT` 内部主键 + 稳定字符串 `public_id` / `article_key` |
| 部分索引 | 生成列 + 联合索引；MySQL 不支持部分索引 |
| `ON CONFLICT` | `INSERT ... ON DUPLICATE KEY UPDATE` |
| `pg_advisory_xact_lock` | 唯一键 + `SELECT ... FOR UPDATE` 行锁；必要时 `GET_LOCK` |
| `pg-boss` | `hotspot_job` + `FOR UPDATE SKIP LOCKED` |
| `LISTEN/NOTIFY` | `hotspot_cache_version` + API 进程 1 秒轮询 |
| `node:sqlite` 搜索索引 | `hotspot_search_document` + MySQL FULLTEXT ngram |

**Rationale**:
- 用户明确要求 MySQL；不新增第二个关系库。
- Cute-agent 已有 MySQL 运维、备份、迁移约定；复用现有体系。
- 独立连接池避免热点写入/抓取拖慢现有 Agent 对话主链路。

**Alternatives considered**:
- 保留 PostgreSQL 只给热点域：违背“改用 MySQL”的目标，增加一套数据库运维。
- 用 H2/内存库做生产：无法承载真实并发、FULLTEXT 和队列语义。

### D3. 自建 MySQL 任务队列

**Decision**: 新建 `hotspot_job`，状态机为 `pending → running → succeeded / failed / dead`；领取使用 `SELECT ... FOR UPDATE SKIP LOCKED`；每个任务有 `(queue, dedupe_key)` 唯一幂等键；失败按指数退避重试，超过 `max_attempts` 进入 `dead`；定时扫描 `running` 且 `locked_at` 超时的任务回收。

**Queue names**（与 AIHOT 对齐）:
- `content.analyze`、`content.extract-body`、`content.english-demand`
- `events.group`、`events.group-signal`、`events.rematch`、`events.digest`
- `sources.fetch`、`sources.fetch-x`
- `notify.selected`、`publication.republish-source`、`media.prepare`
- 运维调度：清理、备份、告警、心跳、IndexNow/百度推送

**Rationale**:
- pg-boss 依赖 PostgreSQL；MySQL 没有等价内置队列。
- `SKIP LOCKED` + 状态机可以支持多 worker 安全领取，且不新增 Redis/RabbitMQ。
- 幂等键和超时回收是“不重复付费、不永久卡死”的基础。

**Alternatives considered**:
- Redis Streams / RabbitMQ：增加部署组件，违背首版零新增基础设施的决策。
- Spring `@Async` / 内存队列：进程重启丢任务，不能跨进程恢复。
- Quartz：偏定时任务，不覆盖任意任务载荷、优先级和失败重试语义。

### D4. 付费回执、尝试与预算熔断

**Decision**: 保留 AIHOT 的两层记录：
- `hotspot_receipt`：一次逻辑付费请求，`logical_key` 唯一；由任务、输入修订、服务商、模型、提示词版本、配置哈希生成。
- `hotspot_receipt_attempt`：每次真正发出的尝试；预算按 attempt 计数，避免重试绕过预算。

调用顺序：
1. 事务内写 receipt（`pending`）和 attempt（`pending`），并占用预算窗口；
2. 调付费服务；
3. 先保存原始响应/usage/cost 到 receipt/attempt，再写业务数据；
4. 崩溃/超时导致结果不明时标记 `unknown`，不得自动重发；
5. 超过 30 分钟自动放行一次（`auto_released=true`），再次不明需管理员核对释放；
6. 同一 `logical_key` 已有成功响应时直接复用。

失败分类：`off`、`budget`、`busy`、`outage`、`unknown`、`refused`、`unusable`、`other`。

**Budget defaults**（后台可改，0 表示停用）:

| 服务 | 每分钟 | 每小时 | 每天 |
|---|---:|---:|---:|
| LLM | 30 | 300 | 1500 |
| embedding | 120 | 1200 | 5000 |
| X / Jina | 10 | 100 | 500 |

**Rationale**:
- AIHOT 的付费安全是生产级关键能力；只记录 receipt 不记录 attempt 会让重试绕过预算。
- 预算占位与 receipt 写入在同一事务中，用 `service` 行锁避免并发超限。

**Alternatives considered**:
- 只靠服务商账单告警：发现太晚，无法阻止失控循环。
- 只在内存计数：worker 重启丢失，且多实例不共享。

### D5. 归组、向量与 60 天索引

**Decision**: 用 Java 复刻 AIHOT 的纯确定性归组核心，保留：
- 256 维 int8 向量编码：`[0..3] float32 BE invQNorm + [4..N+3] signed int8`，256 维共 260 字节；
- 中英文文字签名：实体、产品家族、版本号、硬件 SKU、动作类型、基准、研究机构、arXiv/GitHub/HF 链接、推文引用、中英文 token；
- 60 天 `ActiveEditorialIndex`：每事实最多 8 条代表签名、1 个质心、最多 5 条成员向量；每 60 秒增量同步，主键回看 200、时间重叠 65 秒；
- 冲突保护单调 Union-Find（CG-UF）、故事核心锚点、后续进展挂接；
- 灰区 LLM 四分类：`SAME_OCCURRENCE / SAME_STORY / UNRELATED / ROUNDUP`，置信度门槛 0.78 / 0.82；
- 无向量服务时退回中英文稀疏签名相似度，流程不中断但记录质量降级。

**Threshold baseline**（来自 `events/graph.ts`，必须配置化并按实际模型/数据重新校准）:

| 常量 | 值 | 用途 |
|---|---:|---|
| `factAutoCos` | 0.878 | 事实自动合并 |
| `factAutoPvCos` | 0.858 | 产品/版本场景自动合并 |
| `factAutoUltraCos` | 0.905 | 超高相似度自动合并 |
| `factAutoSim` | 0.24 | 文字签名自动合并下限 |
| `artifactMinCos` | 0.60 | 产物/工件相似度 |
| `factMaxHours` | 72 | 事实候选时间窗 |
| `factSpanMaxDays` | 14 | 事实最大跨度 |
| `factGrayCos` | 0.790 | 事实灰区下限 |
| `factGraySim` | 0.20 | 事实灰区文字下限 |
| `factGrayUltraCos` | 0.850 | 事实灰区上限保护 |
| `factGrayMaxHours` | 96 | 事实灰区时间窗 |
| `diffOccFactGrayCos` | 0.886 | 不同发生但高相似时送灰区 |
| `storyAutoPvCos` | 0.772 | 故事自动挂接 |
| `storyGrayCos` | 0.754 | 故事灰区下限 |
| `storyGraySim` | 0.34 | 故事灰区文字下限 |
| `storyMaxDays` | 60 | 故事候选时间窗 |
| `signalMinCos` | 0.735 | 讨论信号最低相似度 |
| `signalAutoCos` | 0.886 | 讨论信号自动挂接 |
| `signalAutoMargin` | 0.06 | 讨论信号自动挂接领先幅度 |
| `signalLaunchBoostCos` | 0.790 | 发布期讨论信号加权 |
| `selectionMinCos` | 0.62 | 精选覆盖检查 |
| `selectionDeepBodyCos` | 0.850 | 深正文覆盖检查 |
| `independentEchoCos` | 0.810 | 独立来源回声检查 |

**Embedding default**: DashScope `text-embedding-v4`，请求 256 维；兼容 OpenAI 兼容 `/embeddings` 端点。向量只存 `vec_i8`，不存 float 数组；不迁移历史向量。

**Rationale**:
- 这是 AIHOT 最核心也最难复刻的部分；签名、硬冲突、Union-Find 和灰区仲裁共同决定归组效果。
- 只用向量相似度会误合并不同产品/日期/数字；只用文字规则会漏掉改写报道。
- 进程内索引把召回从数据库扫描变成内存计算，是 worker 性能和确定性的关键。

**Alternatives considered**:
- 全部交给 Qdrant + 向量相似度：无法保留硬冲突、文字签名和人工覆盖语义。
- 只用 LLM 判断每一对：成本和延迟不可接受。
- 每篇都全表扫描 MySQL：数据量增长后慢且难以保证确定性。

### D6. 搜索：MySQL FULLTEXT ngram 第一版

**Decision**: 新建 `hotspot_search_document`（与 `hotspot_publication` 1:1），保存 `title`、`summary`、`body_text`、`search_text`；分别建立 `FULLTEXT ... WITH PARSER ngram` 索引。查询按 `title × 3 + summary × 2 + body × 1` 加权，再按相关度/时间排序。搜索与列表隔离：信号量限制并发（4 并发 + 8 排队），超限返回 `503` + `Retry-After`。

**Rationale**:
- 用户已选择“先用 MySQL ngram，不改现有 session search”；零新服务、事务一致、Windows 本地最省事。
- AIHOT 的 SQLite 索引是为了单进程/磁盘共享；Java 版已有 MySQL，先用数据库全文索引验证效果。
- 必须保留标题优先、短中文词、实体别名扩展、撤回不可见、过载 503 等行为测试。

**Alternatives considered**:
- Lucene：更接近“独立搜索索引”，但会引入版本/分词/运维复杂度；项目当前 ES 7.6.2 传递依赖 Lucene 8.4.0，直接加 Lucene 10 会产生冲突。
- Elasticsearch：需要额外服务，当前体量不必。
- 继续用 SQLite/Node 索引：偏离 Java 重写目标，且多一个 Node 运行时依赖。

### D7. 缓存：不引入 Redis，先用 MySQL 版本表 + 进程内缓存

**Decision**:
- Caffeine 读模型缓存：fresh + stale-while-revalidate + singleflight；按 AIHOT 各读模型的实际 TTL 迁移，起步 fresh 30s / maxStale 60s。
- 公开响应缓存 Filter：只缓存匿名 GET/HEAD；预压缩 Gzip（Brotli 可用时优先）；计算 ETag，支持 `If-None-Match` → 304；重算 `Date`/`Age`/剩余 `max-age`，不延长旧内容寿命。
- 跨进程失效：`hotspot_cache_version(scope, version, updated_at)`；写事务内递增相关 scope；API 进程每 1 秒读取版本变化并清对应缓存。
- 不缓存：`/api/hotspot/admin/**`、`/api/hotspot/ingest/**`、`/api/hotspot/mcp`、`/api/hotspot/img-proxy`、`/api/hotspot/og/**`、带 Cookie/Authorization 的请求。

**Rationale**:
- AIHOT 不用 Redis；它靠进程内缓存、响应缓存、磁盘快照和 `LISTEN/NOTIFY`。
- MySQL 没有 `LISTEN/NOTIFY`；版本表 1 秒轮询只产生极轻量查询，却能把撤回/人工更正收敛到秒级，远优于纯 TTL。
- 响应缓存必须重算剩余 TTL，否则会把旧内容“续命”，这是 AIHOT 的硬规则。

**Alternatives considered**:
- 引入 Redis pub/sub：多实例扩展更顺，但违背首版零新增基础设施；等确实需要多 API 实例时再评估。
- 只用短 TTL 不轮询：实现最简单，但撤回/人工修改最长要等 TTL，且流量高时缓存命中率下降。
- 只靠 CDN：源站仍需自己的缓存与 ETag/304，且 CDN 失效不可控。

### D8. L0 磁盘快照与 DB 故障降级

**Decision**: 移植 AIHOT 的 L0 快照思路，生产默认开启、开发/测试可关闭：
- 对无查询参数的规范公开路由（首页、列表、详情、报告、RSS、sitemap、API JSON）物化静态文件；
- 文件按修订号不可变，元数据指针原子切换；
- Nginx 可通过 `X-Accel-Redirect` 零拷贝发送；
- DB 不可用时短时返回旧快照，`Cache-Control: public, max-age=15, s-maxage=15, must-revalidate`，恢复后清失效；
- MCP 始终 `no-store`，不走快照。

**Rationale**:
- 这是 AIHOT 在流量峰值和 DB 短暂故障时仍能稳定返回页面的关键工程手段。
- 与 Caffeine 互补：Caffeine 是进程内热缓存，L0 是进程重启/DB 故障时的磁盘兜底。

**Alternatives considered**:
- 只靠 Caffeine：API 重启后缓存清空，DB 故障时无法兜底。
- 直接把所有页面静态生成到 CDN：动态列表/详情更新和撤回语义难控制；L0 仍由源站按版本失效。

### D9. 媒体：Java 优先，Linux 再用 libvips/ffmpeg

**Decision**:
- 图片代理保留 AIHOT 的签名 URL：`/api/hotspot/img-proxy?u=&mode=&exp=&sig=`，HMAC-SHA256 取前 16 位十六进制，30 天窗口；
- 磁盘缓存 + 失败缓存 + 上游流量预算；撤回时返回 `410 no-store` 并清磁盘/内存副本；
- Windows 首版：JPEG/PNG 用 ImageIO 读取/缩放/编码；WebP 用 TwelveMonkeys 读取、原格式透传/缓存；AVIF 与动图后置；
- Linux 生产：检测到 `vips`/`ffmpeg` 后启用 AVIF/WebP 转码与 GIF→视频；不可用则自动降级到基础格式，不阻塞主流程；
- 分享图/OG/海报用 Java2D 渲染文字与模板，模板版本参与 ETag。

**Rationale**:
- 不引入 Node 媒体 sidecar，保持 Java 单运行时。
- Windows 上 libvips/ffmpeg 安装不稳定；先保证主流程和常见格式，Linux 再补齐高级格式。

**Alternatives considered**:
- 保留 AIHOT `sharp` 作为 sidecar：多一个 Node 服务和部署链路。
- 只支持 JPEG/PNG：WebP 在现代信源中常见，至少要能读取/透传/缓存。

### D10. MCP：无状态 Streamable HTTP 适配器

**Decision**: 在 trigger 层实现 `/api/hotspot/mcp`：
- JSON-RPC 2.0；支持 `initialize`、`tools/list`、`tools/call`、`server/discover`；
- `subscriptions/listen` 返回 HTTP 404 + JSON-RPC `-32601`（与 AIHOT 一致，服务不推送）；
- 默认工具前缀 `hotspot`：`hotspot_get_latest`、`hotspot_search`、`hotspot_get_hot_topics`、`hotspot_get_story`、`hotspot_get_daily`、`hotspot_get_weekly`、`hotspot_get_monthly`；
- 匿名只读、无状态、`Cache-Control: no-store`；Host 白名单可配置。

**Rationale**:
- AIHOT 的 MCP 面很小，但协议行为（无状态、工具名、`no-store`、订阅拒绝）是公开契约的一部分。
- 直接使用 Spring AI MCP Server Starter 会引入额外协议协商和依赖面，且不一定能逐项匹配 AIHOT 的现代协议头/错误行为。

**Alternatives considered**:
- Spring AI MCP Server Starter：开发快，但协议细节和依赖冲突风险高；后续若协议面扩大再评估。
- 只提供 REST，不提供 MCP：不满足“给 Agent 用”的完整功能。

### D11. 鉴权与路由边界

**Decision**:
- 公开路由：`/api/hotspot/**` 中除 `/api/hotspot/admin/**` 外的接口匿名只读；`/api/hotspot/ingest/items` 在控制器内校验独立 `INGEST_TOKEN`；MCP 匿名只读。
- 后台路由：`/api/hotspot/admin/**` 复用 Cute-agent JWT，且要求 `user_account.role = ADMIN`。
- `AuthenticationFilter` 调整：
  - `shouldNotFilter` 放行 `/api/hotspot/**` 中非 admin 路径（以及现有白名单）；
  - `isAdminPath` 增加 `/api/hotspot/admin/`；
  - 测试覆盖：匿名公开可读、普通用户访问后台 403、管理员访问后台通过、ingest token 不走用户登录态。
- 前端后台路由 `/workspace/hotspot/**` 使用现有 `RequireAuth` + `isAdminUser` 校验；公开 `/hotspot/**` 不依赖登录态。

**Rationale**:
- 复用现有账号体系，不建第二套 admin_users/admin_sessions。
- 公开热点站匿名只读是 AIHOT 的核心产品约束。

**Alternatives considered**:
- 复用 AIHOT 管理员密码：与 Cute-agent 现有账号体系冲突。
- 让公开接口也走登录：破坏匿名阅读体验。

### D12. 前端并入现有 SPA，SEO 用预渲染

**Decision**:
- 公开页面放入 `ui/src/pages/Hotspot/`，路由前缀 `/hotspot/**`，独立公共布局，不套工作台侧栏；
- 后台页面放入 `/workspace/hotspot/**`，复用工作台设计系统和登录态；
- 视觉严格复用 `docs/product/DESIGN.md` 的 `--apple-*` / 语义 token、AntD + Tailwind、Lucide、Motion、Zustand；
- SEO：内容变化时由 worker/发布任务触发 Playwright Java 预渲染首页、列表、详情、报告为静态 HTML，写入 L0 快照目录；预渲染失败时回退 SPA，基础 meta 仍由前端提供；
- 中文站先做；英文版保留开关和 `hotspot_english_copy` 表结构，后续开启。

**Rationale**:
- 用户已确定“并入现有前端、沿用设计系统”，不保留第二套 React Router SSR 工程。
- SPA 的 SEO 短板用预渲染补，既统一设计系统，又能给搜索引擎完整 HTML。

**Alternatives considered**:
- 保留 AIHOT `apps/web` SSR：两套前端构建、两套设计系统、登录态割裂。
- iframe 嵌入：体验和 SEO 都差，只适合临时验证。

### D13. 通知、备份与运维默认值

**Decision**:
- 飞书/钉钉适配器保留，默认关闭；目标启停写审计；
- 备份每天一次：`mysqldump` + 文件归档，本地磁盘保留 14 天；对象存储接口预留但不默认启用；
- 清理策略沿用 AIHOT：任务/抓取/回执/通知/派生缓存按保留期清理；文章与发布长期保留；
- IndexNow/百度推送默认关闭；`discovery_push_state` 保存已接受状态，避免重复提交浪费配额；
- 告警：信源大面积失败、长时间无新内容、worker 心跳异常、队列积压、预算耗尽、服务商拒绝。

**Rationale**:
- 这些是生产运维必需但不应默认对外发消息的能力；默认关闭符合 AIHOT 安全阀。
- 备份保留 14 天与用户确认一致。

**Alternatives considered**:
- 默认开启推送：容易在测试/首次部署时误发。
- 只做数据库备份：图片/快照/反馈截图等文件会丢失。

### D14. 测试与效果对拍

**Decision**:
- 纯逻辑测试（签名、阈值、Union-Find、热度、报告编排、公开规则）先移植，作为行为基线；
- MySQL 集成测试用 Testcontainers 8.4，覆盖队列、FULLTEXT、事务、预算并发；
- 对拍：本机 Docker 运行 AIHOT，双方指向同一本地 OpenAI 兼容假服务，使用同一批信源与黄金样本；
- 黄金样本由 AI 辅助初标、用户抽检；精选 100～200 条、关系 100～200 对；
- 差异逐条记录原因；允许模型随机性/时间差造成的边界差异，不允许规则性错误；
- 混沌测试：worker kill、DB 短暂不可用、模型 429/500/超时、重复投递、结果不明回执、撤回/人工覆盖、备份恢复。

**Rationale**:
- AIHOT 有约 3.85 万行测试，是行为对齐的核心资产；只靠人工目测无法保证“效果差不多”。
- 假模型服务让对拍可重复、零外部费用。

**Alternatives considered**:
- 直接调用真实付费模型对拍：成本高、结果不可重复。
- 只测接口字段不测效果：无法发现归组/精选漂移。

### D15. 依赖与构建选择

**Decision**:
- 新增依赖尽量少：Caffeine、jsoup、Rome、TwelveMonkeys ImageIO、Playwright Java、Testcontainers MySQL。
- 不新增 Lucene、Elasticsearch 客户端（已有 7.6.2 但不在热点主链路使用）、Redis 客户端、PostgreSQL 驱动、Node 运行时。
- Brotli：优先使用 JDK/现有压缩能力；如引入 Brotli4j，必须按 Windows/Linux classifier 管理原生库，并保留 Gzip 降级。

**Rationale**:
- 保持依赖面可控，避免和现有 ES 7.6.2 的 Lucene 8.4.0 传递依赖冲突。
- Windows 开发、Linux 部署要求依赖在两个平台都能工作。

**Alternatives considered**:
- 引入完整搜索引擎/Lucene：当前数据规模和用户决策不支持。
- 引入 Spring AI MCP Server Starter：协议对齐和依赖风险大于收益。

## 3. 缓存与流量模型

AIHOT 能扛住公开读流量的核心不是单个“缓存组件”，而是多层配合：

1. **读写彻底分离**：读者只读已生成结果；抓取、模型、归组、报告全在 worker 提前完成。
2. **预计算读模型**：`publications`、`stories`、`hot_rankings`、`reports` 等结果落库；公开接口不现场聚簇、不现场算热度。
3. **进程内读缓存**：Caffeine fresh + stale-while-revalidate + singleflight；相同 key 并发只查一次。
4. **公开响应缓存**：只缓存匿名 GET/HEAD；ETag/304 短路；预压缩；重算剩余 TTL；撤回/修改精确失效。
5. **L0 磁盘快照**：不可变文件 + 原子指针；DB 故障时短时 fail-open；Nginx 可零拷贝。
6. **短 TTL + 版本轮询**：MySQL `hotspot_cache_version` 让 API 进程秒级感知 worker 写入。
7. **并发隔离**：搜索信号量、公开读限流、每 origin 抓取并发上限、独立连接池。

结论：Java 版不引入 Redis 也可以达到规格性能目标；前提是预计算读模型、响应缓存、ETag/304、L0 快照和版本失效都按计划实现，而不是把压力直接打给 MySQL。

## 4. 关键不变量

1. 公开读取层只有一个：所有出口必须调用同一套 `publication` 规则，不能各自写 SQL 可见性条件。
2. 公开请求不调模型：任何模型调用只能发生在 worker/后台显式动作中。
3. 付费请求有回执：先占位、先存结果、再写业务；结果不明不自动重发。
4. 人工覆盖优先：人工归组、评分、精选、日期、撤回不得被自动重算覆盖。
5. 撤回/失去资格即移除证据：事件关联至少两条有效报道；报告引用同步清理。
6. 旧文不刷屏：发现时已发布超过 48 小时的资料按原文时间归档，不进“今天”、不推送。
7. 缓存不延长旧内容寿命：剩余 TTL 必须按绝对截止时间重算；MCP 永远 `no-store`。
8. 不保留新旧并行链路：新 `hotspot` 域独立，旧 Agent 链路不被改造成兼容层。

## 5. 未决问题

无。规格中的 Clarifications 已覆盖前端形态、数据迁移、功能范围、行为基准、站点范围、部署环境、搜索、媒体、模型、后台范围、英文版、评测方式、通知/预算/备份默认值。
