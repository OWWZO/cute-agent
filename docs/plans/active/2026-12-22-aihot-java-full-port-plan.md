---
title: AIHOT 全量功能迁移到 Cute-agent（Java + MySQL）实施计划
type: plan
status: active
owner: wwz
created: 2026-12-22
last_reviewed: 2026-12-22
verified_commit:
scope: hotspot + trigger + case + domain + infrastructure + types + ui
source_zread:
supersedes:
superseded_by:
---

# AIHOT 全量功能迁移到 Cute-agent（Java + MySQL）实施计划

## 1. 背景与目标

### 1.1 背景

`D:\aihot\AIHOT-main`（下称 AIHOT）是一个生产级行业热点网站框架：采集多类信源、判重、用模型预筛与双次评分、写作与翻译、事件聚簇、热度排名、日报/周报/月报，并通过网页、RSS、公开 API、Agent Markdown、llms.txt、MCP 对外提供内容。

当前 AIHOT 的技术栈是：

- 后端：Node.js 24 + TypeScript + Fastify + PostgreSQL 17 + pg-boss；
- 网页：React 19 + React Router 8（框架模式，服务端渲染）；
- 部署：Docker Compose，常驻进程为 `api` + `worker` + `db`（`setup` 执行完退出，`caddy` 可选）。

Cute-agent 的技术栈是：

- 后端：Java 21 + Spring Boot 3.4.3 + Spring AI 1.1.4 + MyBatis-Plus 3.5.14；
- 存储：MySQL 8.4 为主库；向量检索使用 Qdrant；已有 Elasticsearch 客户端；
- 前端：React 19 + TypeScript 5.7 + Vite 6 + Ant Design 5 + Tailwind CSS 4；
- 部署：Docker Compose，现有 `mysql`、`cute-sandbox`、`cute-tool`、`cute-backend`、`frontend` 五个服务。

### 1.2 目标

把 AIHOT 开源仓库中的**全部功能**用 Java 重写进 Cute-agent 后端，数据库改用 MySQL 8，保持：

1. **功能完整**：AIHOT 开源版的每一个用户可见能力、后台能力、公开出口和运维能力都要有对应实现。
2. **效果接近**：同一批信源、同一批模型、同一份配置下，精选结果、事件归组、热度排名、日报/周报/月报和公开接口的整体效果与 AIHOT 基本一致；允许个别边界样本存在差异，但统计指标不能明显退化。
3. **架构统一**：复用 Cute-agent 现有的鉴权、用户体系、模型配置、SSRF 防护、Qdrant、前端和部署体系，不引入第二个数据库。
4. **可长期维护**：Java 代码按 Cute-agent 的 DDD 分层组织，行为由测试和黄金样本保护，文档随代码同步。

### 1.3 非目标

以下内容只存在于 AIHOT 线上站，不在开源仓库的可用代码范围内，本次不移植：

- 模型榜（leaderboard）与 Codex 重置监控（monitor）的线上专属页面和运营工具；
- 主题页大事记等 AIHOT 专属内容；
- AIHOT 的可安装 Agent Skill 与线上运营工具；
- AIHOT 的名称、Logo、品牌素材（MIT 协议只覆盖代码，不覆盖品牌）。
- AIHOT 现有历史文章、事件、报告等数据：只迁移代码、配置和信源，上线后重新采集。

数据库迁移中残留的 `lb_*`、`monitor_*`、`fx_rates`、`service_prices` 等表，如果开源代码中没有实际读写路径，不进入本次表结构；确认有引用的按需保留。

### 1.4 成功标准（验收口径）

| 维度 | 验收标准 |
|---|---|
| 功能覆盖 | 第 15 节功能清单 100% 有实现；AIHOT 开源版 20 个页面、11 个 API 路由文件、全部后台/运维能力都有对应入口 |
| 精选效果 | 在 100～200 条标注样本上，精选判定与 AIHOT 一致率 ≥ 95%；查准率/查全率相对 AIHOT 下降不超过 0.02 |
| 归组效果 | 两两关系四分类 macro-F1 相对 AIHOT 下降不超过 0.03；同事件查准率不低于 AIHOT；人工覆盖不被自动结果覆盖 |
| 热度排名 | 同一数据快照下，Top 20 事件重合率 ≥ 90%；同一来源重复抓取不增加热度 |
| 报告效果 | 日报规则编排结果与 AIHOT 完全一致；周报/月报的条目范围一致，总述/导读由同模型同提示词生成 |
| 公开出口 | API v1 / RSS / MCP / Agent Markdown / llms.txt / sitemap / OpenAPI 字段兼容；缓存头语义一致（ETag、304、Cache-Control、no-store） |
| 页面功能 | 页面功能清单 100% 可用；桌面端和移动端关键路径通过；公开页 SEO 元数据完整 |
| 性能 | 单 `api` 实例、2 核 4G、缓存命中场景下公开读接口 p95 < 100ms；未命中 p95 < 300ms；搜索 p95 < 500ms 且过载返回 503 |
| 成本 | 付费调用全部经过回执与预算；重复任务不重复扣费；预算熔断在测试中可验证 |
| 可靠性 | worker 被杀、数据库短暂不可用、模型服务不可用时，任务可恢复、页面可降级、不会产生重复付费或永久卡死任务 |
| 文档 | 受影响的 `docs/` 文档、测试地图、功能矩阵同步更新，`scripts/check-docs.ps1` 通过 |

### 1.5 已确认决策（2026-12-22，三轮拷问）

| 决策项 | 结论 |
|---|---|
| 行为基准 | 以 AIHOT 开源仓库为准；只有确认是 bug 才修改，并在对拍记录中说明差异 |
| 站点范围 | 单站点；行业沿用 AIHOT 开源项目的 AI 行业配置；站名先叫“AI热点”（可配置） |
| 数据迁移 | 只迁移代码、配置和信源，不迁移历史文章/事件/报告，上线后重新采集 |
| 排除范围 | 线上专属的模型榜、Codex 重置监控、主题页大事记、可安装 Agent Skill；AIHOT 名称和 Logo |
| 公开站与后台 | `/hotspot/**` 公开匿名、独立公共布局；`/workspace/hotspot/**` 后台走现有登录并校验 `ADMIN` 角色 |
| 前端形态 | 并入 Cute-agent 现有前端（SPA）并沿用设计系统；内容变化时用无头浏览器预渲染静态 HTML 补 SEO |
| 语言 | 中文站先做，英文版作为可开关的增强项后置 |
| 搜索 | 第一版 MySQL FULLTEXT ngram（不修改现有 session search）；Lucene/Elasticsearch 作为后续升级路径 |
| 媒体 | Windows 测试期先支持 JPEG/PNG/WebP；AVIF/动图在 Linux 环境具备 libvips/ffmpeg 后再启用 |
| 模型与向量 | 复用 Cute-agent 现有模型配置；embedding 默认 DashScope `text-embedding-v4` 256 维；阈值按实际数据重新校准 |
| 后台第一版 | 信源管理（含试抓）、运行记录/队列、内容诊断与人工纠正、预算与模型设置 4 块；其余先接口 |
| 通知 | 飞书/钉钉适配器保留，默认关闭 |
| 预算 | 保守默认：LLM 30/分钟、300/小时、1500/天；embedding 120/分钟、1200/小时、5000/天；X/Jina 10/分钟、100/小时、500/天；后台可改 |
| 备份 | 每天一次，本地磁盘保留 14 天 |
| 评测与对拍 | AI 辅助初标 + 用户抽检；开发期本机用 Docker 并行运行 AIHOT 做逐项对拍 |
| 部署 | 开发测试在 Windows，最终部署 Linux 服务器（Docker 兼容）；单实例先跑，设计兼容多实例 |

---

## 2. 源项目基线

### 2.1 代码规模（2026-12-22 盘点）

| 部分 | 文件数 | 行数 |
|---|---:|---:|
| 后端业务代码 `packages/backend/src` | 157 | 37,468 |
| 契约/类型 `packages/contracts/src` | 18 | 2,781 |
| API 路由 `apps/api/src` | 19 | 4,228 |
| Worker 入口 `apps/worker/src` | 2 | 154 |
| 网页前端 `apps/web/app` | 127 | 15,534 |
| 行业配置与提示词 `industry` | 44 | 2,000 |
| 站点配置 `site` | 14 | 5,344 |
| 测试 `tests` | 184 | 38,540（169 个测试文件） |
| 数据库迁移 `database/migrations` | 166 | 1,414 |

数据库约 60 张表；后端按业务域分为：

- `sources/`：RSS、网页列表、JSON、X、公众号、外部推送六类信源与抓取调度；
- `content/`：入库、判重、正文抽取、清洗、Markdown、封面、视频、来源归属、修订；
- `editorial/`：预筛、双次评分、结构化、标题摘要、翻译、措辞、反幻觉；
- `events/`：签名、向量、60 天内存索引、Union-Find、灰区模型仲裁、合并、综述、时间线、关联证据、热度；
- `reports/`：日报、周报、月报；
- `publication/`：唯一公开读取层与全部公开出口；
- `providers/`：模型、向量、X、公众号、Jina、回执、预算、熔断；
- `notify/`：飞书、钉钉；
- `operations/`：告警、心跳、看门狗、备份、清理、恢复、IndexNow、百度推送、反馈；
- `admin/`：信源、内容诊断、人工纠正、SelectBench、模型、设置、运行记录；
- `jobs/`：pg-boss 队列、调度、运行记录；
- `media/`：图片代理、缓存、AVIF/WebP/GIF、分享图、海报、撤回；
- `ingest/`：外部推送接口；
- `lib/`：缓存、缓存失效、HTTP 抓取、URL、文本、关闭信号等。

### 2.2 AIHOT 的关键工程约束（必须保留）

1. **页面不调模型**：读者请求只读数据库里已有的结果；模型只在 worker 中调用。
2. **一个公开读取层**：网页、RSS、API、MCP、站点地图、分享图共用 `publication/` 的可见性、席位、证据与撤回规则。
3. **付费请求有回执**：每次付费调用先记回执和尝试记录，拿到结果先存再用；结果不明不重发。
4. **预算熔断**：按服务、按分钟/小时/天限额；服务商拒绝时暂停，之后调用成功才恢复。
5. **缓存不延长旧内容寿命**：严格按 `Cache-Control` 到期重新验证；MCP 响应 `no-store`。
6. **旧文不刷屏**：发现时已发布超过 48 小时的资料按原文时间归档，不进“今天”、不推送。
7. **来源可追溯**：每条精选链接原文；是否展示全文由信源配置决定，默认只展示摘要。
8. **人工修改不被覆盖**：人工归组、评分更正、撤回等决定必须优先于自动结果。
9. **安全阀**：采集、模型调用、推送、搜索引擎提交各自有总开关，默认关闭，测试中只连本地假服务。

---

## 3. 目标架构

### 3.1 进程与角色

采用“同一份代码、两个运行角色”的方式，与 Cute-agent 现有 Spring Boot 部署体系一致：

```text
                        ┌─────────────────────────────────────┐
  Nginx / 前端 ───────▶ │  Cute-agent API 角色（默认 profile）  │
                        │  · 原有对话 / Agent / 管理接口         │
                        │  · /api/hotspot/** 公开只读接口        │
                        │  · /api/hotspot/admin/** 后台接口      │
                        │  · /api/hotspot/ingest 外部推送        │
                        │  · /api/hotspot/mcp（可选 MCP 服务端）  │
                        │  · 缓存 / ETag / 响应缓存 / 限流        │
                        └───────────────┬─────────────────────┘
                                        │ 读写（独立连接池）
                        ┌───────────────▼─────────────────────┐
                        │  MySQL 8.4（主库）                   │
                        │  现有业务表 + hotspot_* 表 + 任务表    │
                        └───────────────▲─────────────────────┘
                                        │ 领取任务 / 写结果
                        ┌───────────────┴─────────────────────┐
                        │  Cute-agent Worker 角色              │
                        │  --spring.profiles.active=hotspot-worker
                        │  · 抓信源、正文抽取                   │
                        │  · 预筛 / 评分 / 写作 / 翻译           │
                        │  · 事件聚簇 / 热度 / 日报周报月报       │
                        │  · 告警 / 清理 / 备份                 │
                        │  · 不对外提供业务 HTTP                │
                        └─────────────────────────────────────┘

  可选外部组件：
  · Qdrant：向量召回（Cute-agent 已有；也可先用 MySQL + 进程内索引）
  · 本地磁盘：图片缓存、L0 快照（可选）、备份临时文件
  · Redis：第一阶段不引入；多 API 实例需要跨进程缓存失效时再评估
```

启动方式：

- 默认启动：`java -jar cute-agent.jar`（API 角色，承载原有全部能力 + hotspot 公开/后台接口）；
- 热点 worker：`java -jar cute-agent.jar --spring.profiles.active=hotspot-worker`（不监听业务端口，只运行调度器与队列消费者）；
- 开发期允许单进程同时开启两个角色（配置开关），但生产默认拆分，避免抓取/模型任务和对话 SSE 抢资源。

### 3.2 Cute-agent 模块落位

新增独立业务域 `hotspot`，严格按现有 DDD 分层：

| 模块 | 包路径 | 职责 |
|---|---|---|
| `Cute-agent-types` | `org.wwz.ai.types.hotspot` | 枚举、常量、错误码、队列名、配置键 |
| `Cute-agent-domain` | `org.wwz.ai.domain.hotspot` | 领域模型、精选规则、归组算法、热度规则、公开规则、回执/预算语义 |
| `Cute-agent-case` | `org.wwz.ai.application.hotspot` | 采集、分析、归组、报告、查询、后台、运维的应用编排 |
| `Cute-agent-infrastructure` | `org.wwz.ai.infrastructure.hotspot` | MyBatis-Plus DAO、信源抓取器、正文解析、模型/向量适配、队列、缓存、文件存储 |
| `Cute-agent-trigger` | `org.wwz.ai.trigger.http.hotspot` | 公开接口、后台接口、ingest 接口、MCP 服务端接口 |
| `Cute-agent-api` | `org.wwz.ai.api.hotspot` | 对外 DTO / 服务接口契约 |
| `Cute-agent-app` | `org.wwz.ai.config.hotspot` | 配置装配、worker 启动配置、数据源、线程池、缓存、迁移 |

边界要求：

- `hotspot` 不依赖 `agent runtime` 的内部类；只复用公共基础设施（鉴权、模型配置、HTTP 客户端、SSRF 守卫、Qdrant 适配器、文件存储）；
- `hotspot` 使用独立的 Hikari 数据源/连接池（建议 10～15 个连接），避免抓取与报告写入拖慢对话主链路；
- `hotspot` 使用独立线程池和独立调度器，不复用 Agent 的 heartbeat 调度器；
- 公开接口匿名只读；后台接口复用 Cute-agent 现有登录态与管理员权限；
- 所有敏感配置（模型 key、X/Jina key、ingest token、图片签名密钥）只放后端配置，前端不可见。

### 3.3 配置与行业包

AIHOT 的 `site/` 和 `industry/` 需要变成 Java 侧可配置的数据：

| AIHOT 位置 | Java 侧落位 | 说明 |
|---|---|---|
| `industry/prompts/*.md` | `classpath:hotspot/prompts/*.md` + `hotspot_setting` 覆盖 | 提示词默认随包发布，允许后台按站点覆盖 |
| `industry/taxonomy.ts` | `classpath:hotspot/taxonomy.json` + 启动加载 | 分类、标签、实体、主题、分组词表 |
| `industry/selection.ts` | `classpath:hotspot/selection.json` + `hotspot_setting` 覆盖 | 精选门槛、类别门槛、understandFloor、browseFloor |
| `industry/sources.json` | 首次启动种子导入 `hotspot_source` | 已存在的信源不覆盖 |
| `industry/wording.ts` | `hotspot_setting` 或资源文件 | 措辞规则 |
| `site/site.ts` 中的站点文案/出刊时间/分类映射 | `hotspot_setting` | 后台可改，不必改代码 |
| `site/models.ts` | 复用 Cute-agent 模型配置，增加“每步骤模型”映射 | 预筛/评分/写作/归组/翻译等步骤可单独指定模型 |

原则：**行业 KnowHow（提示词、门槛、分类、信源）不写死在 Java 代码里**，方便换行业和后台调整。

本次直接沿用 AIHOT 开源项目的 AI 行业包作为默认内容（分类、标签、主题、信源种子、提示词、门槛），站名先叫“AI热点”，不做多站点/多租户。

---

## 4. MySQL 数据库设计

### 4.1 基本约定

- 引擎 `InnoDB`，字符集 `utf8mb4`，排序规则 `utf8mb4_0900_ai_ci`（或按需 `utf8mb4_bin`）；
- 时间统一 `DATETIME(3)`，存 UTC；Java 侧用 `Instant`/`OffsetDateTime`，展示层按北京时间转换；
- 主键优先 `BIGINT AUTO_INCREMENT`；需要对外暴露的 ID 另存稳定字符串（如 `public_id`）；
- 金额/分数用 `DECIMAL` 或 `DOUBLE`，按 AIHOT 字段语义保持一致；
- 布尔用 `TINYINT(1)`；
- JSON 字段用 MySQL `JSON` 类型，MyBatis 通过 JSON TypeHandler 映射 `Map`/`List`/DTO；
- 表名统一加 `hotspot_` 前缀，避免和 Cute-agent 现有 `ai_agent_*`、`user_account` 等表冲突；
- 迁移文件放 `Cute-agent-app/src/main/resources/db/migrations/`，沿用日期前缀命名（如 `20261223_hotspot_core.sql`），同时更新 `schema.sql` 快照；
- 不做物理外键（与 Cute-agent 现有风格一致），由应用层和索引保证完整性；关键唯一约束必须建唯一索引。
- 后台权限复用 Cute-agent 的 `user_account.role`（`ADMIN` 才能访问 `/api/hotspot/admin/**`）；公开只读路由 `/api/hotspot/**` 加入 `AuthenticationFilter` 放行白名单。

### 4.2 PostgreSQL → MySQL 映射

| AIHOT / PostgreSQL | MySQL 8 方案 | 注意事项 |
|---|---|---|
| `jsonb` | `JSON` | 查询用 `JSON_EXTRACT` / `JSON_UNQUOTE`；避免在 SQL 里对 JSON 做复杂计算，尽量读回应用层 |
| `timestamptz` | `DATETIME(3)` UTC | 统一在 DAO 层转换，测试断言必须固定时区 |
| `text[]` / `ANY($1::text[])` | 关联表，或 `JSON` + `JSON_CONTAINS` | 常用过滤维度（标签、分类）用关联表并建索引 |
| `ON CONFLICT ... DO UPDATE` | `INSERT ... ON DUPLICATE KEY UPDATE` | 注意 `VALUES()` 写法在 MySQL 8.0.20+ 的替代语法 |
| `pg_advisory_xact_lock` | `SELECT ... FOR UPDATE` 行锁 / `GET_LOCK` | 优先用唯一键 + 行锁，避免会话级锁泄漏 |
| 部分索引（`WHERE ...`） | 生成列 + 索引，或联合索引 | MySQL 不支持部分索引 |
| 表达式索引 | MySQL 8 函数索引 | 或落成生成列 |
| `CREATE INDEX CONCURRENTLY` | `ALGORITHM=INPLACE, LOCK=NONE` 在线 DDL | 大表加索引放到低峰，迁移脚本拆小 |
| `pg-boss` | 自建 `hotspot_job` 队列 + `FOR UPDATE SKIP LOCKED` | 见第 5 节 |
| `LISTEN/NOTIFY` | 短 TTL + 版本号表；多实例再上 Redis pub/sub | 见第 8 节 |
| `node:sqlite` 搜索索引 | MySQL FULLTEXT（ngram）或 Lucene / Elasticsearch | 见 7.8 |
| `real[]` 向量 | `VARBINARY`（int8 编码，260 字节）或 Qdrant | 见 7.4 |

### 4.3 表清单（约 45 张，按域分组）

> 表名统一 `hotspot_` 前缀；括号内是 AIHOT 对应表名。

**信源与抓取**

- `hotspot_source`（sources）：信源配置、分级、类别、参与模式、抓取间隔、游标、健康状态、下次抓取时间；
- `hotspot_fetch_run`（fetch_runs）：每次抓取的开始/结束、状态、发现数、新增数、错误；
- `hotspot_source_cursor`（可并入 source）：X 抓取水位、首次导入时间等。

**内容**

- `hotspot_article`（articles）：资料主表（身份键、来源、标题、摘要、正文状态、发布时间、发现时间、原始 JSON、修订号）；
- `hotspot_article_revision`（article_revisions）：资料修订历史；
- `hotspot_article_discovery`（article_discoveries）：发现记录与回灌来源；
- `hotspot_translation`（translations）：翻译结果；
- `hotspot_translation_attempt`（translation_attempts）：翻译尝试；
- `hotspot_english_copy`（english_copy）：英文版文案；
- `hotspot_quote_translation`（quote_translations）：引用翻译；
- `hotspot_stored_file`（stored_files）：本地/外部文件元数据。

**分析与编辑**

- `hotspot_analysis`（analyses）：每次分析的输入修订、模型、提示词版本、结构化输出、分数、成本；
- `hotspot_editorial_override`（editorial_overrides）：人工评分/精选更正；
- `hotspot_grouping_decision`（grouping_decisions）：归组决策记录；
- `hotspot_grouping_override`（grouping_overrides）：人工归组决定；
- `hotspot_regroup_pending`（regroup_pending）：待重新归组队列。

**事件与热度**

- `hotspot_fact`（facts）：事实（同一次发生）；
- `hotspot_fact_article`（fact_articles）：事实与报道的成员关系、证据角色；
- `hotspot_story`（stories）：事件（故事）；
- `hotspot_story_alias`（story_aliases）：事件别名；
- `hotspot_story_link`（story_links）：事件之间的进展/关联关系；
- `hotspot_story_signal`（story_signals）：讨论帖热度证据；
- `hotspot_story_digest`（story_digests）：事件综述；
- `hotspot_story_heat_hourly`（story_heat_hourly）：小时级热度快照；
- `hotspot_hot_ranking`（hot_rankings）：热度榜快照；
- `hotspot_embedding`（embeddings）：向量（text_hash、model、vec_i8、dims）；
- `hotspot_topic`（topics）：主题（公司、方向、内容形态）。

**发布与报告**

- `hotspot_publication`（publications）：发布读模型（可见性、精选、席位、分类、标签、发布时间、事实归属）；
- `hotspot_selected_ledger`（selected_ledger）：精选席位占用账本；
- `hotspot_selected_state`（selected_state）：精选状态；
- `hotspot_report`（reports）：日报/周报/月报；
- `hotspot_report_revision`（report_revisions）：报告修订历史。

**成本与运行**

- `hotspot_receipt`（receipts）：付费请求回执；
- `hotspot_receipt_attempt`（receipt_attempts）：每次尝试；
- `hotspot_budget`（budgets）：按服务的预算窗口；
- `hotspot_job`（自建，替代 pg-boss 队列）；
- `hotspot_job_run`（job_runs）：任务运行记录；
- `hotspot_settings`（settings）：后台配置；
- `hotspot_audit_log`（audit_log）：后台审计；
- `hotspot_ingest_event`（ingest_events）：外部推送事件；
- `hotspot_feedback`（feedback）、`hotspot_feedback_ban`（feedback_bans）、`hotspot_feedback_submission_state`（feedback_submission_state）。

**通知与媒体**

- `hotspot_notify_target`（notify_targets）、`hotspot_delivery`（deliveries）、`hotspot_delivery_lease`（delivery_leases）；
- `hotspot_media_display`（media_displays）、`hotspot_media_revocation`（media_revocations）。

**评测**

- `hotspot_selectbench_run`（selectbench_runs）、`hotspot_selectbench_result`（selectbench_results）。

**不移植**：`admin_users`、`admin_sessions`（复用 Cute-agent 登录态）；`lb_*`、`monitor_*`、`fx_rates`、`service_prices`、`pool_search`、`discovery_push_state`（确认无引用后不建）。

### 4.4 索引与容量

- 每张表按查询模式建联合索引；重点：
  - `hotspot_publication`：`(visibility, eligible, selected, visible_after, timeline_at)`、`(story_id)`、`(source_id, published_at)`；
  - `hotspot_article`：`(identity_key)` 唯一、`(source_id, published_at)`、`(body_status, updated_at)`；
  - `hotspot_embedding`：`(kind, model, text_hash)`、`(ref_id, model)`；
  - `hotspot_job`：`(queue, status, priority, run_at)`、`(status, locked_at)`；
  - `hotspot_receipt`：`(request_key)` 唯一、`(service, created_at)`；
  - `hotspot_story_link`：`(from_story_id)`、`(to_story_id)`。
- 保留策略照搬 AIHOT：抓取记录、任务记录、通知投递、回执等按天数清理；文章与发布长期保留；定期 `OPTIMIZE` 不做，靠合理索引和分区/归档控制体积。
- 分页上限照搬（列表最多 50 页 × 40 条；搜索最多 6 个词；API 默认/最大 limit 按 AIHOT 契约）。

---

## 5. 任务队列（MySQL 替代 pg-boss）

### 5.1 队列定义

沿用 AIHOT 的队列划分（`packages/backend/src/jobs/queue.ts`）：

- `content.analyze`、`content.extract-body`、`content.english-demand`
- `events.group`、`events.group-signal`、`events.rematch`、`events.digest`
- `sources.fetch`、`sources.fetch-x`
- `notify.selected`、`publication.republish-source`、`media.prepare`
- 运维类：清理、备份、告警、心跳等由调度器直接触发或走队列。

每个队列声明：最大重试次数、重试延迟/退避、过期时间、保留时间、优先级、并发度。

### 5.2 表结构（草案）

```sql
CREATE TABLE hotspot_job (
  id            BIGINT       NOT NULL AUTO_INCREMENT,
  queue         VARCHAR(64)  NOT NULL,
  dedupe_key    VARCHAR(191) NULL,
  payload       JSON         NOT NULL,
  status        VARCHAR(16)  NOT NULL DEFAULT 'pending', -- pending/running/succeeded/failed/dead
  priority      INT          NOT NULL DEFAULT 0,
  run_at        DATETIME(3)  NOT NULL,
  attempts      INT          NOT NULL DEFAULT 0,
  max_attempts  INT          NOT NULL DEFAULT 4,
  locked_by     VARCHAR(128) NULL,
  locked_at     DATETIME(3)  NULL,
  last_error    TEXT         NULL,
  created_at    DATETIME(3)  NOT NULL,
  updated_at    DATETIME(3)  NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_dedupe (queue, dedupe_key),
  KEY idx_claim (status, queue, priority, run_at),
  KEY idx_lock (status, locked_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

领取任务（多 worker 安全）：

```sql
SELECT id FROM hotspot_job
WHERE status = 'pending' AND queue = ? AND run_at <= NOW(3)
ORDER BY priority DESC, run_at ASC, id ASC
LIMIT ?
FOR UPDATE SKIP LOCKED;
```

随后在同一事务里 `UPDATE ... SET status='running', locked_by=?, locked_at=NOW(3), attempts=attempts+1`。

### 5.3 可靠性语义

- **幂等**：每个任务有稳定 `dedupe_key`（例如 `articleId + attemptTag`、`sourceId + window`）；业务写入用唯一键/条件更新保证重复执行不产生重复数据；
- **重试**：失败后按 `retryDelay × 2^(attempts-1)` 设置 `run_at`；达到 `max_attempts` 进入 `dead`，后台可见、可人工重放；
- **超时回收**：定时扫描 `status='running' AND locked_at < NOW - expire` 的任务，重置为 `pending`（超过最大次数转 `dead`）；
- **优先级**：实时任务 > 讨论帖信号 > 历史回填（对应 AIHOT 的 `0 / -1 / -2`）；
- **优雅停机**：worker 收到 SIGTERM 后停止领取新任务，等待进行中的付费调用完成（最长 470 秒，与 AIHOT 对齐），再释放未完成任务；
- **回执恢复**：失败任务保留关联回执 ID；管理员释放“结果不明”的回执后，把对应任务重新入队（对应 AIHOT `retryBlockedJobs`）；
- **可见性**：后台“运行”页可看队列积压、失败任务、最近 24 小时错误、手动重试/放弃。

### 5.4 调度器

- 使用 Spring `TaskScheduler` + 独立线程池（例如 4 线程）；
- 每个调度项：计算下一次运行时间（持久化到 `hotspot_settings` 或内存 + 启动补齐），到点入队；
- 错过的时间点启动后补齐（对应 AIHOT 的 catch-up 逻辑）；
- 抓信源频率按信源产出自适应调整，规则照搬 AIHOT。

---

## 6. 付费回执与预算熔断

### 6.1 回执流程（照搬 `providers/receipts.ts` 语义）

1. 生成稳定 `request_key`：由任务、输入修订、服务商、模型、提示词版本、配置哈希组成；
2. 调付费接口前，在一个事务里写入 `hotspot_receipt`（占位）和 `hotspot_receipt_attempt`（第 N 次尝试）；
3. 拿到原始响应后，**先存回执响应，再写业务数据**；
4. 进程崩溃/超时导致结果不明时，标记 `unknown`，调用方不得重发；
5. 运维任务 30 分钟后自动放行一次（`auto_released`），再次不明则等待管理员核对；
6. 复用规则：同一 `request_key` 已有成功响应时直接复用，不重新付费；失败但可重试的按失败类型决定。

### 6.2 失败分类

与 AIHOT 一致：`off`（开关关闭/未配置）、`budget`（预算耗尽）、`busy`（同请求进行中）、`outage`（服务商暂时不可用/限流）、`unknown`（可能已计费）、`refused`（服务商明确拒绝）、`unusable`（响应不可用）、`other`。

### 6.3 预算

- `hotspot_budget`：`service` 唯一键 + `per_minute` / `per_hour` / `per_day`（0 表示停用）；
- 检查与占位在同一事务内完成，按 `service` 加行锁（`SELECT ... FOR UPDATE`），并发 worker 不会超预算；
- 服务商明确拒绝调用时写暂停状态（`hotspot_settings`），只有拒绝之后发出的请求成功才解除；
- 后台可查看每个服务当前窗口用量、暂停原因、手动调整限额。

---

## 7. 领域模块设计

### 7.1 信源（sources）

六类信源全部实现：

1. **RSS**：解析 RSS/Atom、条件请求（ETag/Last-Modified）、时区处理；
2. **网页列表**：列表页解析、分页、日期规则、详情页补全；
3. **JSON 接口**：字段路径配置、外部 ID 复用；
4. **X**：SocialData 搜索/账号、分片、水位、讨论帖信号（付费走回执/预算）；
5. **公众号**：外部采集工具推送（走 ingest 或专用接口）；
6. **外部推送**：`POST /api/hotspot/ingest/items`（token + 限流）。

共同能力：

- 分级（T1 / T1_5 / T2 / EXCLUDE_MP）、类别门槛（ecosystem / leaderboard）；
- 首次回填月数、固定 `publishedAfter`、旧文不刷屏（48 小时）、发现时日期判定；
- 抓取失败不推进游标、连续失败健康度、按产出调整抓取间隔；
- SSRF 防护：复用 `OutboundUrlGuard` + `PinnedHttpFetcher`；支持代理、私网信源白名单（对应 `PRIVATE_FEED_HOSTS`）；
- 同源并发限制（worker 对单 origin 最多 4 个请求）。

### 7.2 内容（content）

- 身份键：URL 规范化（含别名、片段保留策略）、外部 ID、标题+来源兜底；
- 判重：同身份只保留一条；重复发现只更新修订；
- 正文抽取：Readability 等价实现（jsoup + 可读性算法），失败时按 AIHOT 的 Jina/搜索回退链；
- 清洗与 Markdown 转换（对应 sanitize/markdown）；
- 封面图、视频/动图处理、来源归属（provenance）；
- 修订记录：每次正文/标题变化写 `hotspot_article_revision`，分析绑定输入修订，过期分析不覆盖新结果。

### 7.3 精选与写作（editorial）

- 提示词全部来自资源/设置：prefilter、selection-score、understand、summarize、structure、translate、wording、safety 等；
- 步骤：
  1. 预筛：只有 BLOCK 才停止；原帖无正文的 BLOCK 视为 UNKNOWN；
  2. 评分：第一次评分落在阈值 ±12 的临界带时，独立第二次评分；两次平均分 ≥ 信源门槛入选；
  3. 结构化与写作：分类、标签、实体、事实抽取；中文标题、答案先行摘要、推荐理由；外文翻译；
  4. 措辞检查：命中禁用词时只改措辞，重跑一次；
  5. 反幻觉：标题/摘要不得出现原文没有的公司/产品；结构校验失败按 AIHOT 策略重试或降级；
- 每步模型可单独配置（`hotspot_setting` 或复用 Cute-agent 模型配置），未配置时用默认模型；
- 所有模型调用经过回执与预算；
- 阈值与提示词版本写入 `hotspot_analysis`，便于回溯与评测。

### 7.4 事件归组与热度（events）

这是最核心、最需要行为对齐的部分。

**输入特征**

- 向量：调用任意 OpenAI 兼容 `/embeddings`（默认可用 DashScope `text-embedding-v4`，请求 256 维；或 OpenAI `text-embedding-3-small` 指定维度）；向量按 AIHOT 方式量化为 int8（4 字节 `invQNorm` + N 字节 int8），存 `hotspot_embedding.vec_i8`；
- 文字签名：从标题、中文标题、摘要、正文开头、URL、来源、结构化事实中提取实体、产品家族、版本号、硬件 SKU、动作类型、基准、研究机构、arXiv/GitHub/HF 链接、推文引用、中英文 token；
- 行业分组词表（`GROUPING_PACK`）：实体正则、产品家族、别名、歧义家族、host surface、benchmark、研究机构、滚动 URL 前缀；
- 无向量服务时：退回三通道稀疏相似度（中英文词 + 核心词 + IDF），功能可用但召回下降，需在文档中明确。

**索引**

- `ActiveEditorialIndex`：进程内保存最近 60 天的事实/故事（每事实最多 8 条代表签名、1 个质心、最多 5 条成员向量），约 6 MiB；
- `SignalWaitingRing`：48 小时讨论帖等待环，约 4 MiB；
- 启动时全量加载，之后每 60 秒增量同步（主键回看 + 时间重叠 + 变更日志），保证乱序提交不丢；
- 可选：把候选召回放到 Qdrant，但签名、硬冲突、Union-Find、灰区仲裁仍需在 Java 中实现，保持决策逻辑一致。

**判断流程**

1. 召回候选（向量余弦 + 文字相似度）；
2. 硬冲突检查（不同实体/产品/日期/数字等直接拒绝合并）；
3. 高于自动阈值（如 fact 0.878、story 0.772、signal 0.886）自动合并；
4. 灰区（如 fact 0.79～0.878）调用聊天模型，用 `group-gray` 提示词输出 `SAME_OCCURRENCE / SAME_STORY / UNRELATED / ROUNDUP` + 置信度；
5. 低于灰区不合并，创建新事实；
6. 确定性 Union-Find（冲突保护、单调合并）维护事实成员；故事核心锚点选择代表；后续进展挂到同一故事；讨论帖信号挂到事件增加热度；
7. 人工决定（`hotspot_grouping_override`）优先，重新分析/重跑不得覆盖；
8. 撤回/失去公开资格的文章从证据链移除；关联关系至少需要两篇有效报道支撑；
9. 所有阈值放配置，不写死在代码；换 embedding 模型/维度/行业数据必须用标注样本重新校准（`relation-gold` + 评测脚本）。

**热度**

- 48 小时窗口，按来源时间（不是抓取时间）计入；
- 每个独立参与来源只计一次（重复抓取不加热度）；
- 24 小时半衰期；
- 趋势（up/down/flat/new/unknown）与徽章（surge/new/rising）；
- 每小时/按需生成快照写入 `hotspot_hot_ranking`，公开层读取时再次校验可见性。

### 7.5 报告（reports）

- 时区：北京时间自然日/ISO 周/自然月；
- 日报：规则编排（一件事一条；已报过的事只有新进展才跟进），不调模型；
- 周报/月报：从日报汇编，模型只写总述和栏目导读；
- 错过的时间点启动后补齐；重新生成产生修订并保留旧版；
- 周期内日报齐全且原始条目全部为空时自动跳过；
- 报告生成后写分享图/封面（可后置）。

### 7.6 公开读取层（publication）

严格保持“一个读取层”：

- 可见性、精选、席位（机器出口每条新闻只出一条）、证据条件、撤回、发布时间；
- 事件、事实、报道、时间线、后续进展、代表条目、来源名；
- 英文版、引用翻译、来源全文许可（`site_fulltext` / `syndicate_fulltext`）；
- 所有出口（网页、API v1、RSS、MCP、Agent Markdown、llms.txt、sitemap、OG 图）都从这里读，不各自写 SQL 条件。

### 7.7 公开出口

- `/api/hotspot/v1/**`：公开 API，兼容 AIHOT `/api/v1/` 的字段和分页/ETag 语义；
- `/api/hotspot/feed*.xml`：精选、全文、全部、日报、周报、月报、分类、英文版；
- `/api/hotspot/agent` 与 `/api/hotspot/agent/**`：Agent Markdown 入口；
- `/llms.txt`、`/sitemap.xml`、`/robots.txt`（按站点配置生成）；
- `/openapi-v1.json`：OpenAPI 文档；
- `/api/hotspot/mcp`：MCP 服务端（latest、search、hot、story、daily、weekly、monthly 等工具；HTTP 响应 `no-store`）；
- OG/分享图接口；
- 站点 API（导航、首页、列表、搜索等，按 AIHOT `/api/site/` 契约）。

### 7.8 搜索

**已定方案（2026-12-22）：第一版使用 MySQL FULLTEXT + ngram**，复用 Cute-agent 现有 session search 的做法（`FULLTEXT KEY ... WITH PARSER ngram` + `MATCH ... AGAINST`），不改动现有 session search。理由：零新依赖、Windows 测试最省事、事务一致；Lucene/Elasticsearch 仅作为后续升级路径（当数据量、排序、高亮或分词效果不达标时再评估）。

实现要求：

- 字段权重在 SQL 里加权近似“标题 > 摘要 > 正文”（例如 `MATCH(title)*3 + MATCH(summary)*2 + MATCH(body)`），再按时间/相关度排序；
- 实体别名在应用层扩展查询词（公司主题别名等）；
- 搜索与列表分开限流：搜索并发上限（如 4 并发 + 8 排队），超限返回 503 + `Retry-After`；
- 搜索只覆盖公开列表内容；撤回/未发布不出现；
- 保留 AIHOT 的搜索语义测试（标题优先、正文其次、短中文词、实体别名、分页边界）。

### 7.9 媒体

- 图片代理：签名 URL（含过期时间与窗口对齐）、磁盘缓存、按 `Accept` 输出 AVIF/WebP/原格式、失败缓存 6 小时、撤回清除缓存；
- 上游流量预算：每分钟 MB / 每天 GB；
- 分享图/OG 图/海报：文字渲染 + 模板版本 + ETag；
- 实现选择：
  - **已定：主体纯 Java**（TwelveMonkeys + imageio），需要高级转码时调用本机 `libvips`/`ffmpeg` CLI，不引入 Node 媒体服务；
  - **Windows 测试期第一版先支持 JPEG/PNG/WebP**；AVIF 和动图在 Linux 环境具备 libvips/ffmpeg 后再启用，不影响主流程；
- 公开图片接口设置长缓存（签名 URL 30 天窗口）；Nginx 可配置 `X-Accel-Redirect` 零拷贝。

### 7.10 通知与运维

- 飞书/钉钉：内容推送（精选/报告）、告警、反馈转发；目的地表、启用/停用审计、投递重试与租约；
- 飞书/钉钉适配器保留，**默认关闭**，由运营者配置 Webhook/开关后启用；
- 告警：信源大面积失败、静默、worker 心跳、队列积压、预算耗尽、服务商拒绝；
- 备份：数据库 dump + 文件包，**每天一次、本地磁盘保留 14 天**；对象存储上传接口预留，后续再接；
- 清理：按保留期清理抓取记录、任务、回执、通知、临时文件；
- 看门狗/心跳：worker 心跳、任务卡死检测、启动对账；
- IndexNow / 百度推送：开关默认关闭；
- 反馈：提交、截图、后台查看、封禁、状态；
- 恢复：结果不明回执自动放行一次、管理员释放、任务重新入队。

### 7.11 后台与评测

**第一版后台页面只做 4 块**（其余能力先提供 HTTP 接口/脚本）：

1. 信源管理（含试抓、健康度、抓取记录）；
2. 运行记录与队列（积压、失败任务、手动重试）；
3. 内容诊断与人工纠正（分析步骤、评分、归组、日期、撤回）；
4. 预算与模型设置（窗口用量、暂停状态、每步模型）。

完整能力清单（后续页面补齐）：

- 信源管理：新建/编辑/暂停/删除、试抓、健康度、抓取记录；
- 内容诊断：每篇文章的分析步骤、模型、分数、失败原因、原始响应；
- 人工更正：评分/精选/归组/日期/撤回；
- SelectBench：标注样本、运行评测、指标对比；
- 每步模型配置：预筛、评分、理解、摘要、措辞、结构、归组、综述、报告、翻译；
- 预算与运行：各服务窗口用量、暂停状态、队列积压、失败任务、手动重试；
- 审计日志：谁在什么时候改了什么。

---

## 8. 读路径、缓存与性能设计

### 8.1 分层

```text
浏览器/CDN ── Cache-Control / ETag / immutable 静态资源
   │
Nginx ── gzip/zstd、静态文件、可选 X-Accel-Redirect 快照
   │
API 响应缓存（Filter）── 预压缩 Brotli/Gzip、304 短路、精确剩余 TTL
   │
业务缓存（Caffeine）── fresh + stale-while-revalidate + singleflight
   │
预计算读模型（hotspot_publication / hotspot_story / hotspot_hot_ranking / hotspot_report）
   │
MySQL 索引查询
```

### 8.2 具体做法

- **预计算**：发布时写好 `hotspot_publication`、`hotspot_story`、`hotspot_hot_ranking`、`hotspot_report`；读接口不现场聚簇、不现场算热度；
- **Caffeine**：
  - 每个热点读模型一个缓存（fresh 30s / maxStale 60s 起，按 AIHOT 的配置）；
  - 同一 key 并发只加载一次（Caffeine `get(key, loader)` 或自建 singleflight）；
  - 过期后先返回旧值、后台刷新；
  - 缓存 key 带版本号，内容变更时递增版本或清空；
- **响应缓存 Filter**：
  - 仅缓存匿名公开 GET；
  - 缓存压缩后的响应体（Brotli/Gzip）；
  - 计算 ETag，支持 `If-None-Match` → 304（不查库、不序列化）；
  - 重算 `Date`/`Age`/剩余 `max-age`，不延长旧内容寿命；
  - 后台/ingest/MCP/图片代理不缓存（MCP `no-store`）；
- **缓存失效**：
  - 第一阶段：短 TTL + `hotspot_cache_version` 表（内容写入时更新 scope 版本，读取时比较版本，版本变化即清缓存）；最多延迟一个 TTL；
  - 第二阶段（多 API 实例）：引入 Redis pub/sub 广播失效，或每个实例短 TTL 收敛；
- **L0 磁盘快照**（可选增强）：把首页、列表、RSS、sitemap、API JSON 预生成到磁盘（不可变文件名 + 原子切换），Nginx `X-Accel-Redirect` 直接发；数据库不可用时可用旧快照短时降级；
- **并发保护**：搜索信号量（4 并发 + 8 排队，超限 503）、公开读接口限流、抓取每 origin 4 并发；
- **超时与降级**：DB statement timeout（API 30s、worker 120s）、HTTP 超时、模型超时；数据库短暂不可用时公开页可返回旧快照/503 短缓存；
- **连接池隔离**：hotspot 独立 Hikari（10～15 连接），不与 Agent 对话共用 25 连接池；
- **指标**：缓存命中率、304 比例、p50/p95/p99、DB 慢查询、队列积压、预算用量、模型失败率。

### 8.3 目标

- 缓存命中场景公开读接口 p95 < 100ms；
- 缓存未命中 p95 < 300ms；
- 搜索 p95 < 500ms，过载 503 + `Retry-After`；
- 单机可承受峰值 50+ QPS 的公开读流量（以压测结果为准）。

---

## 9. 前端计划

### 9.1 页面清单（AIHOT 20 个路由）

| AIHOT 路由 | 页面 | Cute-agent 落位 |
|---|---|---|
| `home.tsx` | 首页（今日精选、阅读组） | `/hotspot` |
| `all.tsx` | 全部动态 | `/hotspot/all` |
| `hot.tsx` | 热门事件 | `/hotspot/hot` |
| `topics.tsx` / `topic.tsx` | 主题列表/主题页 | `/hotspot/topics`、`/hotspot/topic/:slug` |
| `stories.tsx` / `story.tsx` | 事件列表/事件页 | `/hotspot/stories`、`/hotspot/story/:id` |
| `item.tsx` | 条目详情 | `/hotspot/item/:id` |
| `daily-archive.tsx` / `report-latest.tsx` / `report-detail.tsx` | 日报归档/最新报告/报告详情 | `/hotspot/daily`、`/hotspot/report/...` |
| `agent.tsx` | Agent 接入说明 | `/hotspot/agent` |
| `about.tsx` / `changelog.tsx` / `privacy.tsx` / `terms.tsx` | 关于/更新日志/隐私/条款 | 静态页 |
| `feedback.tsx` | 反馈 | `/hotspot/feedback` |
| `starred.tsx` | 收藏（本地存储） | `/hotspot/starred` |
| `search-busy.tsx` | 搜索繁忙 | 搜索组件内处理 |
| `more.tsx` | 更多/导航 | 布局内处理 |

### 9.2 SSR 与 SPA 决策（P10 前必须定）

> 2026-12-22 已定：采用方案 B——并入 Cute-agent 现有前端（SPA）并沿用其设计系统，公开页通过无头浏览器在内容变化时预渲染静态 HTML（首页、列表、详情、报告）补 SEO 元数据与首屏内容；公开路由 `/hotspot/**` 用独立公共布局、匿名只读，后台路由 `/workspace/hotspot/**` 走现有登录并校验 `ADMIN`。中文站先做，英文版开关后置。以下方案 A/C 保留为备选记录。

**方案 A（推荐，SEO 优先）**：保留一个独立的 React Router 框架模式（SSR）热点站应用（可放 `hotspot-web/`，或直接复用 AIHOT 的 `apps/web` 并改为调用 Java 接口），与 Cute-agent 主 SPA 分开部署，共享同一套 API 与登录态。优点是 SEO、首屏、缓存/快照能力与 AIHOT 对齐；缺点是两套前端构建。

**方案 B（统一 SPA）**：把热点页面接入 Cute-agent 现有 `ui/`（React 19 + Vite + AntD/Tailwind），公开页用预渲染/静态生成补 SEO。优点是统一设计系统和登录态；缺点是需要处理 SSR/SEO 与首屏性能。

**方案 C（最省事）**：保留 AIHOT 的 web 原样部署，通过反代/iframe 嵌入 Cute-agent。适合先验证需求。

### 9.3 前端工作项

- 统一视觉：按 Cute-agent 现有设计 token/组件体系（AntD + Tailwind）实现，或明确保留 AIHOT 视觉风格（二选一，P10 开始前定稿）；
- 交互：阅读组切换、无限滚动、搜索浮层、收藏（localStorage + 导出/导入）、深浅色、字体设置、移动端导航；
- 状态：路由、API 客户端、错误态、加载态、空态；
- 鉴权：公开页匿名可读；后台页复用 Cute-agent 登录态；
- SEO：`<title>`/meta/OG/canonical/JSON-LD（如 AIHOT 有）、sitemap；
- 测试：关键页面组件测试 + 移动端/桌面端截图验收。

---

## 10. 测试与效果对齐

### 10.1 测试资产迁移

AIHOT 有 169 个测试文件（约 3.85 万行），是行为对齐的核心资产：

- **单元/纯逻辑测试**：签名、阈值、Union-Find、热度、报告编排、公开规则、缓存、URL/日期/文本工具；
- **集成测试**：采集、判重、分析、归组、发布、报告、搜索、媒体、通知、运维；
- **独立测试**：不依赖数据库/外部服务的边界测试；
- 迁移原则：按域分批移植，测试与实现同批提交；不追求逐行翻译测试代码，但必须覆盖同样的行为断言；
- 所有外部模型/付费接口在测试中走本地假服务（Mock Server），不访问外网。

### 10.2 黄金样本与对拍

样本由 AI 辅助初标、用户抽检确认；开发期在本机用 Docker 并行运行 AIHOT（本机已有 Node 24.16、Docker 28.5；AIHOT 镜像使用 `node:24-trixie-slim`）作为对照系统，逐项对比输出。

1. **精选样本**：100～200 条带人工标签的资料（可复用 AIHOT `gold.example.jsonl` 格式，换成自己的行业数据）；
2. **关系样本**：100～200 对两两关系标注（`relation-gold.jsonl`），跑 `eval-relations` 等价的 Java 评测命令；
3. **归组快照**：同一批文章分别跑 AIHOT 与 Java，比较事实/故事成员、代表条目、热度榜 Top N；
4. **报告对拍**：同一批日报数据，比较日报条目集合与顺序；周报/月报比较条目范围与总述要点；
5. **API 对拍**：同一数据库快照，比较 `/api/v1`、RSS、MCP 的字段、排序、分页、缓存头；
6. 差异必须逐条记录原因：允许“阈值边界/模型随机性/时间差”造成的可解释差异，不允许规则性错误。

### 10.3 混沌与故障测试

- worker 中途被杀：任务可回收，不重复付费；
- 数据库短暂不可用：公开页降级/旧缓存，恢复后自动恢复；
- 模型服务 429/500/超时：按失败类型重试或暂停，不产生死循环；
- 同一请求并发：回执 `busy` 或 singleflight，不重复调用；
- 撤回/人工覆盖：缓存与公开出口同步失效；
- 备份/恢复演练：可从备份恢复数据库与文件。

### 10.4 性能测试

- 用 `k6`/`wrk` 压测首页、列表、详情、搜索、API、RSS；
- 记录缓存命中率、p50/p95/p99、DB 连接占用、CPU/内存；
- 目标见 1.4 与 8.3；压测脚本放 `scripts/` 或 `docs/dev-ops/`。

---

## 11. 里程碑与排期

> 估算基准：一名熟悉 Java + Spring + MySQL 的工程师全职投入，配合 AI 辅助编码；包含实现、测试、联调和文档，不含需求反复。
> 环境：开发测试在 Windows；最终部署 Linux 服务器（Docker 兼容）；首版单实例运行，代码按多实例友好设计。

| 阶段 | 内容 | 预计 | 交付物 | 退出标准 |
|---|---|---:|---|---|
| **P0 基线冻结** | 功能清单、源码对照、参考环境、黄金样本采集 | 1～2 周 | 本计划 + 功能 checklist + 参考运行脚本 | 清单覆盖全部页面/路由/任务/表/测试；AIHOT 本地可跑 |
| **P1 基础设施** | hotspot 域骨架、MySQL 迁移、worker 角色、任务队列、回执、预算、设置、审计、运行记录 | 3～4 周 | 核心表 + 队列 + 回执/预算 + 后台基础接口 | 队列幂等/重试/超时回收/重启恢复测试通过；并发不超预算 |
| **P2 采集与内容** | 六类信源、抓取调度、判重、正文抽取、清洗、修订、ingest 接口 | 4～6 周 | sources/content 域 + 测试 | 接 3～5 个真实源稳定运行；失败不推进游标；SSRF/限流测试通过 |
| **P3 精选与写作** | 提示词/词表/门槛加载、预筛、双评分、结构化、标题摘要、翻译、措辞、反幻觉 | 4～5 周 | editorial 域 + 测试 | 精选样本一致率 ≥ 95%；分析记录可追溯 |
| **P4 归组与热度** | 签名、向量、60 天索引、Union-Find、灰区模型、人工覆盖、综述、时间线、热度 | 5～7 周 | events 域 + 测试 | 关系四分类 F1 差距 ≤ 0.03；热度 Top 20 重合 ≥ 90% |
| **P5 报告** | 日报、周报、月报、修订、补发、空期跳过 | 2～3 周 | reports 域 + 测试 | 日报规则输出一致；周/月报范围一致 |
| **P6 公开读取层与出口** | publication 读层、API v1、RSS、Agent Markdown、llms、sitemap、OpenAPI、MCP 服务端、OG | 4～5 周 | publication + 全部出口 + 契约测试 | 字段/排序/分页兼容；缓存头语义一致；MCP 检查通过 |
| **P7 搜索与缓存/性能** | 搜索实现、Caffeine、响应缓存、ETag/304、限流、降级、指标 | 3～4 周 | 缓存/搜索/压测报告 | 压测达标；过载 503；DB 故障可降级 |
| **P8 媒体** | 图片代理、缓存、格式转换、分享图/海报、撤回、上游预算 | 3～4 周 | media 域 + 测试 | 撤回清除缓存；图片性能测试通过 |
| **P9 后台与运维** | 信源/内容/更正/SelectBench/模型/预算/运行、反馈、飞书钉钉、告警、备份、清理、推送 | 4～5 周 | admin/notify/operations + 测试 | 运维全流程演练通过；备份恢复成功 |
| **P10 前端** | 20 个页面、阅读组、搜索、收藏、主题、报告、事件、反馈、条款、深浅色/字体、移动端；SSR/SEO 决策 | 5～8 周 | 前端页面 + 截图验收 | 功能 checklist 100%；移动端/桌面端验收；SEO 元数据完整 |
| **P11 对拍/压测/上线** | 测试全量移植、黄金对拍、混沌测试、压测、文档、灰度与回滚 | 4～6 周 | 验收报告 + 上线方案 | 1.4 全部指标通过；可回滚；文档检查通过 |

### 11.1 总工期

- **单人全职 + 强 AI 辅助**：约 **9～12 个月**（P0～P11 串行，部分可并行）；
- **单人全职、无强辅助**：约 **12～18 个月**；
- **2～3 人小团队**（后端管线 2 人 + 前端/媒体 1 人）：约 **4～6 个月**；
- **只做核心闭环**（P0～P7 去掉媒体/通知/后台长尾/部分前端）：单人约 **2～3 个月**。

### 11.2 建议的并行方式

```text
后端 A：P1 → P2 → P3 → P4 → P5
后端 B：P1（队列/回执）→ P6（公开层/出口）→ P7（搜索/缓存）→ P8（媒体）
前端 C：P10（可提前做静态页面与设计系统对齐，等 P6 接口稳定后联调）
运维/测试：P9 随 P2～P8 同步补，P11 集中对拍
```

---

## 12. 风险与对策

| 风险 | 影响 | 对策 |
|---|---|---|
| 精选/归组行为漂移 | 结果和 AIHOT 差很多，用户不信任 | 先移植测试与黄金样本；P3/P4 用对拍脚本逐条 diff；阈值可配置并重新校准 |
| 换 embedding 模型后阈值失效 | 误合并/漏合并 | 不直接抄 0.878/0.79；用 100～200 对标注样本重新跑评测；阈值进配置 |
| MySQL 队列并发/恢复 bug | 任务丢失、重复付费、永久卡住 | 状态机 + 幂等键 + `FOR UPDATE SKIP LOCKED` + 超时回收 + 混沌测试；先做单 worker 验证再上多 worker |
| 付费接口重复计费 | 成本失控 | 回执 + 预算 + 失败分类；测试里模拟崩溃/超时/重试，断言不重复调用 |
| 媒体能力（AVIF/动图）Java 库不足 | 图片质量/格式退化 | 先支持 JPEG/PNG/WebP；需要 AVIF 时评估 TwelveMonkeys + libvips CLI 或保留小 Node sidecar |
| 搜索语义不同 | 搜索结果和 AIHOT 不一致 | 先定义可接受的排序差异；用搜索行为测试约束；必要时上 Lucene/ES |
| 前端 SSR/SEO 缺失 | 搜索引擎收录差、首屏慢 | P10 前定 SSR 方案；推荐独立 SSR 热点站或预渲染 |
| 迁移后无法合并 AIHOT 上游更新 | 后续修复要自己跟 | 建立“上游更新观察”流程；核心规则和提示词保持可配置，减少代码分叉 |
| 单人周期过长 | 做到一半失去动力/需求变化 | 按里程碑交付可用版本；先核心闭环再长尾；每阶段可独立上线 |
| 文档与代码不同步 | 误导后续 Agent | 每个阶段同步 `docs/` 与索引；收尾跑 `scripts/check-docs.ps1` |

---

## 13. 人力分工建议

- **后端管线（1～2 人）**：P1～P5、P9 中的任务/回执/运维；
- **读路径与媒体（1 人）**：P6～P8、缓存/搜索/图片；
- **前端（1 人）**：P10，必要时复用 AIHOT 组件；
- **测试/对拍（可由后端兼任）**：P0 建基线、P11 集中对拍；
- 若只有 1 人：严格按 P0→P1→P2→P3→P4→P5→P6→P7→P8→P9→P10→P11 顺序，每个阶段结束都保持可运行、可验收。

---

## 14. 文档同步与交付规范

按仓库 `docs/AGENT-DOC-ENTRY.md`：

- 新增功能/接口/配置/表字段：更新对应 `docs/reference/` 与 `docs/architecture/`；
- 用户可见能力变化：更新 `docs/product/feature-matrix.md`；
- 新增测试保护：更新 `docs/reference/test-suite-map.md`；
- 新增目录或文档：更新 `docs/README.md`、`docs/COVERAGE-MATRIX.md`；
- 代码与文档同分支、同次提交交付；收尾运行：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

- 通过标准：`failures: 0`、`broken links: 0`、`broken code anchors: 0`；
- 不额外派发只读审计子 Agent；由改代码的 Agent 自行同步与自查。

---

## 15. 附录 A：全量功能清单（Checklist）

### 15.1 信源与采集

- [ ] RSS / Atom 信源（条件请求、时区、全文许可）
- [ ] 网页列表信源（分页、日期规则、详情页）
- [ ] JSON 接口信源（字段路径、外部 ID）
- [ ] X 搜索/账号信源（SocialData、分片、水位、讨论帖信号）
- [ ] 微信公众号（外部采集推送）
- [ ] 外部推送 `POST /api/hotspot/ingest/items`（token、限流）
- [ ] 信源分级（T1/T1_5/T2/EXCLUDE_MP）与类别门槛
- [ ] 首次回填、固定 `publishedAfter`、48 小时旧文规则
- [ ] 失败不推进游标、健康度、自适应抓取频率
- [ ] 代理、私网白名单、SSRF 防护、单源并发限制
- [ ] 信源后台：新建/编辑/暂停/删除/试抓/抓取记录

### 15.2 内容处理

- [ ] URL 规范化与身份键、URL 别名
- [ ] 判重与修订（不覆盖已有内容，保留修订历史）
- [ ] 正文抽取（Readability 等价）、回退链（Jina/搜索）
- [ ] 正文清洗、Markdown 转换、图片/视频处理
- [ ] 封面图、来源归属、日期解析
- [ ] 翻译（正文、引用、英文版）

### 15.3 精选与写作

- [ ] 预筛（BLOCK/UNKNOWN/通过）
- [ ] 双次评分与临界带、信源门槛/类别门槛
- [ ] 结构化（分类、标签、实体、事实）
- [ ] 中文标题、答案先行摘要、推荐理由
- [ ] 措辞规则与重写
- [ ] 反幻觉与实体校验
- [ ] 每步模型配置、提示词版本记录
- [ ] SelectBench 评测与人工评分更正

### 15.4 事件与热度

- [ ] 文字签名（实体、产品、版本、动作、链接、中英文 token）
- [ ] 向量生成（OpenAI 兼容 / DashScope）与 int8 量化
- [ ] 60 天 ActiveEditorialIndex 与增量同步
- [ ] 冲突检查与自动合并（事实/故事/信号）
- [ ] 灰区 LLM 四分类（SAME_OCCURRENCE/SAME_STORY/UNRELATED/ROUNDUP）
- [ ] Union-Find、故事核心锚点、后续进展
- [ ] 人工归组覆盖、重新归组
- [ ] 事件综述、时间线、关联证据（≥2 篇）
- [ ] 撤回/失去资格后的证据移除
- [ ] 热度 48h、独立来源去重、24h 半衰、趋势/徽章

### 15.5 报告

- [ ] 日报（规则编排，不调模型）
- [ ] 周报/月报（日报汇编 + 模型总述/导读）
- [ ] 出刊时间、补发、修订、空期跳过
- [ ] 报告分享图/封面

### 15.6 公开出口

- [ ] 网页数据接口（首页、全部、热门、主题、事件、条目、日报/周报/月报、搜索）
- [ ] 公开 API v1（含分页、游标、ETag、错误格式）
- [ ] RSS：精选、全文、全部、日报、周报、月报、分类、英文版
- [ ] MCP 服务端（latest/search/hot/story/daily/weekly/monthly 等）
- [ ] Agent Markdown、llms.txt、sitemap.xml、robots.txt
- [ ] OpenAPI 文档
- [ ] OG/分享图
- [ ] 英文版（如站点启用）

### 15.7 搜索

- [ ] 标题/摘要/正文搜索
- [ ] 中文分词/ngram
- [ ] 实体别名搜索
- [ ] 相关性排序与时间排序
- [ ] 搜索限流与 503

### 15.8 缓存与性能

- [ ] 预计算读模型
- [ ] Caffeine 缓存 + singleflight + stale-while-revalidate
- [ ] 响应缓存（Brotli/Gzip）+ ETag/304 + Cache-Control
- [ ] 缓存失效（短 TTL + 版本号；多实例可加 Redis）
- [ ] 可选 L0 磁盘快照 + Nginx X-Accel-Redirect
- [ ] 公开接口限流、超时、降级、指标

### 15.9 媒体

- [ ] 图片代理签名与过期窗口
- [ ] 磁盘缓存、失败缓存、上游流量预算
- [ ] AVIF/WebP/原格式协商
- [ ] 撤回清除缓存
- [ ] 分享图/海报/OG 图

### 15.10 后台与运维

- [ ] 信源管理、试抓
- [ ] 内容诊断、分析步骤与失败原因
- [ ] 人工更正（评分/精选/归组/日期/撤回）
- [ ] SelectBench
- [ ] 每步模型配置
- [ ] 预算与熔断设置
- [ ] 运行记录、队列积压、失败任务、手动重试
- [ ] 审计日志
- [ ] 告警（信源失败、静默、心跳、队列、预算）
- [ ] 飞书/钉钉内容推送与告警
- [ ] 反馈与封禁
- [ ] 备份与恢复
- [ ] 保留清理
- [ ] 心跳/看门狗/启动对账
- [ ] IndexNow / 百度推送（开关默认关闭）

### 15.11 前端

- [ ] 首页（今日精选、阅读组）
- [ ] 全部动态
- [ ] 热门事件
- [ ] 主题列表/主题页
- [ ] 事件列表/事件页
- [ ] 条目详情
- [ ] 日报归档/最新报告/报告详情
- [ ] 搜索浮层/搜索页
- [ ] 收藏（本地存储 + 导出/导入）
- [ ] 阅读设置（深浅色、字体）
- [ ] Agent 接入说明页
- [ ] 关于/更新日志/隐私/条款
- [ ] 反馈页
- [ ] 移动端导航与响应式
- [ ] SEO 元数据/OG

---

## 16. 附录 B：AIHOT 源码 → Java 包对照

| AIHOT 源码 | Java 目标位置 |
|---|---|
| `packages/backend/src/sources/*` | `infrastructure.hotspot.source` + `case.hotspot.collect` |
| `packages/backend/src/content/*` | `infrastructure.hotspot.content` + `domain.hotspot.content` |
| `packages/backend/src/editorial/*` | `case.hotspot.editorial` + `domain.hotspot.selection` |
| `packages/backend/src/events/*` | `domain.hotspot.events` + `infrastructure.hotspot.events` |
| `packages/backend/src/reports/*` | `case.hotspot.report` + `domain.hotspot.report` |
| `packages/backend/src/publication/*` | `case.hotspot.publication` + `trigger.http.hotspot` |
| `packages/backend/src/providers/*` | `infrastructure.hotspot.provider`（复用 Cute-agent LLM/HTTP 基础设施） |
| `packages/backend/src/notify/*` | `infrastructure.hotspot.notify` |
| `packages/backend/src/operations/*` | `case.hotspot.operations` + `infrastructure.hotspot.operations` |
| `packages/backend/src/admin/*` | `case.hotspot.admin` + `trigger.http.hotspot.admin` |
| `packages/backend/src/jobs/*` | `infrastructure.hotspot.job` + `case.hotspot.job` |
| `packages/backend/src/media/*` | `infrastructure.hotspot.media` |
| `packages/backend/src/ingest/*` | `trigger.http.hotspot.ingest` + `case.hotspot.ingest` |
| `packages/backend/src/lib/*` | `infrastructure.hotspot.lib`（缓存、URL、文本等） |
| `apps/api/src/routes/*` | `trigger.http.hotspot.*` |
| `apps/worker/src/*` | `config.hotspot` worker 启动配置 + `case.hotspot.scheduler` |
| `apps/web/app/*` | `ui/` 或独立 SSR 热点站（P10 决策） |
| `industry/*` | `resources/hotspot/` + `hotspot_setting` |
| `site/*` | `resources/hotspot/` + `hotspot_setting` |
| `database/migrations/*` | `Cute-agent-app/src/main/resources/db/migrations/2026xxxx_hotspot_*.sql` |
| `tests/*` | 对应 Java 模块的 `src/test/java/org/wwz/ai/.../hotspot/` |

---

## 17. 参考

- AIHOT 架构：`D:\aihot\AIHOT-main\docs\architecture.md`
- AIHOT 精选与校准：`D:\aihot\AIHOT-main\docs\selection.md`
- AIHOT 事件归组：`D:\aihot\AIHOT-main\docs\grouping.md`
- AIHOT 信源：`D:\aihot\AIHOT-main\docs\sources.md`
- AIHOT 部署：`D:\aihot\AIHOT-main\docs\deploy.md`
- Cute-agent 文档入口：`docs/AGENT-DOC-ENTRY.md`
- Cute-agent 工程规则：`CLAUDE.md`
- Cute-agent 现有架构：`docs/architecture/module-map.md`、`docs/architecture/request-flow.md`
