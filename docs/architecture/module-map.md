---
title: 模块边界地图
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-23
verified_commit: working-tree
scope: Java 多模块 + ui + cute-tool + db
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 模块边界地图

> 本文基于 `docs/architecture/README.md` 的实证基线和 zread 快照重排；当前 HEAD `86e17304` 已核对 `pom.xml` 模块声明。

## 它解决什么问题

这个项目不是单体，也不是标准微服务。它的边界由“运行时职责”和“Java DDD 分层”两套切面共同决定。本文回答：有哪些顶层模块、各自允许依赖谁、哪些边界不能越界。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `pom.xml`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/cancel/ActiveAgentRunRegistry.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/execute/AgentExecuteStrategy.java`
- 关键数据表 / 事件字段：模块边界不直接绑定表；关注 `SseEmitter` 只在 trigger、domain 只依赖端口
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SpringRuntimeBoundaryTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ExecutionLedgerBoundaryTest.java`
- 已知漂移：旧文档中的 `ReactAgentExecuteStrategy` 已不存在，当前入口是 `AgentExecuteStrategy.java`。

## 运行时边界

| 运行时 | 目录 / 入口 | 职责 | 不负责 |
|---|---|---|---|
| React Workbench | `ui/` | 对话、时间线、工作区、产物预览、GenUI | 不持有执行事实真相 |
| Java Agent Runtime | `Cute-agent-*` Maven 模块 | 会话、Agent 编排、HITL、Ledger、工具调度 | 不直接渲染前端，不实现重型 Python 工具 |
| Python Tool Runtime | `cute-tool/` | DeepSearch、RAG、NL2SQL、沙箱、文档生成、文件服务 | 不拥有用户账号体系 |
| Browser Capability | Cute-BrowserStack / OpenCLI / 扩展 | 遥控本机浏览器，回传页面状态与操作结果 | 不作为持久化事实源 |
| MySQL / File Store | `db/`、`cute-data/` | 执行事实、业务数据、产物引用与文件 | 不负责业务编排 |
| Eval Service | `evals/agent/` | case、trace、评分、报告、gate | 不进入生产请求链路 |

## Java 后端模块边界

| 模块 | 依赖的内部模块 | 角色 |
|---|---|---|
| `Cute-agent-app` | case, trigger, infrastructure | 启动与装配根 |
| `Cute-agent-trigger` | api, case, types | HTTP / SSE 入口适配 |
| `Cute-agent-case` | api, domain, types | 应用服务与用例编排 |
| `Cute-agent-domain` | types | 领域模型、端口、规则 |
| `Cute-agent-infrastructure` | domain, types | 反向实现 domain Port |
| `Cute-agent-api` | 无 | 共享 API 契约 |
| `Cute-agent-types` | 无 | 通用类型 |

依赖方向：`app → trigger → case → domain → types`；`infrastructure` 反向实现领域端口。

注意：Maven `groupId = cn.bugstack.ai`，Java 包根是 `org.wwz.ai.*`；`case` 模块包名是 `org.wwz.ai.application.*`，不是 `org.wwz.ai.case.*`。

### 热点业务域（AIHOT 移植，B1 基础 + B2 内容生产 + B3 公开出口 + B4 公开阅读站 + B5 后台管理与运维恢复）

热点业务域按现有 DDD 分层放在各模块的 `hotspot` 包下，不新建独立 Maven 模块：

| 层 | 包 | 职责 |
|---|---|---|
| `types` | `org.wwz.ai.types.hotspot` | 配置、错误码、线协议枚举 |
| `domain` | `org.wwz.ai.domain.hotspot` | 领域模型、公开读取规则、时间/报告规则、端口 |
| `case` | `org.wwz.ai.application.hotspot` | 队列分发、回执预算、发布投影、审计设置、启动校验、信源采集、内容处理、事件归组、热榜与报告编排、公开查询/精选同步/RSS/Agent/MCP/发现文件编排、站点查询与预渲染任务、公开反馈提交校验/限流/截图编排、后台信源/运行/内容/归组/预算/模型/评测/反馈编排、告警、通知投递、备份清理和搜索引擎推送 |
| `infrastructure` | `org.wwz.ai.infrastructure.hotspot` | MySQL Mapper/PO、队列、Caffeine/L0 响应缓存、模型与 embedding 适配器、六类信源适配器、正文抽取与 SSRF 出站校验、图片代理与分享图、站点公开查询适配器、FULLTEXT ngram 搜索、Playwright 预渲染、反馈限流状态/封禁/记录适配器、后台聚合查询与乐观更新、mysqldump/保留策略/推送状态/Webhook 适配器 |
| `trigger` | `org.wwz.ai.trigger.http.hotspot` | 公开/后台 HTTP 入口（含 `/api/hotspot/site/**` 站点 API、`/api/hotspot/site/feedback` 与 `/api/hotspot/admin/**` 后台）与统一 Problem JSON、ETag/304、CORS、缓存头响应 |
| `api` | `org.wwz.ai.api.hotspot` | HTTP 请求/响应 DTO |
| `app` | `org.wwz.ai.config.hotspot` | 独立数据源、事务、调度与 worker 装配 |

- 公开读路径（`HotspotPublicationService`）只依赖 `HotspotPublicationRepository`，启动校验会反射检查它不持有模型/embedding 网关字段。
- B2 内容生产链路为“六类信源 → 资料判重/正文抽取/翻译 → 预筛/双评分/写作 → 事实与事件归组/综述/热度 → 日报/周报/月报”；读者读取不触发模型调用，抓取、模型调用、归组、热榜和报告由同一 Java 进程内的后台 worker 线程执行。
- 向量契约：`HotspotProperties.Embedding` 默认 `text-embedding-v4` / 256 维，`HotspotEmbeddingGateway` 把 `model` 与 `dimensions` 透传到 cute-tool `/v1/tool/embedding/text`（`dimensions=0` 表示不传维度）；返回条数或维度与契约不符时按 embedding 不可用处理，归组自动降级到文字签名路径；回执逻辑键包含维度，回放同样校验条数与维度。
- 归组主链：事实自动合并窗口 72h、灰区窗口 96h，按最多 8 个代表签名做多签名评分与 complete-link 跨事实合并（事实总跨度 ≤14 天、代表签名硬冲突阻断）；无向量时走 artifact/共享 PV + 文字相似度的稀疏回退；讨论帖信号经 `group-signal` prompt 做灰区 LLM 仲裁（`SAME_OCCURRENCE` ≥0.78、`SAME_STORY` ≥0.82，自动合并需 ≥0.886 且与次优候选 margin ≥0.06）。
- 归组一致性：`ActiveEditorialIndex.upsert` 立即重算 story core（取 core fact 的签名与向量，与 AIHOT `recomputeStoryCore` 一致）；冷启动过滤 `mention`、只跳过历史回填、排除 `composite`、`bodyHead=300`、`firstParty` 按 `tier == T1`、向量按配置模型过滤；召回上限 24 个事实 / 16 个事件核心。归组按文章串行锁，入口与落库前校验修订版本（单进程内生效，数据库层无跨实例 CAS）；预算/上游/限流/繁忙/停机异常保持 `pending` 可重试；灰区要求候选决策完整，事实灰区与故事灰区 `SAME_OCCURRENCE` 校验 `withinFactSpan`；历史稿不建事件、`unsupported` 不提供事件身份、`composite` 记录 `mention` 关联。
- 发布投影：`visibility` 按 isolated → withdrawn、人工覆盖、分析 `withdrawn`、`suppressOriginal && !title` 计算；`suppressOriginal` 按 reviewAnalysis 等待审阅、X 渠道 `summaryOnly`、人工覆盖、分析结论、旧投影回退；`bodyMode=full` 需来源允许站内全文 + `bodyStatus=ok` + 有正文（`summaryOnly` 强制摘要）；`syndicate` 需来源允许全文分发且 `bodyMode=full`；`indexable` 按公开 + 可建页 + 有摘要 + 未排除 + 精选或人工 SEO 标记；`eligible` 支持纯链接/无正文原帖；`strippedImages` 按分析结果归一化（仅摘要或隐藏原文时清空）；`searchText` 按标题/原标题/摘要/来源/展示标签/主题词生成。每事实 `seat` 按代表优先级（T1、已核实发布方、全文、分数、时间）结算，独立来源各自保留席位；`sortAt` 取事实内最早公开时间，`selectedReadyAt` 在候选阶段固化，`visibleAfter` 在精选时固化（未复刻日报覆盖判断）。
- 队列接线：`notify.selected` 在精选账本新入集时入队并由 `HotspotDeliveryService` 投递；`publication.republish-source` 由 handler 逐篇重建该信源公开投影；`events.rematch` 在归组落定后入队，按 48 小时窗口重新入队文字签名相近的未挂接讨论帖，并唤醒回复/引用该帖的讨论帖；`media.prepare` 在精选入集时预热条目卡片图与首图（`ImageProxyService.prepare`）；`content.english-demand` 仍未注册 handler（英文版按计划后置）。`HotspotWorkerSchedule` 每 5 分钟补齐丢失的归组任务并兜底发布超过 2 分钟未投影的已分析报道，每小时对齐关联事件并推送 IndexNow/百度。
- B3 公开出口为 `/api/hotspot/v1/**`、`/api/hotspot/feed*.xml`、`/api/hotspot/v1/agent/**`、`/api/hotspot/mcp`、`/api/hotspot/sitemap.xml`/`llms.txt`/`robots.txt`/`openapi-v1.json`、签名图片代理与 OG 图；HTTP/MCP/Agent/RSS 共用 `HotspotPublicQueryRepository` 的公开投影与撤回/仅摘要规则。
- B4 公开阅读站为 `/api/hotspot/site/**` 与前端 `/hotspot/**` 页面；所有站点读取都走 `HotspotPublicQueryRepository` 公开投影，不触发模型调用、归组或报告生成。
- B5 运营后台为 `/api/hotspot/admin/**` 与前端 `/workspace/hotspot/**`；复用现有 JWT + `ADMIN` 角色，覆盖信源、运行队列、内容全链路、人工纠正、预算、模型、评测和反馈。写操作在同一 `hotspotTransactionManager` 事务内落业务数据与审计；人工覆盖先写 `hotspot_editorial_override` 再重建公开投影，重跑/重分组按 `requestId` 幂等。
- B6 读者个性化与反馈：前端本地状态与主题/字体、收藏页和反馈页；后端 `POST /api/hotspot/site/feedback` 匿名提交，按 `(IP, UA 家族)` HMAC 与网络 HMAC 做每小时 3 条/20 次限流、自动封禁 1 小时和永久封禁，同内容重试返回同一 ID；截图按真实文件头识别、可解码校验并写入 `hotspot.media.cache-dir/feedback/`，后台复用 `HotspotAdminFeedbackService`。
- B5 运维恢复与 `scripts/hotspot/fake-openai/` 假模型：`HotspotAlertService` 扫描信源失败、停更、心跳、队列积压和预算耗尽；`HotspotDeliveryService` + 飞书/钉钉/日志适配器按 `(target_key, dedupe_key)` 幂等并抢短租约；`HotspotBackupJob`/`HotspotCleanupService` 负责 14 天备份与保留期清理；`HotspotDiscoveryPushService` 维护 IndexNow 指纹水位与百度配额状态；`HotspotAdminOperationsController` 暴露运维总览和受审计的手动操作。假模型服务支持确定性 chat/embedding、429/500/timeout/`accept_then_timeout` 与请求日志，供对拍和故障恢复测试复用。
- 站点搜索使用 `hotspot_search_document` 的 MySQL FULLTEXT ngram 索引，按标题 ×3、摘要 ×2、正文 ×1 加权排序；`HotspotSearchService` 限制 4 并发 + 8 排队，超限返回 `503` + `Retry-After`。
- SEO 预渲染由后台 worker 每小时 :15 执行 `HotspotPrerenderJob`，Playwright Java 把公开路由写入 `hotspot.prerender.output-dir`；失败时保留旧快照与 SPA 回退。
- 公开响应缓存是 `HotspotResponseCache`（Caffeine + 可选 L0 磁盘快照）和 `HotspotReadCache`；每条缓存保存绝对 `expiresAt`，读取只重算剩余 TTL，不延长寿命；`hotspot_cache_version` 每 1 秒轮询并清理对应 scope，轮询只更新内存版本表。L0 快照随响应保存相关版本号并在读取时校验，不扫描目录；同版本重启可复用，版本变化后旧快照不能恢复。改版前没有版本号的快照在首次版本同步后失效。
- 热点使用独立 Hikari 连接池与 `hotspotTransactionManager`；主库 `mysqlDataSource`、`sqlSessionFactory`、`sqlSessionTemplate` 标 `@Primary`，默认 `transactionManager` 交给 Spring Boot 基于主库数据源装配，避免双数据源启动时 Bean 歧义或误用热点事务。
- Java 端固定单进程：API 与 worker 同进程运行，worker 通过后台调度线程消费队列、回收租约；HTTP 请求路径只读数据库/缓存，不触发模型调用。`HotspotCacheVersionPoller` 仅读版本表并失效本地缓存。
- 读缓存不使用 Redis；多实例部署依靠 MySQL `hotspot_cache_version` 收敛本地缓存。
- `/api/hotspot/**` 非 admin 路径匿名放行，`/api/hotspot/admin/**` 走现有管理员鉴权；`/api/hotspot/ingest/items` 使用独立 Bearer 令牌、限流与事件记录，MCP 由控制器内校验 Host/Origin/请求体上限。
- 前端公开阅读站位于 `ui/src/pages/Hotspot/Public/`，路由 `/hotspot/**` 匿名访问，包含首页、全部动态、条目详情/原文、热点榜、事件、日报/周报/月报、主题、静态页与 Agent 接入页。
- 前端运营后台位于 `ui/src/pages/Hotspot/Admin/`，路由 `/workspace/hotspot/**` 由 `RequireAdmin` 保护，包含 Sources、Runs、Content、Settings 四页。
- Phase 9 效果对拍与验收：`Cute-agent-app/src/test/resources/hotspot/golden/` 固化 `golden-v1` 黄金样本（精选 120 条、关系 120 对、热度 Top 20、4 期日报、24 条公开出口），`GoldenSampleFixtureTest` 与 `HotspotCalibrationParityTest` 守卫样本结构与阈值/提示词/信源一致；`HotspotQualityEvalCli` 复用生产评分/归组逻辑调用真实模型，`HotspotRelationJudge` 提供与 AIHOT `group-pair` 一致的 pair judge，`scripts/hotspot/compare.ps1` 比较四份报告，`scripts/hotspot/load-public.js` 是 k6 公开读压测脚本。2026-12-24 有历史实跑记录（精选一致率 `0.952`、关系 macro-F1 `0.899` vs `0.898`），但报告产物未入库且黄金标签仍为 AI 初标，待复跑确认。

### 会话读路径职责（2026-12-15）

- `Cute-agent-domain/.../ledger/ExecutionLedgerQueryService.java` 暴露按 `turnId`
  直查整轮 run（`queryRunsByTurnId`）、按 `requestId` 查 run 摘要，以及按
  `childSessionId` 批量读取会话视图、直接派发和按状态拆分后台任务的端口。
- `Cute-agent-infrastructure/.../ExecutionLedgerReadRepository.java` 与
  `MyBatisTasklistPersistence.java` 把上述查询落到现有的 session/run/tool/background
  mapper；`queryDirectSubagentIds`、`querySessionViewsByIds`、
  `queryDirectSubagentDispatchesByChildSessionIds`、`findActiveBackgroundTasks...`、
  `findBackgroundTasks...ByChildSessionIds`、`findTerminalUnboundBackgroundTasks...`
  都是按边界收敛后的定向查询，不再要求调用方先拉 500 条全量再内存筛选。
- `Cute-agent-case/.../conversation/SubagentDirectoryApplicationService.java` 负责把
  运行中名册与已结束分页拆开：主会话快照只需运行中名册 + 当前行涉及的子会话条目，
  已结束页只补当前页元数据；`SessionProjectionService` 按 `requestId` / `turnId`
  直接定位轮次，不再翻页扫描最多 5000 个 run。
- `Cute-agent-domain/.../tool/workspace/WorkspaceProvider.java` 提供按层目录、
  内容下发和监听的统一端口，`LocalFsWorkspaceProvider.java` 是本地实现；
  `WorkspaceProviderRegistry` 按 `providerId` 选实现，`AgentWorkspaceController` /
  `WorkspaceFileApplicationService` 只透传查询参数，不把目录扫描逻辑上移到应用层，
  也不感知宿主机 `Path`。

## 关键不变量

1. `SseEmitter` 只出现在 `trigger`，`case` 只面向协议无关的流端口。
2. Mapper XML 只绑定 infrastructure，不允许指向 domain。
3. domain 不直接建 `OkHttpClient`，不注入 MyBatis，不调用 `SpringContextHolder.getBean`。
4. Ledger 领域服务通过 `IExecutionLedgerReadRepository` / `IExecutionLedgerWriteRepository` 访问持久化。
5. POST 提交通道与 GET SSE 观察通道解耦；GET 不创建 run。
6. 终态以账本为准，不以单条 live 帧为准。

## 已知偏差

- `RunReactLoopNode` 目前位于 `domain/agent/service/execute/react`，属于 CLAUDE.md 中“延期区仍承载主链路”的结构性技术债。
- `CuteConfig` 是 domain 内的 `@Configuration`，绑定大量 `@Value`，属于历史遗留的装配边界；旧名 `ReactorConfig` 当前代码中不存在。
- `docs/architecture/*.html/json` 图表冻结在旧代码基线，重新生成前不要当最新事实。

## 证据

- 模块依赖：`pom.xml`、`docs/architecture/README.md` 第一节。
- 边界守卫：`SpringRuntimeBoundaryTest`、`Mapper XML namespace` 扫描。
- 运行时职责：`docker-compose.yml`、`scripts/start-all.ps1`、`cute-tool/server.py`、`ui/vite.config.ts`。
- zread 线索：`6-yi-gou-duo-fu-wu-jia-gou-zong-lan.md`、`7-java-hou-duan-ddd-fen-ceng.md`。
