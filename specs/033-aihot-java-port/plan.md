# Implementation Plan: AIHOT 全量迁移到 Cute-agent（Java + MySQL）

**Branch**: `033-aihot-java-port` | **Date**: 2026-12-22 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/033-aihot-java-port/spec.md`

## Summary

把 `D:\aihot\AIHOT-main` 开源仓库中实际存在的全部功能，移植为 Cute-agent 的独立业务域 `hotspot`，后端使用 Java 21 + Spring Boot + MyBatis-Plus，数据库从 PostgreSQL 改为 MySQL 8.4，前端并入现有 `ui/` SPA 并沿用项目设计系统。

目标不是做一个“功能相似的新闻站”，而是让同一条资料经过采集、判重、预筛、双评分、写作、翻译、归组、热度和报告后，整体结果与 AIHOT 基本一致；公开页面、RSS、公开 API、MCP、Agent Markdown 共用同一个公开读取层。验收以规格中的量化指标为准：精选一致率 ≥ 95%，关系四分类 macro-F1 差距 ≤ 0.03，热度 Top 20 重合率 ≥ 90%，日报规则编排一致。

## Technical Context

**Language/Version**:
- 后端：Java 21。
- 前端：TypeScript 5.7 + React 19（现有 `ui/`）。
- 对拍参照：Node.js 24 + TypeScript（仅用于运行 AIHOT 开源仓库，不进入目标运行时）。

**Primary Dependencies**:
- Cute-agent 现有：Spring Boot 4.2.0、Spring AI 2.1.0、MyBatis-Plus 3.5.15、MySQL Connector/J、HikariCP、OkHttp、Qdrant Java Client 1.10.0、Guava。
- 需要新增：Caffeine（读模型缓存与 singleflight）、jsoup（正文抽取/清洗）、Rome（RSS/Atom 解析）、TwelveMonkeys ImageIO（图片格式读取）、Playwright Java（公开页 SEO 预渲染）、Testcontainers MySQL（集成测试）。
- 不新增：PostgreSQL、Redis、Node sidecar、独立搜索服务。

**Storage**:
- MySQL 8.4 为主库；热点表统一 `hotspot_` 前缀；独立 Hikari 连接池，不与 Cute-agent 现有业务池共用容量。
- 本地磁盘：图片/分享图缓存、L0 公开页快照、备份临时文件。
- Qdrant：保留为后续可选向量召回加速；第一版事件召回以 MySQL 中的 256 维 int8 向量 + 进程内 60 天索引为主，不依赖 Qdrant 才能启动。

**Testing**:
- JUnit 4 + Mockito + Spring Boot Test（沿用现有测试风格）。
- Testcontainers MySQL 8.4：任务队列、`FOR UPDATE SKIP LOCKED`、FULLTEXT ngram、事务与并发测试必须跑真实 MySQL，不用 H2 模拟。
- 契约测试：公开 API v1、站点 API、RSS、MCP、Agent Markdown、ETag/304/Cache-Control。
- 黄金样本对拍：本机 Docker 运行 AIHOT，与 Java 版使用同一批信源、同一本地假模型服务逐项比较。
- 前端：Vitest、ESLint、设计 token 门禁、桌面/移动端截图验收。

**Target Platform**:
- 开发测试：Windows（PowerShell）。
- 生产：Linux 服务器，Docker 兼容。
- 同一份 Java 产物提供两个运行角色：`api`（默认）与 `hotspot-worker`（`--spring.profiles.active=hotspot-worker`）。

**Project Type**: 多模块 Web 服务 + 现有 React SPA 前端。

**Performance Goals**:
- 缓存命中的公开读接口 p95 < 100 ms；未命中 p95 < 300 ms；搜索 p95 < 500 ms。
- 单 API 实例峰值 50 QPS 公开读，错误率 < 1%；搜索过载返回 503 + `Retry-After`。
- 公开页面/接口不触发模型调用；所有最慢、最贵的处理都在 worker 中提前完成。

**Constraints**:
- 只移植 AIHOT 开源仓库实际存在的功能；不包含模型榜、Codex 重置监控、主题页大事记、可安装 Agent Skill、AIHOT 名称与 Logo。
- 只迁移代码、配置和信源，不迁移历史文章/事件/报告；上线后重新采集。
- 单站点，行业沿用 AIHOT 的 AI 行业包，站名先叫“AI热点”。
- 复用 Cute-agent 登录/角色、模型配置、SSRF 防护、Qdrant、前端设计系统；不引入第二套账号体系。
- 首版不引入 Redis；跨进程缓存失效通过 MySQL 版本表轮询 + 短 TTL 收敛。
- 不保留新旧并存链路；新增 `hotspot` 域与现有 Agent 主链路隔离。
- 代码与受影响文档同批更新，收尾必须通过 `scripts/check-docs.ps1`。

**Scale/Scope**:
- 公开页面 20 个入口（含列表、详情、主题、事件、报告、收藏、反馈、静态页）。
- 6 类信源、约 46 张移植表 + 3 张 Java 专用表。
- AIHOT 参照体量约 3.7 万行后端代码、3.8 万行测试、166 个迁移文件。
- 第一版后台页面做 4 块：信源管理、运行记录/队列、内容诊断与人工纠正、预算与模型设置；其余先提供接口。

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

`.specify/memory/constitution.md` 当前仍是未填写的模板，没有项目专属宪章条款。本计划不虚构宪章规则，改用仓库已生效的 `CLAUDE.md`、`docs/AGENT-DOC-ENTRY.md` 和现有测试门禁作为约束：

| Gate | 结果 | 说明 |
|---|---|---|
| DDD 依赖方向 | PASS | `hotspot` 按 `types → domain → case → infrastructure/trigger/api → app` 落位；domain 不依赖 Mapper/Controller。 |
| 复用现有基础设施 | PASS | 复用 JWT/角色、模型配置、SSRF 守卫、Qdrant、前端设计系统；不重复建设账号或模型配置。 |
| 不保留新旧并行链路 | PASS | 新增独立 `hotspot` 域；不把旧 Agent 链路改造成兼容层，也不复制第二套模型/鉴权配置。 |
| 测试与验收 | PASS | 每个阶段有明确退出标准；MySQL 队列/搜索用真实 MySQL 测试；效果对拍有量化阈值。 |
| 文档同步 | PASS | 每个阶段同步更新 `docs/reference/`、`docs/architecture/`、`docs/product/feature-matrix.md`、`docs/reference/test-suite-map.md`。 |
| 最小修改 | PASS | 除 `AuthenticationFilter` 的公开/管理员路径放行、`ui/` 路由与必要配置外，不改现有 Agent 业务代码。 |

**Post-design re-check**: PASS。设计阶段新增的复杂度均已记录在“Complexity Tracking”，没有无法解释的架构扩张。

## Project Structure

### Documentation (this feature)

```text
specs/033-aihot-java-port/
├── plan.md              # 本文件
├── research.md          # Phase 0 技术决策与依据
├── data-model.md        # Phase 1 实体、表、状态机与不变量
├── quickstart.md        # Phase 1 运行、对拍与验收指南
├── contracts/
│   ├── public-api-v1.md
│   ├── site-api-and-feeds.md
│   ├── agent-mcp-and-admin.md
│   └── frontend-routes.md
├── spec.md              # 已完成的正式规格
├── checklists/
│   └── requirements.md
└── tasks.md             # 由 $speckit-tasks 生成，本命令不创建
```

### Source Code (repository root)

```text
Cute-agent-types/src/main/java/org/wwz/ai/types/hotspot/
├── enums/               # SourceKind、Tier、ParticipationMode、ReceiptStatus、JobStatus 等
├── config/              # HotspotProperties、预算/队列/缓存默认值
└── exception/           # 失败分类、Problem 错误码

Cute-agent-domain/src/main/java/org/wwz/ai/domain/hotspot/
├── model/               # Source、Article、Analysis、Fact、Story、Publication、Report、Receipt、Budget
├── selection/           # 预筛/双评分门槛、措辞规则、反幻觉校验
├── events/              # 文字签名、int8 向量、Union-Find、冲突检查、灰区仲裁、热度
├── publication/         # 唯一公开读取规则：可见性、席位、证据、撤回、全文许可
├── report/              # 日报规则编排、周期计算
└── policy/              # 旧文 48 小时、人工覆盖优先、回执/预算语义

Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/
├── collect/             # 六类信源采集与调度
├── content/             # 判重、正文抽取、清洗、修订、翻译
├── editorial/           # 预筛、双评分、结构化、标题摘要、反幻觉
├── events/              # 归组、综述、时间线、热度快照
├── reports/             # 日报、周报、月报
├── publication/         # 公开读模型与全部出口共享查询
├── ingest/              # 外部推送
├── admin/               # 后台查询、人工纠正、预算、模型、评测
├── operations/          # 告警、清理、备份、IndexNow/百度推送、恢复
└── job/                 # 任务入队、重试、超时回收、优雅停机

Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/
├── dao/                 # MyBatis-Plus PO/Mapper
├── source/              # RSS/网页/JSON/X/公众号/外部推送适配器
├── content/             # jsoup 正文抽取、HTML 清洗、Markdown、媒体元数据
├── provider/            # LLM、embedding、X、Jina、飞书、钉钉；回执与预算
├── events/              # 60 天 ActiveEditorialIndex、向量编解码、召回
├── cache/               # Caffeine 读模型缓存、版本轮询、响应缓存
├── job/                 # hotspot_job 队列实现、SKIP LOCKED 领取
├── media/               # 图片代理、磁盘缓存、分享图、撤回
└── operations/          # 备份、文件存储、外部推送客户端

Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/
├── publicapi/           # /api/hotspot/v1/**
├── site/                # /api/hotspot/site/**
├── feed/                # /api/hotspot/feed*.xml
├── agent/               # /api/hotspot/v1/agent/**
├── mcp/                 # /api/hotspot/mcp（无状态 Streamable HTTP）
├── media/               # /api/hotspot/img-proxy、/api/hotspot/og/**
├── ingest/              # /api/hotspot/ingest/items
└── admin/               # /api/hotspot/admin/**

Cute-agent-api/src/main/java/org/wwz/ai/api/hotspot/
└── dto/                 # 公开 API、后台、RSS/MCP 共用 DTO

Cute-agent-app/src/main/java/org/wwz/ai/config/hotspot/
├── HotspotDataSourceConfiguration.java
├── HotspotCacheConfiguration.java
├── HotspotWorkerConfiguration.java
├── HotspotMigrationConfiguration.java
└── HotspotSchedulingConfiguration.java

Cute-agent-app/src/main/resources/
├── hotspot/
│   ├── prompts/         # 从 AIHOT industry/prompts 迁移的提示词
│   ├── taxonomy.json    # 分类、标签、实体、主题
│   ├── selection.json   # 门槛、understandFloor、browseFloor
│   ├── sources.json     # 示范信源种子
│   └── wording.json     # 措辞规则
└── db/
    ├── schema.sql       # 同步补充 hotspot_* 表
    └── migrations/      # 20261223_hotspot_core.sql 等幂等迁移

ui/src/
├── pages/Hotspot/       # 公开页面与后台页面
├── services/hotspot/    # API 客户端
├── styles/hotspot.css   # 仅复用/扩展现有设计 token，不另起视觉语言
└── router/              # 新增 /hotspot/** 与 /workspace/hotspot/**
```

**Structure Decision**: 采用 Cute-agent 现有七模块 DDD 结构，新增 `hotspot` 业务域，不创建第二个 Maven 工程。公开站与后台都放进现有 `ui/`，公开页使用独立公共布局，后台页复用现有登录态与 `ADMIN` 角色校验。

## Phase 0 Research Summary

完整决策见 [research.md](./research.md)。关键结论：

1. **进程角色**：AIHOT 当前源码实际是 `api`（已合并 SSR）+ `worker` + 一次性 `setup` + `db`；Java 版保持 `api` 与 `hotspot-worker` 两个常驻角色，开发期允许单进程。
2. **MySQL 替代**：PostgreSQL 的 `jsonb`、`text[]`、部分索引、`pg-boss`、`LISTEN/NOTIFY` 分别映射为 MySQL `JSON`、关联表/JSON、生成列/联合索引、`hotspot_job` + `FOR UPDATE SKIP LOCKED`、`hotspot_cache_version` 轮询。
3. **队列与付费安全**：自建 `hotspot_job` 队列；付费调用先写 `hotspot_receipt` + `hotspot_receipt_attempt`，再调服务；预算按分钟/小时/天限额并在同一事务内占位。
4. **归组核心**：保留 256 维 int8 向量（4 字节 `invQNorm` + 256 字节 int8，共 260 字节）、中英文文字签名、60 天内存索引、冲突保护 Union-Find、灰区 LLM 四分类；阈值全部配置化并按真实数据重新校准。
5. **搜索**：第一版用 MySQL FULLTEXT ngram，不改现有 session search；Lucene/Elasticsearch 作为数据量或排序不达标时的升级路径。
6. **缓存与流量**：不引入 Redis。使用 Caffeine 读模型缓存 + 公开响应缓存（ETag/304/精确剩余 TTL）+ 生产可开启的 L0 磁盘快照；跨进程失效用 MySQL 版本表 1 秒轮询收敛。
7. **前端与 SEO**：公开页并入现有 SPA，沿用设计系统；内容变化时用 Playwright Java 预渲染首页、列表、详情、报告为静态 HTML，补 SEO 元数据与首屏内容。
8. **MCP**：实现无状态 Streamable HTTP JSON-RPC 适配器，保持 AIHOT 的工具集合、`no-store` 和协议行为；不引入 Spring AI MCP Server Starter，避免协议协商与现有客户端依赖冲突。
9. **媒体**：Java 侧 ImageIO/TwelveMonkeys + Linux 下 libvips/ffmpeg CLI；Windows 首版支持 JPEG/PNG/WebP 的读取/缓存/透传，AVIF 与动图后置。
10. **对拍**：Docker 并行运行 AIHOT，双方指向同一本地假模型服务，使用同一批信源和黄金样本，逐项比较精选、关系、热度、日报和公开出口。

## Phase 1 Design Summary

- **数据模型**：[data-model.md](./data-model.md) 定义 46 张移植表 + 3 张 Java 专用表、主键/唯一键、状态机、索引、保留策略和 MySQL 映射差异。
- **公开 API v1**：[contracts/public-api-v1.md](./contracts/public-api-v1.md) 定义 `/api/hotspot/v1/**` 的端点、查询参数、响应字段、错误格式、ETag/304 与缓存语义。
- **站点 API、RSS 与媒体**：[contracts/site-api-and-feeds.md](./contracts/site-api-and-feeds.md) 定义 `/api/hotspot/site/**`、RSS、sitemap/llms/robots/OpenAPI、图片代理、分享图与反馈。
- **Agent、MCP、Ingest 与后台**：[contracts/agent-mcp-and-admin.md](./contracts/agent-mcp-and-admin.md) 定义 Agent Markdown、MCP 工具、外部推送鉴权、后台接口和 `ADMIN` 权限边界。
- **前端路由**：[contracts/frontend-routes.md](./contracts/frontend-routes.md) 定义 `/hotspot/**` 公开页面、`/workspace/hotspot/**` 后台页面、SEO 预渲染与本地存储约定。
- **运行与验收**：[quickstart.md](./quickstart.md) 给出 Windows 开发、Linux/Docker 部署、对拍、故障注入和性能验证步骤。

## Implementation Strategy

按现有实施计划的 P0～P11 推进，但把“先跑通正确性，再做性能长尾”作为硬顺序：

| 阶段 | 核心交付 | 退出标准 |
|---|---|---|
| P0 基线冻结 | 功能清单、源码对照、AIHOT Docker 参照环境、黄金样本格式 | 清单覆盖全部开源页面/路由/任务/表/测试；参照站可本地运行 |
| P1 基础设施 | `hotspot` 域骨架、MySQL 迁移、`hotspot_job`、回执、预算、设置、审计、运行记录 | 队列幂等/重试/超时回收/重启恢复通过；并发不超预算 |
| P2 采集与内容 | 六类信源、调度、判重、正文抽取、修订、ingest | 3～5 个真实源稳定运行；失败不推进游标；SSRF/限流测试通过 |
| P3 精选与写作 | 提示词/词表/门槛、预筛、双评分、结构化、标题摘要、翻译、措辞、反幻觉 | 精选样本一致率 ≥ 95%；分析记录可追溯 |
| P4 归组与热度 | 签名、向量、60 天索引、Union-Find、灰区模型、人工覆盖、综述、时间线、热度 | 关系四分类 F1 差距 ≤ 0.03；Top 20 重合 ≥ 90% |
| P5 报告 | 日报、周报、月报、修订、补发、空期跳过 | 日报规则输出一致；周/月报条目范围一致 |
| P6 公开读取层与出口 | publication 读层、API v1、RSS、Agent Markdown、llms/sitemap/OpenAPI、MCP、OG | 字段/排序/分页/缓存语义兼容；MCP 检查通过 |
| P7 搜索、缓存与性能 | FULLTEXT ngram、Caffeine、响应缓存、ETag/304、限流、L0 快照、压测 | 压测达标；搜索过载 503；DB 故障可降级 |
| P8 媒体 | 图片代理、缓存、格式处理、分享图/海报、撤回、上游预算 | 撤回清除缓存；图片性能测试通过 |
| P9 后台与运维 | 4 块首版后台、SelectBench、反馈、飞书/钉钉、告警、备份、清理、推送 | 运维全流程演练通过；备份恢复成功 |
| P10 前端 | 20 个公开页面、收藏/主题/字体/移动端、后台 4 块、SEO 预渲染 | 功能清单 100%；桌面/移动端验收；SEO 元数据完整 |
| P11 对拍/压测/上线 | 全量测试、黄金对拍、混沌测试、压测、文档、灰度与回滚 | 规格 SC-001～SC-012 全部通过；文档检查无失败 |

**关键依赖顺序**：P1 的队列/回执/预算必须先于 P2～P5；P6 的公开读取层必须在 P10 联调前稳定；P7 的缓存与 L0 快照在 P6 契约稳定后接入；P11 对拍不替代 P3/P4/P5 的阶段内测试。

## Verification Gates

1. **功能覆盖**：规格 FR-001～FR-060 逐条映射到测试或验收场景；AIHOT 开源版页面、接口、任务、表、测试均有对照项。
2. **效果对拍**：精选一致率、关系 macro-F1、热度 Top 20、日报规则输出、公开接口字段/缓存语义按规格 SC-002～SC-006 验收。
3. **可靠性**：worker 被杀、MySQL 短暂不可用、模型 429/500/超时、重复投递、结果不明回执、人工撤回/覆盖、备份恢复均有自动化或演练记录。
4. **性能**：缓存命中/未命中/搜索 p95、50 QPS 错误率、搜索过载 503、队列积压指标达到规格 SC-007。
5. **前端**：公开页与后台关键路径在桌面和移动端通过；设计 token 门禁、Vitest、ESLint、截图验收通过。
6. **文档**：`docs/reference/api-catalog.md`、`data-dictionary.md`、`database-schema.md`、`configuration-catalog.md`、`docs/architecture/`、`docs/product/feature-matrix.md`、`docs/reference/test-suite-map.md` 同步更新；`scripts/check-docs.ps1` 输出 `failures: 0`、`broken links: 0`、`broken code anchors: 0`。

## Complexity Tracking

| Complexity | Why Needed | Simpler Alternative Rejected Because |
|---|---|---|
| 自建 MySQL 任务队列 | pg-boss 依赖 PostgreSQL；要求只用 MySQL，且要保留优先级、重试、超时回收、幂等、优雅停机 | 引入第二套消息中间件或 Redis 队列违反“不新增基础设施”的约束；Spring 内存队列无法跨进程恢复 |
| 自定义无状态 MCP 适配器 | AIHOT 的 MCP 是匿名只读、无状态、`no-store`，并有固定工具集合和协议行为 | 直接引入 Spring AI MCP Server Starter 会引入额外协议协商和依赖面，难以逐项对齐 AIHOT 行为 |
| 进程内 60 天事件索引 | 归组需要快速候选召回，且决策逻辑依赖签名、硬冲突和 Union-Find，不能只靠向量库 | 只用 Qdrant 仍要在 Java 中重写全部决策逻辑；每次查 MySQL 会拖慢 worker 且难以保持确定性 |
| L0 磁盘快照 + 响应缓存 | 公开站流量主要读多写少；需要 DB 故障时仍可返回最近内容，并避免缓存延长旧内容寿命 | 只靠数据库查询无法满足缓存命中 p95 与故障降级；只靠 CDN 无法控制源站失效 |
| SEO 预渲染 | 现有 `ui/` 是 SPA，公开热点站需要搜索引擎可读的标题、描述和首屏内容 | 只做客户端渲染无法满足 SEO；另起一套 SSR 前端会破坏“并入现有前端、沿用设计系统”的决策 |
| MySQL FULLTEXT ngram | 第一版不新增搜索服务，复用现有 session search 的技术路线 | 直接引入 Lucene/Elasticsearch 增加部署和版本管理成本；当前数据规模先用 MySQL 验证 |

## Risks & Mitigations

| 风险 | 影响 | 对策 |
|---|---|---|
| 精选/归组行为漂移 | 结果与 AIHOT 差很多 | 先移植纯逻辑测试和黄金样本；P3/P4 用 Docker AIHOT 逐条 diff；阈值配置化并重新校准 |
| 换 embedding 模型后阈值失效 | 误合并/漏合并 | 不直接照搬阈值；用 100～200 对标注样本重新评测；记录模型、维度、阈值版本 |
| MySQL 队列并发/恢复 bug | 任务丢失、重复付费、永久卡住 | 状态机 + 唯一幂等键 + `FOR UPDATE SKIP LOCKED` + 超时回收 + 混沌测试 |
| 付费接口重复计费 | 成本失控 | 回执 + 尝试表 + 失败分类 + 预算事务占位；测试模拟崩溃/超时/重试 |
| MySQL FULLTEXT 排序与 AIHOT 有差异 | 搜索结果不完全一致 | 用标题优先、摘要其次、正文再次的加权查询；保留短中文词/实体别名/过载测试；不达标再评估 Lucene |
| 媒体能力不足 | AVIF/动图效果退化 | Windows 先支持 JPEG/PNG/WebP；Linux 用 libvips/ffmpeg；不引入 Node 媒体 sidecar |
| 前端 SEO 与首屏 | 搜索引擎收录差 | 内容变化触发预渲染；无头浏览器失败时保留 SPA 与基础 meta 降级 |
| 单人周期过长 | 做到一半失去动力 | 按里程碑交付可用版本；先核心闭环，再长尾；每阶段独立验收 |
| 文档与代码不同步 | 误导后续 Agent | 每阶段同步 `docs/`；收尾跑 `scripts/check-docs.ps1` |

## Out of Scope

- AIHOT 线上站专属且开源仓库没有业务代码的功能：模型榜、Codex 重置监控、主题页大事记、可安装 Agent Skill。
- AIHOT 现有历史文章、事件、报告等数据迁移。
- AIHOT 名称、Logo、域名和运营数据。
- 与热点站无关的 Cute-agent 现有 Agent 对话能力改造。
- 公网多地域部署、CDN 供应商选型和域名备案流程。

## Next Steps

1. 用户确认本计划后，运行 `$speckit-tasks` 生成可执行任务清单。
2. P0 先冻结 AIHOT 功能清单与黄金样本格式，并把 AIHOT Docker 参照环境跑通。
3. P1 优先落地 MySQL 迁移、`hotspot_job` 队列、回执/预算和 worker 角色；这些是后续所有域正确性的基础。
4. 每完成一个阶段，同步更新 `docs/` 并运行 `scripts/check-docs.ps1`，不把文档同步留到最后。
