---
title: 测试地图
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-27
verified_commit: working-tree
scope: java + ui + python eval tests
source_zread:
supersedes:
superseded_by:
---

# 测试地图

长期记忆工具名与禁写策略（2026-12-25）：
`Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/memory/ltm/LtmForkParityWhitelistTest.java`
保护子代理策展工具白名单和 memory 写入工具名统一读取 canonical 名称。

Skill 观察文本投影（2026-12-25）：
`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolObservationFormatterTest.java` 与
`Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/factory/ToolObservationCoverageTest.java`
保护 skill_view 的投影文本及所有已装配本地工具的投影覆盖；canonical 名称与工具实现共用 `ToolNameAliases`。

JS 智能界面（cute-ui，施工中）补充（2026-12-25）：
`ui/src/lib/cuteui/*.test.ts(x)` 与 `ui/src/components/cuteui/*.test.tsx` 保护围栏流式切分、
未闭合围栏增量预览完整子树、中间坏片断保留上一版且不展示错误/不修复、编译请求错序隔离、`HtmlView` 加载遮罩、QuickJS 沙箱回滚、LRU 恢复、同消息 `useValue` 广播、注册表适配、
真实 DOM 中文输入法、宿主动作白名单、Timer 自动 tick 拒绝宿主动作、按 key 保持列表状态、
块卸载回收与并发池操作，以及 SEARCH/REPLACE 修复；
`ui/src/services/cuteUiRepair.test.ts` 保护新 `/api/agent/cuteui/repair` 请求、同源 single-flight、前端并发上限、70 秒修复等待窗口、5 秒意图查询超时和后端超时预算关系；
`ui/src/components/ChatView/layout.test.tsx` 保护主聊天页把 projection 的流式状态传到未定版 `cute-ui` 块，使增量预览与定版修复边界一致；
`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/cuteui/CuteUiIntentRepairTest.java`
保护后端 JS 修复提示词、超过 3 块补丁不截断、流式修复调用（不走非流式 `complete`）、同源 single-flight、并发上限、模型超时和降级；
`Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/agent/CuteUiRepairControllerTest.java`
保护修复请求、意图落库和重放查询的大小上限。

2026-12-26 复验补充：`ui/src/conversation/render/replayCuteUi.test.tsx` 检查流式末行到终答的 DOM 同一性，并验证历史结论区按稳定 `runId` 查询修复意图；`VirtualizedTurnList.test.ts` 保护最新一轮在运行中和完成后都留在常驻尾部、历史轮次继续虚拟化；`CuteUiMarkdown.test.tsx` 和 `compile-client.test.ts` 保护持续来包时首个在途结果可见、有效历史界面不等待查询、无效历史界面先查补丁再自动修复、实时闭合块不查历史、定版与两轮补丁校验后顺序保存；`cuteUiRepair.test.ts` 保护重复诊断合并、32 条上限、70 秒修复单次超时、5 秒意图查询超时与后端 60 秒硬超时的预算顺序；`runStatus.test.ts`、`homeState.test.ts`、`conversationProjectionSync.test.ts` 与 `CuteUiRepairControllerTest.java` 保护本地会话终态回写、跨标签页终态广播、迟到 RUNNING 防回退、64 块合并补丁落库和重放上限；`legacy-svg.test.ts`、`legacy-component.test.ts` 与 `component-registry.test.tsx` 保护 SVG 数值字符串、Badge/Tag 常见颜色名和 EntityList small/header 互斥在 Zod 校验前的安全归一化；`catalog.test.ts`、`CuteUiProtocolPromptTest.java` 保护扩展组件查询纪律、组件硬约束、`const`/`let` 位置、小首块、多独立块拆分、限制 HtmlView、禁止小写 HTML 标签和交付前自检提示；`error-message.test.ts` 保护运行时错误对象统一格式化、避免 `[object Object]`；`media.test.tsx` 保护 SearchImage 合法 URL、旧 query 占位、非法协议拒绝、加载失败占位且不发起搜索请求；`ViewTree.test.tsx` 覆盖大列表分帧和纯文字子节点校验。`GetUiComponentsToolTest.java` 覆盖空描述的 SVG 组件与部分未命中。

2026-12-26 补充：`ui/src/lib/cuteui/runtime/stream-replay.test.ts` 用分片回放保护“流式过程不产生 `useState()` 伪调用、首个完整 JSX 子树在 `const PARTS` 前出首帧、持续更新且无 `redeclaration`、同会话与新会话最终视图树一致”；`compile.test.ts` 保护 hook 补全守卫、三元 `: null` 补全与诊断文案；`sandbox.test.ts` 保护每次 load 独立顶层作用域、`preview` 占位过滤、预览状态隔离、首次加载空视图/异常回滚；`CuteUiBlock.test.tsx` 保护同代码从 preview 切定版时重新严格发布；`ViewTree.test.tsx` 保护逐节点入场动画 class、错峰序号与已有 DOM 不重挂载。

2026-12-26 交互组件扩展补充：`ui/src/lib/cuteui/components/advanced.test.tsx` 保护 26 个新增组件注册、代表性 Zod 契约与 Canvas/GraphView/VirtualTable/TreeView/DiffView 的 ViewTree 渲染；`ui/src/lib/cuteui/runtime/host-query.test.ts` 保护外部 URL 校验、拒绝非 http/内网/带凭据地址、默认不带凭据、缓存与强制刷新、响应上限、超时、取消和并发启动限流；`sandbox.test.ts` 保护 `useQuery` 请求/结果回灌/refetch 与 `useInterval` 声明/合成 tick；`message-runtime.test.ts` 保护查询结果只回灌目标块、不广播到同消息其他块；`CuteUiBlock.test.tsx` 保护查询只在定版后发起、结果只回灌当前块、隐藏页暂停计时、卸载取消请求以及 tick 不触发宿主动作。`evals/cuteui/cases.json` 扩到 37 题并覆盖 Canvas、DrawingBoard、LiveChart、VirtualTable、DragSortList、useQuery。

2026-12-27 组件收敛补充：`ui/src/lib/cuteui/component-aliases.test.tsx` 保护合并旧名的目录隔离、参数归一化和历史节点渲染；`component-registry.test.tsx` 保护正式目录，`interactive.test.tsx` / `chart-events.test.tsx` / `chart.test.ts` 保护固定的数据和事件契约；`browser-acceptance.tsx` 覆盖 34 个交互场景，并在 Chrome 亮暗主题下检查 104 个正式组件。44 题固定夹具评测全部通过。

热点（AIHOT 移植）B1 基础补充（2026-12-23）：
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotMigrationSqlTest.java`
保护三条热点迁移、49 张 `hotspot_*` 表、3 条 `ft_hotspot_search_*` ngram 索引以及
`schema.sql` 快照一致性；
`Cute-agent-domain/src/test/java/org/wwz/ai/domain/hotspot/publication/PublicationPolicyTest.java`
保护公开可见性、人工覆盖、全文许可、分发与 `suppress_original` 不变量；
`Cute-agent-case/src/test/java/org/wwz/ai/application/hotspot/job/HotspotJobDispatcherTest.java`
保护队列成功、失败重试、死信和重复 handler 拒绝；
`Cute-agent-case/src/test/java/org/wwz/ai/application/hotspot/provider/HotspotBudgetServiceTest.java`、
`Cute-agent-case/src/test/java/org/wwz/ai/application/hotspot/provider/HotspotReceiptServiceTest.java` 与
`Cute-agent-case/src/test/java/org/wwz/ai/application/hotspot/operations/HotspotStartupValidatorTest.java`
保护预算耗尽、回执重放/失败/不明放行、缺表/缺 ngram/worker 配置门禁；
`Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/hotspot/cache/HotspotReadCacheTest.java`
与 `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/hotspot/dao/typehandler/JsonValueTypeHandlerTest.java`
保护 Caffeine 失效和 JSON 标量/对象转换；
`Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/auth/HotspotAuthBoundaryTest.java`
保护公开热点路径匿名放行与 admin 路径鉴权边界。

热点（AIHOT 移植）B2 内容生产补充（2026-12-23）：
`Cute-agent-domain/src/test/java/org/wwz/ai/domain/hotspot/source/SourceConfigValidatorTest.java`
保护六类信源配置键、可替换类型与重复身份；
`Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/hotspot/source/SourceAdaptersTest.java`
保护 RSS/WebList/JsonList/X/MP/External 适配器、条件请求、付费回执接入与 SSRF 白名单；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/ContentPipelineTest.java`
保护身份判重、正文抽取清洗、翻译、预筛、双评分、写作和反幻觉；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/GroupingPolicyTest.java`
保护中英文签名、向量编码、阈值灰区、硬冲突 Union-Find 和人工覆盖；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/ContentProductionFlowTest.java`
使用 Testcontainers MySQL 8.4 验证采集→分析→归组→综述→日报完整链路；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/SourceBudgetIntegrationTest.java`
验证付费来源/模型失败、预算耗尽与回执幂等重放不重复扣费。

热点 B2 精选新增信息判断补充（2026-12-24）：
`Cute-agent-case/src/test/java/org/wwz/ai/application/hotspot/events/HotspotSelectionValueServiceTest.java`
保护精选池为空时零成本放行、同事实已有精选卡时直接放行、60 天精选召回与向量/词法双通道打分、
历史资料按原文时间归档、深度原文触发条件，以及缺字段或超长理由的模型输出直接拒绝；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotSelectionGateTest.java`
使用真实 MySQL 8.4 验证归组未完成不占精选席位、`selection_adds_value=false` 时退出精选、
人工明确选中可覆盖自动判断，以及未通过内容分析的资料不会成为精选候选。

热点工作台入口补充（2026-12-24）：
`ui/src/pages/Home/ConversationSidebar.test.tsx` 保护工作台侧栏渲染「AI热点」入口且链接到 `/hotspot`。

热点（AIHOT 移植）B3 公开出口补充（2026-12-23）：
`Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/hotspot/HotspotPublicApiContractTest.java`
覆盖公开 API v1 的字段、排序、游标分页、Problem JSON、ETag/304 与 selected 同步；
`Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/hotspot/HotspotPublicOutletsContractTest.java`
覆盖 RSS、Agent Markdown、`llms.txt`、sitemap、`robots.txt`、OpenAPI 与共享可见性；
`Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/hotspot/HotspotMcpProtocolTest.java`
覆盖 MCP `initialize` / `tools/list` / `tools/call` / `server/discover`、Host/Origin、批量拒绝、请求体上限、订阅拒绝与 `no-store`；
`Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/hotspot/HotspotMediaContractTest.java`
覆盖图片代理签名/撤回/Range/格式降级、OG 图与缓存失效；
`Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/hotspot/PublicOutletTestFixture.java`
是无数据库公开读取层测试夹具。
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/PublicOutletsConsistencyTest.java`
使用 Testcontainers MySQL 8.4 验证撤回与仅摘要状态在 API、RSS、MCP、Agent Markdown、sitemap、OG 和日报中的一致性；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/PublicCacheInvalidationTest.java`
验证 `hotspot_cache_version` 变更后缓存秒级失效且不延长绝对过期时间。
前端 Agent 接入页为 `ui/src/pages/Hotspot/Public/AgentConnect/index.tsx`（`/hotspot/agent`），当前由 `pnpm exec tsc -b` 与 `pnpm check:tokens` 验证；`ui/src/router/routes.test.ts` 保护热点路由常量与动态路径编码。

### 热点 L0 快照版本失效

`Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/hotspot/cache/HotspotResponseCacheTest.java`
使用同一临时目录和不同缓存实例，保护发布版本变化后旧 L0 快照不复活、同版本重启复用、范围与 `all` 失效、首次轮询前已恢复到内存的条目校验、无版本旧快照拒绝、损坏版本元数据拒绝、过期降级窗口以及 L0 关闭语义。

热点（AIHOT 移植）B4 公开阅读站补充（2026-12-23）：
`Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/hotspot/HotspotSiteContractTest.java`
覆盖站点 API 的字段、排序、分页、404/410、307/308、缓存头、弱 ETag/304、Markdown 导出与搜索过载；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/PublicReadingFlowTest.java`
使用 Testcontainers MySQL 8.4 验证匿名读者从首页到搜索、详情、事件、报告、主题与空状态的完整阅读链路；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/PublicReadNoModelCallTest.java`
验证全部站点 API 请求期间模型/embedding 网关调用次数为 0，并反射检查公开读取类不持有模型依赖；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotContextWiringTest.java`
保护双数据源并存时主库 `SqlSessionFactory`/`SqlSessionTemplate` 的 `@Primary` 装配，以及多构造器信源适配器能被 Spring 正常实例化；
`Cute-agent-case/src/test/java/org/wwz/ai/application/hotspot/operations/HotspotPrerenderJobTest.java`
验证预渲染任务委托与失败保留 SPA 回退；
前端 `ui/src/pages/Hotspot/Public/` 的 `Home.test.tsx`、`All.test.tsx`、`ItemDetail.test.tsx`、`StoryDetail.test.tsx`、`ReportDetail.test.tsx` 保护公开页面渲染与链接，当前由 `pnpm exec tsc -b`、`pnpm exec vitest run src/pages/Hotspot/Public` 与 `pnpm check:tokens` 验证。
`HotspotMySqlTestSupport` 使用 `Cute-agent-app/src/test/resources/hotspot-mysql/my.cnf` 覆盖 Testcontainers 默认的 16MB 缓冲池配置，避免 MySQL 8.4 全文相关度在极小缓冲池下异常。

热点（AIHOT 移植）B5 后台管理补充（2026-12-23）：
`Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/hotspot/HotspotAdminContractTest.java`
覆盖后台接口的 `Response<T>` 包装、分页、版本冲突 409、参数错误 400、任务重试、预算修改和模型切换；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotAdminSecurityTest.java`
使用 Testcontainers MySQL 8.4 验证匿名 401、非管理员 403、管理员写操作审计、过期版本冲突与有历史资料的信源禁止删除；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotAdminCorrectionFlowTest.java`
使用 Testcontainers MySQL 8.4 验证人工标题/摘要/分数覆盖不会被自动分析回写、公开投影/搜索/RSS/MCP/日报引用同步、仅摘要与撤回传播、人工归组优先、detach 清理成员关系，以及重跑/重分组同一 `requestId` 只入队一次；
`ui/src/pages/Hotspot/Admin/Admin.test.tsx` 保护 Sources/Runs/Content/Settings 的只读/编辑状态、冲突提示与 `RequireAdmin` 权限分支；`ui/src/router/routes.test.ts` 保护后台路由常量。

热点（AIHOT 移植）B5 运维与故障恢复补充（2026-12-23）：
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/JobQueueRecoveryTest.java`
保护 MySQL 任务队列的优先级、`(queue, dedupe_key)` 幂等、`SKIP LOCKED`、租约回收、退避和所有权栅栏；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/ProviderCircuitBreakerTest.java`
与 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/BudgetConcurrencyTest.java`
保护失败分类、熔断探测、服务商暂停以及并发预算占位和失败回执计数；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/ReceiptRecoveryTest.java`
保护 pending 收敛 unknown、unknown 满 30 分钟仅自动放行一次和二次 unknown 不再自动重发；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/PublicReadDegradationTest.java`
验证 MySQL 短暂不可用时返回 stale/L0 快照或 503，恢复后自动回到正常读且不触发模型调用；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/IdempotencyTest.java`
验证重复 ingest、重复任务投递、重复归组和重复回执不增加资料、事件或费用；
`Cute-agent-case/src/test/java/org/wwz/ai/application/hotspot/operations/HotspotAlertServiceTest.java`
保护信源失败、停更、心跳、积压、预算告警及首次发生时间持久化；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/NotificationDeliveryTest.java`
与 `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/hotspot/notify/WebhookNotifierTest.java`
保护通知 `(target_key, dedupe_key)` 幂等、短租约、unknown 不重发及飞书/钉钉签名请求；
`Cute-agent-case/src/test/java/org/wwz/ai/application/hotspot/operations/HotspotBackupServiceTest.java`
与 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/CleanupRetentionTest.java`
保护逻辑备份、媒体/预渲染清单、14 天本地保留以及各类历史数据保留期；
`Cute-agent-case/src/test/java/org/wwz/ai/application/hotspot/operations/HotspotDiscoveryPushServiceTest.java`
与 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/OperationsRecoveryTest.java`
保护 IndexNow 指纹水位、百度基线/配额状态、备份可恢复、清理和通知幂等；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/FaultRecoveryFlowTest.java`
使用真实 MySQL 8.4 与 `scripts/hotspot/fake-openai/server.mjs`
覆盖进程崩溃后的租约/回执恢复、MySQL 短暂不可用、模型 429/500/超时、
`accept_then_timeout` 结果不明回执和重复投递不重复付费；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/GracefulShutdownTest.java`
验证停机排空已领取任务、未完成任务回到可领取状态且旧 worker 不能重复完成副作用。

热点（AIHOT 移植）B6 读者个性化与反馈（2026-12-23）：
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/FeedbackFlowTest.java`
使用真实 MySQL 8.4 与 `MockMvc` 覆盖匿名 multipart 提交、截图落盘、HMAC 来源不落 IP、
同内容重试幂等、每小时 3 条/20 次限流与自动封禁、永久封禁 403、后台状态更新/封禁/无痕删除与审计；
前端 `ui/src/pages/Hotspot/Public/readingStore.test.ts` 覆盖收藏、已读、主题、字体、最近搜索、
草稿、导入导出校验与损坏存储回退；`ui/src/pages/Hotspot/Public/Feedback/Feedback.test.tsx`
覆盖表单/截图校验、multipart 提交、429/403/网络错误提示；`ui/src/pages/Hotspot/Public/accessibility.test.tsx`
覆盖跳转链接、语义地标、aria 属性、移动端底部 TabBar 毛玻璃材质、Apple 侧栏宽度（224px）与响应式断点，以及明暗主题统一跟随全局主题（无独立 data-hotspot-theme）、衬线字体只作用在热点作用域内。

热点（AIHOT 移植）Phase 9 效果对拍、安全与契约验收（2026-12-23）：
`Cute-agent-app/src/test/resources/hotspot/golden/` 固化 `golden-v1` 黄金样本（精选 120 条、关系 120 对、热度 Top 20、4 期日报、24 条公开出口），生成与版本约定见同目录 `README.md`，校准记录见 `CALIBRATION.md`；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/GoldenSampleFixtureTest.java`
校验样本规模、关系四分类均衡、日期合法、热度参与者和公开出口覆盖；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotCalibrationParityTest.java`
锁定精选阈值、归组阈值、热度参数、35 个提示词、`topics.json` 与 18 个信源与参照版本一致；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/SecurityHardeningTest.java`
覆盖 SSRF 内网拦截、XSS 清洗、图片代理签名篡改/过期/坏模式、反馈截图魔数与完整解码及 8 MiB 上限、ingest 令牌/413/429、MCP Host(421)/Origin(403)/超大包(413)/GET(405)、后台匿名 401/普通用户 403/管理员 200；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/PublicContractsTest.java`
汇总公开 API v1 参数校验/游标分页/ETag 304/合并 308 跳转/405、站点 API、RSS、Agent Markdown、MCP 与撤回后全部出口同步消失（撤回返回 410）。
`scripts/hotspot/build-golden.mjs` 确定性重生成黄金样本；`scripts/hotspot/compare.ps1` 以离线夹具与 AIHOT Docker 两种模式比较精选一致率、关系 macro-F1、热度 Top 20、日报规则、公开出口与模型调用隔离；`scripts/hotspot/load-public.js` 是 k6 公开读压测脚本（缓存命中/未命中、搜索 50 QPS、搜索过载 503）。2026-12-26 已完成真实模型精选/关系、实时对拍、10 分钟压测与 18 页桌面/移动截图验收；结果见下方“2026-12-26 验收补齐”。

`spec.md` FR-001～FR-060 与 SC-001～SC-012 的逐簇证据映射见 `docs/product/feature-matrix.md` 的“热点需求与成功标准证据（Phase 9）”一节；SC-002 一致率通过但召回边界差 2 个临界样本，SC-003 本轮通过，SC-004/005 因参照站数据稀疏跳过，SC-007 压测通过。

真实模型质量对拍 runner（2026-12-24）：
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotQualityEvalCli.java` 与 `HotspotQualityEvalTest.java`
在测试作用域复用 `HotspotScoringService`、`HotspotRelationJudge` 和行业提示词，读取 `MAGPIE_API_KEY` / `HOTSPOT_EVAL_*`，输出与 AIHOT `eval-selection` / `eval-relations` 兼容的报告；未设置 `HOTSPOT_QUALITY_EVAL=true` 时自动跳过，不进入默认回归。`HOTSPOT_EVAL_ONLY=relations` 或 `selection` 可只重跑单项。
`Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/events/HotspotRelationJudge.java` 按 AIHOT `group-pair` 的提示词、`pairUser` 输入格式和 JSON 字段实现 pair judge，
`Cute-agent-case/src/test/java/org/wwz/ai/application/hotspot/events/HotspotRelationJudgeTest.java` 锁定输入格式、请求参数和非法输出拒绝。
`group/hy`、4096 推理预算下 2026-12-26 复跑 120 条精选 + 120 对关系：
精选一致率 `0.962`（105 条决定性样本，≥0.95）；Java precision `1.0` / recall `0.582`，AIHOT `1.0` / `0.618`，召回相对下降 `0.036`（差 2 个临界样本）。
关系 macro-F1 AIHOT `0.893` vs Java `0.917`（差 `-0.024`，≤0.03）；同事件 precision Java `0.966` ≥ AIHOT `0.964`。
对 120 条精选样本逐条比对 `buildScoreInput` 与 `prefilterUser`，与 AIHOT 实现结果字节级一致；差异来自临界带模型采样波动。
`scripts/hotspot/compare.ps1` 已修正关系 per-class precision/recall 的分子分母口径（macro-F1 不受影响）。

热点（AIHOT 移植）2026-12-26 验收补齐：
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/BodyExtractionFallbackTest.java`
覆盖直连正文为空时 RSC Next.js Flight 正文提取、Jina Reader Markdown 回退与 X Article 解析/回退；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/QuoteTranslationBatchTest.java`
覆盖引用帖中文翻译批量缓存、原文 hash 变化失效与既有翻译复用；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotEvaluationImportTest.java`
覆盖 AIHOT/Java 评测报告格式导入 SelectBench、模型与逐案例结果落库及审计；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotAlertDeliveryTest.java`
覆盖 NOW 告警即时投递、小时级节流、恢复通知、LATER 告警等待运营日报，以及告警状态持久化；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/ContentProductionFlowTest.java`
使用真实 MySQL 8.4 覆盖精选流程与综合稿 scope 传播；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/ContentPipelineTest.java`
覆盖预筛 UNKNOWN 继续评分/入选的 `ScoringPolicy` 边界；
`Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/editorial/HotspotPromptFormat.java`
对齐 AIHOT 的预筛/评分/理解/写作输入格式（北京时间、head+tail 截断、source/material 包装、写作指令）；
`HotspotScoringService`/`HotspotAnalysisService` 对齐预筛 UNKNOWN 继续精选与写作后 relevance 归一。
2026-12-26 真实 MySQL 8.4 热点全量回归：218 用例，0 失败、0 错误、0 跳过。
实时对拍（`live-20261226-final3`）：公开出口 24/24 通过、7 项空数据跳过，公开读模型调用 0；参照站热榜/日报为空，SC-004/005 跳过。
压测（`public-load-10m.log`）：10 分钟 50 QPS + 1 分钟 200 QPS 搜索过载，42,006 请求 0 失败；cache/detail/miss/search p95 分别为 13.55/13.66/16.2/12.76ms，`search_unexpected_rate=0`。
截图验收：18 个公开页面 × 桌面/移动共 36 张 PNG；`/workspace/hotspot` 需管理员登录，截图落在登录页。

热点（AIHOT 移植）向量契约与归组主链对齐（2026-12-25）：
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/GroupingPolicyTest.java`
新增 72h 自动 / 96h 灰区窗口、无向量稀疏灰区、多签名 complete-link 阻断、多事实兼容目标、讨论帖无向量灰区与讨论帖自动合并 margin 用例；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotSignalGroupingTest.java`
覆盖讨论帖灰区接受/拒绝、高置信自动不调模型与无向量必走灰区；
`Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/hotspot/provider/HotspotEmbeddingGatewayTest.java`
覆盖请求携带 `model`/`dimensions`、拒绝 1024 维返回、显式模型覆盖与 `dimensions=0` 不传维度并接受模型默认维度；
`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/dataagent/EmbeddingServiceProxyTest.java`
与 `cute-tool/tests/test_embedding_proxy.py`
覆盖 embedding 代理的 `model`/`dimensions` 透传、未设置时不发送以及单次覆盖。

热点向量对拍与灰区提示词补齐（2026-12-26）：
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotEmbeddingTextParityTest.java`
锁定报道与讨论帖 embedding 输入文本、英文原标题保留及 surrogate pair 安全截断；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotGrayPromptParityTest.java`
锁定灰区仲裁的候选/新报道文本格式、已有报道数、事实要素与适用条件；
真实 `text-embedding-v4` 对拍：7 篇文章 7/7 完成归组，7 条 `text_hash` 与 `vec_i8` 字节完全一致，7×7 cosine 矩阵逐元素最大差为 `0`；
受控到达顺序下 GPT-5.4 三篇同事实、Claude Opus 两篇同故事、NVIDIA 独立、综合稿 `roundup`，最终事件成员与 AIHOT 一致；
综合稿候选分统一为 `0.8`，召回补齐时间衰减、artifact/slot 命中加权、story core 稀疏回退，灰区提示词改为与 AIHOT 相同的报道描述文本。

热点归组与发布投影修复补充（2026-12-25）：
`ActiveEditorialIndex` 的 `upsert` 立即重算 story core、冷启动过滤 `mention`/历史回填/`bodyHead=300`/`firstParty=T1`；
`HotspotGroupingService` 按文章串行锁并在提交前校验修订、预算/上游/限流/繁忙/停机异常保持 `pending`、
历史稿不建事件、`unsupported` 不提供身份、`composite` 记录 `mention`、灰区校验决策完整与 `withinFactSpan`、
召回上限 24 事实/16 事件、讨论帖参与来源键去掉 owner 回退；
`HotspotPublicationService` 对齐 `bodyMode`/`syndicate`/`indexable`/`visibleAfter`/`firstParty`；
`notify.selected` 接入精选账本，`publication.republish-source` 注册 handler。

热点发布投影、公开视图与归组合并补齐（2026-12-25，worktree `hotspot/parity-fix`）：
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotPublicationProjectionTest.java`
锁定撤回/仅摘要仍 eligible+selected+seat 但不可索引、搜索文档仅在 eligible 时写入、`visibleAfter` 保留既有时间并按 ledger 历史与当日日报覆盖判断、每事实席位结算、重建前锁定文章与事实行、显式空分数覆盖；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotSelectedSyncTest.java`
锁定公开精选在 `visible_after` 未到、尚未占 seat 时仍进入同步账本，`backfill` 只入账不推送，取消精选时写 remove；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/NotifySelectedJobHandlerTest.java`
锁定精选推送的 `silent`、回填、超过 12 小时、非一手来源和纯链接内容跳过规则；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotAdminContentServiceTest.java`
锁定人工内容纠正后入队事件综述，仅分类/标签纠正不触发综述重算，SEO 标记前锁文章行并重建发布投影，覆盖显式 `score: null` 保留与非空字段拒绝 null；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotMediaRevocationServiceTest.java`
锁定停止展示且无其他文章展示的媒体会写入 60 天撤回、共享媒体不撤回、重新展示会清除撤回标记、剥离图片不进入展示记录；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotMediaUrlsTest.java`
锁定正文/封面/X 媒体提取、1×1 跟踪像素与追踪域名过滤、全文/仅帖媒体差异；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotPublicViewsTest.java`
锁定 X 帖展示条件、Markdown 可用性、未核实图片剥离、文本转 HTML 与中文判断；
`HotspotPublicationService` 对齐 AIHOT `publish.ts` 的 `eligible`/`visibility` 解耦、投影变更才递增 revision、仅摘要/隐藏原文视图、`visibleAfter` 口径与搜索文档条件；
`HotspotPublicViews` 统一公开详情/正文/Markdown/列表视图；
`HotspotEventRepositoryAdapter` 的 `mergeStory`/`mergeFactInto` 对齐原版锁顺序、`INSERT IGNORE` 信号迁移、别名扁平化、跨事件只迁移被移动证据，并在合并后由 `HotspotGroupingService`/`HotspotGroupingCorrectionService` 重投影受影响文章；
`ImageProxyService` 改用 `HotspotHttpClient` 做逐跳 SSRF 校验，`prepare` 写缓存后再次检查撤回状态。

热点通知、综述门控与媒体展示补充（2026-12-26，worktree `hotspot/parity-fix`）：
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotDigestGateTest.java`
锁定 `corrected` 时已有综述立即重写（延迟 0）、首次多来源在纠正场景不等待 10 分钟、普通首次多来源仍去抖 600 秒；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotReportNotifyServiceTest.java`
锁定到期日报以交互卡片推送到 `feishu-reports`、不补推目标启用前创建的期次、超长日报按飞书 20KB 限制拆卡且最后一段保留报告级去重键；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/NotifySelectedJobHandlerTest.java`
新增断言锁定精选推送使用 `purpose=content` 以命中默认内容通知目标；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotAdminContentServiceTest.java`
新增用例锁定人工纠正拒绝超长标题和超过 20 个标签；
`HotspotPublicationService` 的媒体展示按原版 `showsPost` 判断，`hotspot.x-post-is-full-text` 默认 `true`；
`HotspotAdminSettingsService` 的默认通知目标补充 `config_ref` 与说明，并新增 `feishu-reports`（`purpose=report`），启停时把 `config_ref`/`note` 落库。
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotSourceCadenceTest.java`
锁定自适应抓取间隔（T1 直连 10 分钟、普通 RSS 按产出入档、热信号休眠 360 分钟、30 天休眠 1440 分钟、Jina 列表 120 分钟、官方发布方保持 60 分钟）、抓取成功按配置间隔排程、预算失败 15 分钟且不累加失败数、普通失败按原版公式退避且连续 5 次进入 `failing`。

热点边界行为补齐（2026-12-26，worktree `hotspot/parity-fix`）：
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotSignalGroupingTest.java`
新增 Tier0 X 回复直接 `signal-native` 挂接（不调用向量/模型）、预筛拒绝不调用向量/模型并留在等待环、10 个灰区讨论帖并发共享一次批量模型调用；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotRelatedStoryServiceTest.java`
锁定新 verdict（`same-fact`/`same-url`/`new-fact-in-story`/`new-story`）建立双向关联，旧 verdict 不再计入；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotOpsServicesTest.java`
锁定运营日报只发送 `later` 级告警、信源周报格式、反馈转发成功写 `forwarded_at` 与失败写 `forward_error`；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotDailyReportServiceTest.java`
锁定同事件内官方发布证据把 lead 分类对齐到 release 栏目、写入 `release:true` 并计入 `modelsReleased`；
`Cute-agent-domain/src/test/java/org/wwz/ai/domain/hotspot/publication/PublicationPolicyTest.java`
锁定 `suppress_original` 不变量仍拒绝非法状态，同时允许 `withdrawn` 与 `eligible` 并存（与 AIHOT `eligible`/`visibility` 解耦一致）；
`Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/hotspot/source/SourceAdaptersTest.java`
锁定 X 搜索适配器写入 `authorUserId`、`replyTo` 与引用帖 `authorUserId`；
`Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotSourceCadenceTest.java`
新增采集成功后从本账号帖子学习 `config.xUserId` 的断言；
`ui/src/pages/Hotspot/Public/Home/Home.test.tsx`
更新为断言阅读组折叠按钮（“N 条进展”“另外 N 家也报道了”），补充报道改为展开后按需加载。

工具入参契约补充（2026-12-15）：
`Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/contract/ToolInputSchemaValidatorTest.java`
保护入参 schema 的必填/类型/枚举/嵌套对象校验、数字与布尔字符串兼容、可选 `null` 视为未提供、
取值边界只在完整校验时生效，以及别名补写“当前参数优先、不修改原表”；
`Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolInputValidationPipelineTest.java`
保护执行管线：缺必填/错类型/坏 JSON 返回结构化 `invalid_arguments` 且不进入 `execute`、
旧别名进入工具前完成归一、工具声明的语义校验器生效；
`ToolContractCoverageTest.java` 继续锁定契约完整性，`ToolOutputSchemaTest.java` 锁定输出 schema。

单轮只读展示回放补充（2026-12-15）：
`Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/ConversationTurnReplayApplicationServiceTest.java`
保护根轮次 + 两层子 Agent 树装配、缺失子会话显式标记、冷读只保留目标 `turnId`
并保留 HITL 续跑 run；`Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/agent/AgentConversationProjectionControllerReplayTest.java`
保护回放接口成功返回、轮次不存在与协议不兼容时不查账本；
`ui/src/conversation/replay/replayScript.test.ts` 保护回放树归一化、有限文本分块、
工具运行态到终态、HITL 等待态到答案、子 Agent 触发偏移与最终快照收敛；
`ui/src/conversation/replay/replayProjection.test.ts` 保护本地回放投影复用真实归约、
最终行严格一致、不污染全局 store 且同会话实例互相隔离；
`ui/src/conversation/render/ConversationTurnView.test.tsx`、
`ui/src/components/Dialogue/AgentDetailPanel.test.tsx`、
`MessageToolbar.test.tsx`、`ConclusionSection.test.tsx` 保护回放入口、同一组件树渲染、
回放子会话投影注入、缺失子会话占位与同会话其他轮次不串用回放数据。

Agent Window 池与 Window 1:N Session 补充（2026-12-14）：`Cute-BrowserStack/BrowserSkill/apps/extension/src/session-manager/__tests__/manager.test.ts` 的 `SessionManager pooled windows` 保护默认窗口复用、同窗口多标签组、`stop` 保留共享窗口、命名窗口幂等、`session_window_mismatch`、窗口上限和用户关窗释放全部 Session；`Cute-BrowserStack/BrowserSkill/apps/extension/src/session-manager/__tests__/agent-window-pool.browser.test.ts` 在真实 Chrome（`BSK_WINDOW_POOL_CHROME`）保护默认窗口三 Session/三标签组、命名窗口、stop 保留与复用、用户关窗释放和 `per-session` 回滚；`Cute-BrowserStack/BrowserSkill/apps/extension/src/tools/__tests__/session.test.ts` 保护默认窗口最后一个 Session 保留空白首页并复用、命名窗口最后一个 Session 关闭；`Cute-BrowserStack/BrowserSkill/apps/extension/src/session-manager/__tests__/event-handler.test.ts` 保护空的可复用窗口被用户关闭后注销；`Cute-BrowserStack/BrowserSkill/apps/extension/src/tools/__tests__/window.test.ts` 保护 `window create/list/close`；`Cute-BrowserStack/adapter-host/src/bsk-cli.test.ts` 保护 `session start` 已删除以及 `window create/list/close` 的 wire 形状；`Cute-BrowserStack/adapter-host/src/bsk/local/cli-local.integration.test.ts` 保护 local 传输首条 session 命令自动补建；`Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/browser/bsk/BskCliRelayTest.java` 保护 `tool.session_ensure` 记账和 `window_name` / `tab_group_id` 透出。

交付文件重复卡补充：`Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/ConversationRowMapperTest.java` 保护 `run_sql` 等文件类工具的子 artifact 目录行不再落成独立时间线卡。

会话级名册与后台结果轮补充（2026-12-14）：`Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/SubagentDirectoryApplicationServiceTest.java` 保护直接子会话/后台任务/派发工具三源身份合并、无 child session 的稳定后台任务、迟到 progress 不回退终态、查询失败保留上次名册并标记 degraded、cursor 严格使用 SQL 排序键与 revision 幂等；`ConversationProtocolVersionTest.java` 保护协议 3.0 兼容与 2.0 拒绝；`SessionProjectionTest.java` / `SessionProjectionServiceTest.java` / `ConversationLiveProjectorTest.java` 保护会话级 `subagents/backgroundWorks` 不随 `syncState/mergeRows/tailRuns` 丢失、生命周期帧同流刷新名册、`backgroundResult` typed origin/originMeta 且零 userInput、显式 turnId 优先于 `resume_` 前缀；`ConversationRowPayloadWireTest.java` / `ConversationRowContractTest.java` 保护 wire 封闭字段、协议 3.0 与 `closed/conclusionRowId/origin/originMeta` 保留；`ui/src/components/ChatView/SubAgentsPanel.test.tsx` 保护空名册仍渲染树按钮、服务端 running roster 优先与 degraded 提示重试；`ui/src/utils/chat/subAgentRoster.test.ts` 保护名册最小身份占位与投影校正；`ui/src/conversation/protocol/rows.test.ts` / `conversationProjectionStore.test.ts` / `ConversationTurnView.test.tsx` 保护 typed roster/backgroundWorks 归一化、行合并保留会话状态、`backgroundResult` 不画用户气泡；`ui/src/conversation/data/sessionConnection.test.ts` 保护 2.0 旧协议被门禁拒绝；`ui/src/conversation/data/optimisticCommands.test.ts` 与 `ui/src/utils/conversationHistory.controlShell.test.ts` 保护临时行使用当前协议版本、typed origin 优先于旧 runKind 兜底。

Inbox 重试状态机补充：`Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/inbox/SessionInboxMapperWakeTest.java` 保护 claim 递增尝试次数、失败退避、超上限进入 `FAILED`、用户重试，以及 Stop 后继续会重置尝试预算与旧退避；`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SessionInboxMapperIntegrationTest.java` 保护已接管 `CLAIMED` 消息退出待处理队列、释放后重新出现；`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/inbox/SessionInboxItemQueueVisibilityTest.java` 保护 `isQueueVisible` 与 `isOutstanding` 的语义差异；`Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/run/SessionInboxWakeAdapterTest.java` 保护唤醒收口不再无条件把 claim 放回 `PENDING`；`Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/run/SessionInboxQueueEditTest.java` 保护 `FAILED` 重试入口；`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/execute/ReactTurnCloseSupportTest.java` 保护失败/停止收口分别走重试与 `HELD`；`ui/src/components/ChatView/pendingTurn.test.ts` 保护提交快照优先、同 requestId 退场、运行中同文本去重与续跑不新开占位轮。

LLM fallback 与诊断降噪补充：`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/LlmModelCatalogTest.java` 保护无显式备用模型时用其他可出站模型补齐 fallback 链，并优先不同 `apiId`；`Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/llm/LlmPromptObservabilityWarningDedupTest.java` 保护每会话首次调用是 warmup、没有稳定前缀的调用不参与 cache 健康判断。

BSK 与 JDBC 边界补充：`Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/browser/bsk/BskDialogOperationsTest.java` 保护缺失 `session_id` / `operation_id` 的 `dialog.changed` 事件被忽略而不抛空指针；`BskCliRelayTest.dialogChangedWithoutOperationIdIsIgnoredWithoutDroppingRelay` 保护畸形事件不会拖垮扩展连接；`Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/dataquery/jdbc/JdbcConnectionConfigTest.java` 保护 Hikari 默认时序合理且 keepAliveTime 小于 maxLifetime。

## 第十一轮审计补充

第十二轮补充：`ui/src/events/sessionEvents.test.ts` 保护前端会话 wake 事件广播与取消订阅；`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ShellAndWebSearchToolTest.java` 保护 WebSearch provider 顺序与 Grok 引用解析。

第十四轮补充：`evals/agent/tests/test_semantic_judge_contract.py` 同时作为 Judge Benchmark、轨迹质量 Judge 与评测运维契约的保护测试入口。

第十五轮补充：`Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionTruthfulnessTest.java` 保护工具失败判定；`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentStateIsolationTest.java` 与 `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceReadStateCrossTurnTest.java` 保护 Agent 级状态隔离。

第十六轮补充：`cute-tool/tests/test_workspace_mirror.py` 与 `cute-tool/tests/test_bash_sandbox.py` 保护 E2B 会话同步和沙箱生命周期；`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/llm/LlmInvocationLedgerTest.java` 保护计时与账本收口；`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ExecutionLedgerQueryServiceTest.java` 与 `ui/src/components/ChatView/useConversationStream.test.ts` 保护上下文用量聚合与前端消费。

第十七轮补充：`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/ExecutionLedgerQueryServiceBatchStatusTest.java` 保护会话树批量状态查询不产生 N+1；`ui/src/conversation/data/conversationProjectionStore.test.ts`、`ui/src/conversation/render/ConversationTurnView.test.tsx` 保护运行中历史、实时与预览轨迹合并；`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/LlmFailureClassifierTest.java` 与 `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/LlmUserFacingErrorTest.java` 保护 LLM 失败分类和中文提示；`cute-tool/tests/test_web_fetcher.py` 与 `cute-tool/tests/test_web_fetch_api.py` 保护 WebFetch 结构化错误码。

第十八轮补充：`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/FeaturedConversationPublicQueryApplicationServiceTest.java` 保护精选 replay 的上线状态和 session 归属；`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentBrowserSessionServiceTest.java` 保护 Kernel 浏览器会话隔离和凭证脱敏；续跑身份判断与回放 ID 收集现由 `ui/src/conversation/render/buildTurnRenderUnits.test.ts` 保护（原 `turnGroups.test.ts` 已删除）；`run-junit.sh` 是根 pom 字面量跳测时的 Java 单类直跑入口。

第十九轮补充：`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/canvas/CanvasPublishToolTest.java`、`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/canvas/CanvasPublishArgSalvageTest.java` 与 `ui/src/conversation/render/toolCardModel.test.ts` 保护 HTML 画布发布（原 `toolCalls.test.ts` 已删除）；`ui/src/lib/openui/repairIntent.test.ts` 保护 OpenUI 意图修复执行器；`ui/src/components/GeneralInput/useComposerModelCatalog.test.ts` 保护输入框模型选择与思考能力推断。

第二十轮补充：`cute-tool/tests/test_script_runner.py` 保护 Skill 脚本隔离执行、产物上传与会话工作区边界；`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/planmode/TaskStopScopeTest.java`、`RunControlCancellationChainTest.java` 与 `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentControlIsolationTest.java` 保护 TaskStop 取消范围；`evals/agent/tests/test_workbuddybench_docker_runner.py` 保护 Docker 验证器；`ui/src/components/GeneralInput/uploadQueue.test.ts` 保护附件上传状态机。

第二十一轮补充：`cute-tool/tests/test_sandbox_backend_config.py` 与 `cute-tool/tests/test_e2b_desktop_startup_diagnostics.py` 保护 E2B Desktop 启动诊断；`cute-tool/tests/test_mineru_client.py`、`test_pdf_parser_mineru_flow.py` 与 `test_paddle_ocr.py` 保护 MRAG 外部解析服务。

第二十二轮补充：`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/DefaultSkillRegistrySnapshotTest.java` 保护 Skill 发现快照；`Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceStructuredPatchTest.java` 与 `ui/src/components/Dialogue/tools/toolDiff.test.ts` 保护 workspace_edit diff 生成与渲染（旧 `UnifiedDiffBuilderTest` 已随 `UnifiedDiffBuilder` 退役删除）；`Cute-agent-case/src/test/java/org/wwz/ai/application/catalog/mcp/McpPromptApplicationServiceTest.java` 与 `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/admin/McpPromptAdminControllerTest.java` 保护 MCP Prompt 目录与参数校验。PR OpenCodeReview 与共享 OkHttp 容量没有独立单测，验收入口分别是 Actions 运行日志和 Actuator 指标。

上下文用量分项补充：`Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/llm/ContextUsageEstimatorTest.java` 保护中文加权、技能/meta/messages 切分和 `used = prompt + completion`；`ui/src/components/GeneralInput/contextMeterModel.test.ts` 保护字符百分比、`used` 优先级和 `reply` 段不重复计数；`ui/src/components/ChatView/useConversationStream.test.ts` 保护实测帧透传 `completionTokens` 与 `breakdown`。

US6 队列补充：`Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/run/SessionInboxWakePortProxyTest.java` 保护惰性唤醒代理对 `resumeHeld` 的委托（漏委托会让“继续”退化成被暂停挡回的 `onInboxChanged`）；`Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/ConversationLiveProjectorTest.java` 的 `liveWakeFrameAdvancesSessionStatusAndLatestRun` 保护活投影在新 run / wake 帧到达时推进会话级 `status/latestRequestId`。

终答身份补充：`Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/ConversationRowMapperTest.java` 的 `demotesEarlierRunFinalWhenTurnContinues`、`ConversationLiveProjectorTest#continuationRunReopensSettledTurnHeader` 保护 `turnHeader.closed/conclusionRowId` 的实时收口与续跑降级；`SessionProjectionServiceTest#coldReplayKeepsSingleTurnConclusionAcrossContinuationRuns` 保护冷回放只保留一个终答、`summaryDetailKeepsOnlyInputAndFinalAnswerAndTurnRowsRestoresTrajectory` 保护 summary 首屏；`ui/src/conversation/render/ConversationTurnView.test.tsx` 的 `trusts the server closed flag over the last final row`、`uses the server conclusion row identity`、`does not raise a final row that is followed by a later run card` 保护前端只读收口事实、不自行提升终答。

渲染身份与增量合并补充（2026-12-09）：`ui/src/conversation/render/buildTurnRenderUnits.test.ts` 保护轮次身份复用（revision 相同返回同一 unit、只替换发生变化的轮次）；`ui/src/conversation/data/conversationProjectionStore.test.ts` 保护快照复用未变化行对象、`applyDeltas` 只提交一次、跳号批次整批拒绝；`ui/src/conversation/data/sessionConnection.test.ts` 保护 16ms 增量合并窗口与跳号立即重连；`ui/src/components/Dialogue/tools/ToolGroup.test.tsx` 保护收起组不挂载 children。

FR-033 指标补充：`Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/conversation/ConversationProjectionMetricsTest.java` 保护 case 遥测事件到 Micrometer 计数器名与 `reason` 标签的映射。

队列编辑补充：`Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/run/SessionInboxQueueEditTest.java` 保护“编辑返回完整 payload 文本并取消原项”和“CLAIMED 项不可编辑且不取消”；真实浏览器验收确认输入框收到完整文本、队列条消失。

运行中指导占位补充：`ui/src/conversation/data/optimisticCommands.test.ts` 保护临时行生成、按 runId/turnId 回收、队列项 `clientMessageId`/`itemId` 回收和停止收敛；`ui/src/conversation/data/conversationProjectionStore.test.ts` 保护乐观命令保留原始 `createdAt`、会话状态 delta 广播与淘汰清理；`ui/src/conversation/protocol/rows.test.ts` 保护 `sourceCommandId` / `provisional` 归一化与 `inputRouting` 安全兜底。`useConversationStream` 的 guidance/held/inject 终态统一走 `settleOptimisticCommand` 收口，避免残留假运行轮。

刷新与草稿补充：`ui/src/pages/Home/conversationDraftStorage.test.ts` 保护会话草稿按账号+产品 scope 写入/读取与清空；`ui/src/components/ChatView/SessionQueueBar.test.tsx` 保护队列折叠摘要展示全部 HELD 项；`ui/src/utils/chat/subAgentRoster.test.ts` 保护子 Agent 计数以服务端 `subagents` 投影为准并校正运行态。

第二十三轮补充：`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/channel/ChannelTerminalPushReplyTest.java`、`Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/channel/policy/ChannelUrlPolicyTest.java` 与 `ChannelAttachmentFormatterTest.java` 保护渠道终答直推、链接策略和附件段落；`ui/src/components/ActionPanel/fileContentRender.test.ts` 与 `tableFileSize.test.ts` 保护统一文件预览分派和有界渲染；`cute-tool/tests/test_auto_analysis_report.py`、`test_analysis_fc_stream.py`、`test_analysis_fc_extract_code.py` 与 `test_analysis_ops.py` 保护 auto_analysis 协议；`ui/src/components/agentTree/agentTreeLayout.test.ts` 与 `agentTreeOutline.test.ts` 保护 Agent 树布局、根优先阅读顺序和摘要。

第四十轮补充（2026-12-17）：`ui/src/components/agentTree/agentTreeLayout.test.ts` 追加根到叶的节点顺序断言，保护 Agent 树先展示根再展示子会话；`ui/src/components/TaskReview/TaskReviewReport.test.tsx` 保护 tree 范围按 `subject.sessions` / `subject.runCount` 展示，不再把整树误标成 1 个 Run；`ui/src/components/ChatView/SubAgentsPanel.test.tsx` 与 `ui/src/components/ChatView/layout.test.tsx` 保护智能体浮层收起和回放控制条不被遮挡。

桌面控制去重补充（2026-12-19）：`Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/ConversationLiveProjectorTest.java` 的 `desktopControlHitlReplacesRunningRequestDesktopControlToolRow` 保护 HITL 让出后移除被取代的运行工具行；`ui/src/conversation/render/ConversationRowView.test.tsx` 保护时间线桌面控制行只渲染只读紧凑工具行、不出现操作按钮；`ui/src/components/ChatView/layout.test.tsx` 保护桌面控制完整卡片只在 dock 出现一次，并保留关闭桌面预览 tab 的事件链路。

资源模板补充（2026-12-18）：`Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistryResourceTemplateTest.java` 保护 `resources/templates/list` 分页发现、无 resources 能力跳过、失败降级、刷新替换与禁用清理；`Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/common/mcp/ListMcpResourceTemplatesToolTest.java` 保护模型工具全局/单服务过滤、100 条截断、空结果与错误脱敏；`ToolObservationFormatterTest` 与 `ToolDisplayProjectorTest` 保护模板列表的紧凑观察文本和 `list` 卡片投影；`AgentToolCollectionFactoryTest` 保护工具注册和 PlanSolve 兜底白名单。

第二十四轮补充：`Cute-agent-app/src/test/java/org/wwz/ai/test/application/auth/AuthApplicationServiceTest.java` 保护 refresh token 轮换与会话撤销；`evals/agent/tests/test_experiment.py` 与 `test_ab_runner.py` 保护实验指纹和 Cell 重试；`Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/mcp/registry/McpCooldownProbeSchedulerTest.java` 与 `McpRegistryCooldownProbeTest.java` 保护 MCP 冷却探测与被动预热跳过冷却服务；`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/DigitalEmployeePromptFormattingTest.java` 与 `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/AgentPromptContractStripTest.java` 保护提示词装配；`cute-tool/tests/test_e2b_session_sync_security.py` 与两个 `cute-tool/scripts/verify_e2b_session_context*.py` 保护 E2B 会话隔离。

第二十五轮补充：`Cute-agent-case/src/test/java/org/wwz/ai/application/agent/askuser/AskUserResumeApplicationServiceTest.java` 保护 MCP InputRequired 的隐藏快照、observation 替换和 fail-closed；`Cute-agent-case/src/test/java/org/wwz/ai/application/catalog/model/ModelConfigApplicationServiceTest.java` 保护连接测试与 Responses probe 持久化边界；评测 CI 没有独立单测，验收入口是三个 workflow 运行日志与上传的 `.eval-runs/` 证据。

第二十六轮补充：`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/RunBudgetFinalizationTest.java` 保护共享预算、工具硬门禁与最终答案预留；`evals/agent/tests/test_cache_efficiency_metrics.py` 保护 Trace 1.1 缓存效率口径；`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/yield/PendingYieldToolCallsTest.java` 保护 HITL 让出 tool_call 配对；`Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/browser/bsk/BskAuthSubProtocolInterceptorTest.java` 与 `BskHandshakeGatewayTest.java` 保护浏览器配对凭证链路。

第二十七轮补充：`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/HostCliPolicyTest.java` 与 `ShellAndWebSearchToolTest.java` 保护宿主 CLI 白名单、社交只读与远端 WebSearch 边界；`evals/agent/tests/test_codex_adapter.py` 与 `test_compare_runner.py` 保护对照评测运行器；`ui/src/lib/webElementPicker/pickerScript.test.ts` 保护网页元素拾取脚本；启动装配没有独立单测，验收入口是启动日志与部署配置。

第二十八轮补充：`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/tasklist/SessionNotificationHubCleanupTest.java` 保护后台通知队列清理；`LlmModelFallbackChainTest.java`、`LlmRequestRetryTest.java`、`LlmRequestRetryCancellationTest.java` 与 `LlmFailureClassifierTest.java` 保护 LLM 三层恢复链；`test_compactbench_adapter.py`、`test_longmemeval_adapter.py` 与 `test_memoryagentbench_adapter.py` 保护连续性与记忆评测适配器。

第二十九轮补充：`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/BoundedVirtualThreadExecutorTest.java` 保护有界执行器的许可、拒绝与取消；子 Agent 定义管理没有独立单测，验收入口是管理接口与 reload 数量；`evals/agent/tests/test_trace_tools.py` 保护 badcase 草稿、审批与回放；`evals/agent/tests/test_internal_suites.py` 保护第三方评分器归一化。

第三十轮补充：`cute-tool/tests/test_ci_agent_permission_recovery.py` 保护代码解释器权限拒绝后的自修复；`cute-tool/tests/test_deepsearch_iterative_flow.py` 保护 DeepSearch 多轮 review、search、edit 与停止原因；`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/execute/ReactTurnCloseSupportTest.java` 保护成功收口顺序、失败收口、Inbox 释放与通知结算。会话内追问与 Todo 展示的验收入口是前端 session 与 task 相关测试集合。

第三十一轮补充：`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/PlanSolveStep2ReactPathTest.java`、`PlanSolveExecutionLedgerIntegrationTest.java`、`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/PlanSolvePromptOrchestrationTest.java` 与 `PrepareAgentContextAssemblyTest.java` 保护 PlanSolve 执行树；`AgentStreamAccumulatorTest.java`、`AgentStreamAccumulatorSubTaskTest.java` 与 `StreamResponseHandlerAccumulatorTest.java` 保护流聚合；`ToolBatchRunnerTest.java`、`ToolExecutionPipelineYieldBatchTest.java` 与 `ToolExecutionPipelineCancellationTest.java` 保护批次并发与让出隔离；`ToolCallEventEmitterProgressTest.java` 保护 MCP 进度事件；`BrowserRelayCommandPolicyTest.java` 保护浏览器命令白名单与超时；`SessionSearchToolTest.java`、`WorkingMemorySessionSearchServiceTest.java`、`WorkingMemorySessionSearchTermBatchTest.java` 与 `SessionSearchServiceDefaultAdapterTest.java` 保护 session_search 契约。

第三十二轮补充：`SkillThreatScannerTest.java`、`SkillInstallPolicyTest.java` 与 `SkillPathGuardTest.java` 保护 Skill 导入安全；`TokenCounterTest.java`、`ToolDefinitionCacheTest.java`、`ToolSchemaNormalizerTest.java` 与 `SpringAiResponsesOptionsMapperTest.java` 保护 token 估算、工具 schema 缓存与不完整 schema 告警按 `toolName + 完整 stableSchema` 时间窗去重（`schemaFp` 仅用于日志展示）；`StatelessToolSharingTest.java` 保护 BaseTool 并发无状态；`WorkingMemoryProjectorProviderStateTest.java` 与 `SessionWorkingMemoryProviderStateIsolationTest.java` 保护 provider state 隔离；BSK `/authorize` 验收入口是 `BskAuthSubProtocolInterceptorTest.java`、`BskHandshakeGatewayTest.java` 与 `BskSubProtocolHandshakeHandlerTest.java`。

第三十三轮补充：`test_docread_path_security.py` 与 `test_docread_smoke.py` 保护图片 OCR 的输入路径边界、扩展名校验和 mock 后端；CSV/Excel/HTML/Word/PDF 文档读取工具已退役，对应读写边界测试一并删除；`ContextTokenTrackerTest.java`、`ContextTokenTrackerAnchorTest.java`、`ReasoningContentExtractorTest.java` 与 `LlmPromptRequestSnapshotSupportTest.java` 保护 prompt 冻结与推理拆分；`MultiModalAgentToolTest.java` 与 `CuteConfigMultiModalAgentTest.java` 保护远端流式检索；`DataQuerySqlParserTest.java`、`SqlParserUtilsTest.java`、`SqlParserUtilsSubqueryFromTest.java`、`TextEmbeddingServiceNullTextTest.java` 与 `HttpTextEmbeddingAdapterTest.java` 保护 DataQuery 基础设施边界。

第三十四轮补充：工作区浏览工具由 `AbstractWorkspacePathToolTest.java`、`WorkspaceFileAccessToolTest.java`、`WorkspaceListDepthBoundaryTest.java`、`WorkspaceReadToolRelativePathTest.java`、`WorkspacePathsTest.java` 与 `WorkspaceRootLineageTest.java` 保护；活跃 Run 与后台任务由 `ActiveAgentRunRegistryTest.java`、`RunCancellationAbortTest.java`、`AgentRunInjectDegradeTest.java` 与 `SubAgentTreeQuotaTest.java` 保护；会话行投影由 `SessionProjectionServiceTest.java`、`ConversationLiveProjectorTest.java` 与 `conversationProjectionStore.test.ts` 保护；出站 URL 由 `OutboundUrlGuardTest.java` 与 `OutboundUrlGuardPinnedFetchTest.java` 保护；SSE 生命周期由 `SseEmitterAgentSessionStreamTest.java` 保护；工具入参由 `ToolArgsSecurityTest.java` 保护；评测来源与预算由 `test_benchmark_source.py` 与 `test_budget_policy.py` 保护。

第三十五轮补充：`MemoryContextFenceTest.java`、`MemoryContextFenceSanitizeTest.java` 与 `LtmExtractionApplierTest.java` 保护长期记忆围栏与抽取；`AgentImageGenerationControllerTest.java`、`WorkspaceImageGenerationServiceTest.java`、`ImageGenerationBatchPersistenceServiceImplTest.java` 与 `utils.test.ts` 保护工作台图片生成与历史；`ToolArtifactRegistryTest.java` 与 `ToolArtifactRegistryDedupeTest.java` 保护产物去重身份；`DesktopPreviewPanel.test.tsx` 保护桌面预览 URL 安全。

事件网关补充（2026-12-19）：`Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/events/EventIngestApplicationServiceTest.java` 保护 shell 完成事件的幂等入箱与提交后唤醒、非零退出码转失败、未知前台 completion 记 `IGNORED`、明确后台但任务缺失的 completion 保留 `FAILED` 重试、外部订阅 `INBOX_ONLY`/`WAKE_NOW` 路由、外部不可指定任意 `sessionId`、通用 WebHook 未注册类型拒绝与不可信内容包装；`Cute-agent-app/src/test/java/org/wwz/ai/test/trigger/events/EventGatewayAdaptersTest.java` 保护 HMAC 验签/防重放、GitHub 推送字段白名单与签名拒绝、通用 WebHook 验签；`cute-tool/tests/test_shell_completion_outbox.py` 保护历史 completion 迁移为 `delivered`、Outbox 回调成功/退避重试/4xx 死信/次数上限/requeue。

Shell completion 控制面补充（2026-12-21）：`cute-tool/tests/test_shell_internal_auth.py` 保护 completion 端点强制内部签名、未签名响应不泄漏 `output/ownerKey`、批量导出端点已删除、`session_id` 路径段校验；`cute-tool/tests/test_shell_session.py` 保护 TTY 后台命令发出 `completionKind=command` 且命令级输出隔离、`completion_written` 持久化后不重复发；`cute-tool/tests/test_shell_completion_outbox.py` 保护 409/401 可恢复且不消耗 attempts、只有 `INVALID_EVENT` 进死信；`Cute-agent-app/src/test/java/org/wwz/ai/test/trigger/events/InternalEventSecurityScopedTest.java` 用固定向量锁定 Java/Python 签名一致；`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/RemoteHttpShellSessionBackendUrlTest.java` 保护穿越 session_id 不发出 HTTP 请求；`EventIngestApplicationServiceTest.java` 补充 TTY `idle+done` 按命令退出码结算。

第三十六轮补充：会话跟随与活投影由 `AgentStreamProjectionCompletionTest.java`、`AgentSessionStreamHubTest.java`、`SessionEventClockTest.java` 与前端 hooks 保护；工具 observation 由 `ToolObservationFormatterTest.java`、`ToolObservationBudgetTest.java`、`ToolObservationSerializerTest.java`、`ToolLlmObservationRuntimeTest.java`、`ReactTruncatedToolCallTest.java` 与 `toolOutputLimit.ts` 保护；HITL 三条链路由三组 ResumeApplicationServiceTest 和前端 services 保护；延迟启动由 `AgentRunLaunchGateTest.java` 保护；密码策略由 `AuthApplicationServiceTest.java` 保护；Inbox payload 由 `SessionInboxInjectReliabilityTest.java` 与 `SessionInboxWakeAdapterTest.java` 保护；Message 字段保真由 `MessageCopyOfTest.java` 保护。

第三十七轮补充：Timeline Item 由 `LedgerTimelineProjectionWriterTest.java`、`TimelineItemKeyTest.java`、`TimelineFactTest.java`、`TimelineItemProjectionTest.java`、`TimelineFactAssemblerTest.java` 与 `TimelineItemProjectionContractTest.java` 保护；工具账本由 `ToolLedgerRecorderBlankIdTest.java`、`ToolCallJsonTest.java` 与 `ToolTimingTrackerResolveTest.java` 保护；终答解析由 `ReactFinalAnswerResolverTest.java` 保护；QQ Bot 由 `ChannelAppIdLockTest.java`、`QqBotConnectionManagerStopLockTest.java`、`QqBotCryptoTest.java`、`ChannelUserIdTest.java`、`ChannelSessionKeyTest.java` 与 `MarkdownToPlainTextTest.java` 保护；MRAG 由 `test_mrag_eval_runner.py`、`test_mrag_eval_trace.py`、`test_mrag_eval_models.py`、`test_vector_store_delete_contract.py`、`test_mrag_rerank.py` 与 `test_mrag_retry_utils.py` 保护；回放投影器由四组 projector tests 保护。

第三十八轮补充：Code Mode 堆水位熔断与冷却由 `GraalJsCodeModeExecutorTest.java` 中的 `tripsOnHeapWatermarkAndRejectsFollowUpExecutions` 与 `reportsHeapExhaustionAsMemoryLimit` 保护；官方 benchmark evaluator 与 task-server 由 `test_deepresearch_adapter.py`、`test_tau2_nl_assertions.py` 与 `test_benchmark_bird.py` 保护；Cute-BrowserStack 主仓边界继续由 `BrowserRelayBoundaryTest.java`、`BskHandshakeGatewayTest.java` 与 `BskFrameRelayTest.java` 保护。

第三十九轮补充：子 Agent 种子前向迁移以数据库升级演练为主；Agent 预览身份由 workspace/chat 前端测试覆盖；cute-tool 沙箱错误码由对应 Python 工具测试覆盖；GenUI 3D 预览由前端预览组件测试覆盖，具体测试集合以 `docs/reference/test-suite-map.md` 各功能行和 `scripts/check-docs.ps1` 的代码锚点检查为准。

第四十轮补充：`test_benchmark_skillsbench.py` 保护 Docker verifier 的 workspace 复制、reward.txt 与官方判定；`test_benchmark_spider2.py` 保护官方子集、只读 SQL、数据库 hash 与官方 comparator；`test_marble_runner.py` 保护许可证阻断、资产校验和 timeout report；`test_rag_adapter.py` 保护 citation recall、expected facts 与预算证据。

第四十一轮补充：没有新增独立测试地图条目；Catalog 写链路、DataQuery 初始化编排、渠道装配和 LLM 异常清洗均由各自功能域现有测试与文档检查脚本共同保护。

第四十二轮补充（2026-12-16 校准）：工作区文件树/预览实时刷新已改为文件系统 watcher 驱动，由 `LocalFsWorkspaceProviderWatchTest.java`、`WorkspaceFileWatchApplicationServiceTest.java`、`AgentWorkspaceWatchControllerTest.java`、`AgentSessionStreamHubTest.java`、`ui/src/conversation/data/workspaceFileWatch.test.ts`、`ui/src/components/ActionView/useWorkspaceFilePreviewWatch.test.tsx` 与 `useWorkspaceDirectoryBrowser.test.tsx` 保护；常驻控制流 URL 由 `ui/src/services/agentRun.test.ts` 保护。旧 `workspace_file` / `workspace.changed` 测试已随协议删除。

第四十五轮补充（2026-12-16 统一 Provider）：`WorkspaceProviderContractTest.java` 用内存远端 Provider 保护“目录级失效 + 签名 URL + RESYNC”契约；`LocalFsWorkspaceProviderTest.java` 保护本地 list/stat/open/archive；`WorkspaceWatchRegistry` 的物理监听去重由 `WorkspaceFileWatchApplicationServiceTest.java` 覆盖。旧 `WorkspaceStore` / `WorkspaceFileWatcher` 端口与测试已删除。

第四十三轮补充：`ui/src/utils/markdownArtifacts.test.ts` 与 `ui/src/components/ActionPanel/MarkdownFileRenderer.test.tsx` 保护 Markdown 预览的文档相对优先、工作区路径兜底与正文裸路径不改写。

第四十四轮补充：`cute-tool/tests/test_search_router.py` 保护 Python 搜索 `fallback`/`fanout` 的异常续试、空结果续试、超时隔离、URL/正文去重与 `content_resolver` 注入；`cute-tool/tests/test_deepsearch_engine_selection.py` 保护 DeepSearch 通过 `SearchRouter` 注入 WebFetch 内容解析器，以及正文足够复用、短/空/截断正文全部补抓、抓取失败保留 provider 正文。

第四十五轮补充：`cute-tool/tests/test_search_registry.py` 保护 Python auto 顺序与 Java WebSearch 一致、Keyless 开关和 mode 别名；`cute-tool/tests/test_web_search_providers.py` 保护 Tavily/Firecrawl/AnySearch/LangSearch/Diffbot/Brave/Exa MCP/Parallel MCP/Grok/GPT 的请求与解析；`cute-tool/tests/test_web_search_api.py` 保护 `/web_search` 的 auto/显式 mode、域名冲突、空结果与全失败响应。

第四十四轮补充：`ui/src/lib/filePreview/kinds.test.ts`、`ui/src/utils/markdownArtifacts.test.ts`、`ui/src/components/ActionPanel/MarkdownRenderer.test.tsx` 与 `ui/src/components/ActionPanel/MarkdownMedia.test.tsx` 保护 Markdown 与独立预览共用扩展名、图片语法的媒体分流、非图片降级文件卡、未知扩展名不误降级和播放失败提示；`cute-tool/tests/test_file_manage_api.py` 保护 HTML 子资源根目录精确优先、唯一后缀回退、歧义 404、精确命中不回退与路径穿越边界；`cute-tool/tests/test_file_info_suffix_query.py` 用临时 SQLite 保护 `request_id` 隔离与 `LIKE` 通配符转义。

第四十六轮补充：`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/agent/ReactEmptyCompletionTest.java` 保护空补全重试、连续空响应显式失败、无工具空终答失败和恢复调用上限；`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/EvalBenchmarkBudgetTest.java` 保护无 `answerContract` 时空终答也必须进入恢复；`cute-tool/tests/test_workspace_mirror.py` 保护 baseline 上传可见性与远端空快照失败关闭；`evals/agent/tests/test_workbuddybench_docker_runner.py` 保护 verifier 删除证明与二进制补丁生成。

第四十七轮补充：`Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionTruthfulnessTest.java` 增加 WebSearch 命中内容含 403 不误判、顶层 403 仍失败、失败摘要保留 stderr 与 `/tmp` 持久化提示；`DeepSearchToolSchemaTest.java` 保护 `reportFileName` 必填契约；`cute-tool/tests/test_sandbox_routes.py` 保护 `/code_execution` 结构化错误；`cute-tool/tests/test_bash_sandbox.py` 保护 reconcile 上传计入 `workspaceSync.uploaded`。

第六十轮补充（shell session）：`cute-tool/tests/test_shell_session.py` 保护 pipe/PTY 启动、轮询、stdin、命令级同步、owner 校验、幂等终止与“前台完成不写 completion / 真后台完成才写 completion”；`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ExecCommandToolTest.java` 保护 `exec_command` 启动登记、前台终态不登记后台任务、`write_stdin` 终态收口与 `TaskStop(session_id)`；`ExecCommandToolIntentTest.java` 保护 `intent` 不进入沙箱请求体。

第四十八轮补充（`get_data` 已退役）：`GetDataToolTest.java` 曾保护 `get_data` 阶段帧、跨线程 `toolCallId`、200 行预览截断与模型 observation 不含行数据，已随工具下线删除；`Nl2SqlQueryServiceTest.java` 继续保护 `execute_sql` 回调；`ToolObservationFormatterTest.java` 现保护 `run_sql` 的紧凑 CSV 元数据；`ui/src/components/ActionPanel/dataQueryModel.test.ts` 与 `streamState.test.ts` / `workspaceTabSentinel.test.ts` 已改按 `run_sql` 结果与工作区注意力断言。

第四十九轮补充：`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ListDataSourcesToolTest.java` 保护 `list_data_sources` 的目录分页、`columns` 投影、服务端边界收敛与元数据未装配降级；`Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/adapter/repository/ChatModelCatalogRepositoryTest.java` 保护目录查询参数下推、空查询归一、字段数映射、按编码批量取模型，以及 `chat_model_relation` 的空集合短路与关系映射；`RecallSchemaToolTest.java` 保护 `recall_schema` 的模型/字段投影、条数上限与空召回提示；`DataAgentQueryServiceNullSafetyTest.java` 补充保护 `recallModels` 空召回不回退全量 schema、按列得分聚合排序；`GetModelSchemaToolTest.java` 保护 `get_model_schema` 的 `brief`/`full` 裁剪、双向 `joinHints`、关系去重、缺失模型提示与 8 模型上限；`Nl2SqlQueryServiceTest.java` 补多表重写、别名列解析、裸列歧义与长模型编码优先；`DataAgentQueryServiceRunSqlTest.java` 保护 `run_sql` 的只读、模型白名单、JOIN 白名单与 dryRun 不执行；`RunSqlToolTest.java` 保护 CSV 落盘、空结果、失败语义与 dryRun。

第五十八轮补充（原子取数工具收口）：`Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/dataquery/DataQueryGoldenCaseTest.java` 用 H2（MySQL 模式）固定种子数据覆盖 20 条金标准场景：5 条单表聚合、5 条双表 JOIN、3 条三表 JOIN、3 条 SQL 写错后修复（6 次执行）、2 条空结果、2 条口径/时间过滤；判定同时检查模型编码已重写为物理表与结果集数值。前端 `dataQueryModel.test.ts` 保护 `run_sql` 阶段条推导、尝试序号、CSV/行数/图表轴映射与 dry-run；`streamState.test.ts` 保护运行中与失败的 `run_sql` 不打开工作区；`layout.test.tsx` 保护历史 `dataAgent` 会话只读渲染且不再渲染输入框。

第六十轮补充（问数语义层与 dry-plan）：`Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/rag/metric/MetricPlaceholderExpanderTest.java` 保护 `metric:<code>` 的引号感知替换、字符串字面量不替换、未知指标失败、指标归属模型校验、默认过滤告警与大小写不敏感；`RunSqlToolTest.java` 增加展开后执行与未知指标不执行用例，`dryRun` 改为断言走 `explainSql`；`GetModelSchemaToolTest.java` 增加 `metrics` 返回与 `includeValues` 只采样枚举倾向列（跳过指标列与时间列）；`DataAgentQueryServiceRunSqlTest.java` 增加 `explainSql` 先校验再连库、模型编码改写后再 `EXPLAIN`、数据库原始错误透出、`sampleColumnValues` 的 `group by`/`order by`/`limit` 形状与 20 值上限；`Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/dataquery/jdbc/DataQueryExecutionAdapterTest.java` 保护 `explain` 固定前缀与 50 行上限；`Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/adapter/repository/ChatMetricRepositoryTest.java` 保护指标仓储的空集合短路、PO→领域映射与空结果；`Cute-agent-case/src/test/java/org/wwz/ai/application/agent/dataquery/ChatMetricAdminApplicationServiceTest.java` 保护指标管理的编码格式、重复编码、模型归属、聚合方式、状态缺省与更新/删除前置校验。

第五十七轮补充（子 Agent 终态、身份与文件实时同步）：`ui/src/conversation/render/toolCardModel.test.ts` 保护子 Agent 终态相位单向锁与结构化身份（原 `subagent.test.ts` 已删除）；`ui/src/components/Dialogue/tools/SubAgentToolCall.test.tsx` 保护已完成子 Agent 不收口成运行态、后台派发回执仍 `running` 时不提前收口；`ui/src/utils/chat/agentPreviewIdentity.test.ts` 保护身份候选整组绑定来源会话、嵌套下钻使用当前来源子会话兜底；`ui/src/components/ActionView/workspaceFiles.test.ts` 保护产物索引晚一拍时的有界重试；`ui/src/components/Dialogue/tools/toolPreviewSource.test.ts` 与 `ui/src/components/Dialogue/ToolPreviewPanel.test.tsx` 保护 `write` 文件 chip 用写入正文兜底、无 URL 时不发请求不闪 spinner。文件新鲜度现由 watcher 测试保护，见第四十二轮补充。

第五十八轮补充（侧栏文件只认 workspace）：`ui/src/components/ActionView/workspaceFiles.test.ts`
保护 workspace 清单加载后不再合并会话产物、仅保留 manifest + 流式任务；
`ui/src/pages/Home/useSessionWorkspaceFiles.test.tsx` 保护 `loaded` 语义——
空数组只有在清单真正加载成功后才是“真的没有文件”，切到未加载会话时退回会话产物兜底。

第五十九轮补充（切回会话不信任过期本地副本）：`ui/src/pages/Home/homeState.test.ts`
保护 `canReuseCompletedSessionSnapshot` 在 `locallyMutated=true` 时必须返回 false，
确保刚发送过请求的会话切回时强制重新 bootstrap 并合并，而不是直接渲染旧快照。

行投影批量事实与前端 LRU 补充（2026-12-09，2026-12-15 校准）：`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/ConversationHistoryReplayServiceBatchTest.java` 保护行投影批量回放只读一次事实、单次批量查询 context usage 并回填每条 run 的上下文用量，以及批量失败逐 run 兜底；`Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/SessionProjectionServiceTest.java` 保护多 run 首屏只走一次批量回放；`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ExecutionLedgerQueryServiceTest.java` 保护 `queryRunFactsForRows` 不读取 conversation / compaction / memory；`ui/src/conversation/data/conversationProjectionStore.test.ts` 保护非活跃 projection 的 LRU 上限与活跃订阅不被淘汰。

| 测试 | 保护对象 | 主文档 |
|---|---|---|
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/DeferredToolCatalogTest.java` | 延迟工具目录搜索与过滤 | `docs/reference/deferred-tool-discovery-contract.md` |
| `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/ToolSearchBridgeTest.java` | ToolSearch / ToolDescribe / ToolCall 桥 | `docs/reference/deferred-tool-discovery-contract.md` |
| `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/CliArtifactCaptureCoordinatorTest.java` | CLI capture root 与锁 | `docs/reference/cli-artifact-capture-contract.md` |
| `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/CliArtifactMaterializerTest.java` | CLI 文件产物物化 | `docs/reference/cli-artifact-capture-contract.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/cursor/KeysetCursorCodecTest.java` | keyset cursor 安全框架 | `docs/reference/history-pagination-cursor-contract.md` |
| `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ConversationSessionPreferencesTest.java` | 会话偏好 COALESCE 语义 | `docs/reference/session-preferences-contract.md` |
| `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/file/WorkspaceArchiveApplicationServiceTest.java` | 工作区 zip 安全边界 | `docs/reference/workspace-archive-api.md` |
| `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/file/WorkspaceFileApplicationServiceTest.java` | 会话授权、无 token 内容 URL、目录不暴露内容 URL、存储 Resource 透传 | `docs/architecture/session-preview-contract.md` |
| `Cute-agent-app/src/test/java/org/wwz/ai/test/infrastructure/LocalFsWorkspaceProviderTest.java` | 本地实现：内部目录排除、空根返回空树、路径穿越拒绝、内容读取、整包下载 | `docs/architecture/session-preview-contract.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/ExecutionLedgerQueryServiceBatchStatusTest.java` | 会话树批量状态查询 | `docs/reference/session-tree-status-contract.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/WorkspaceOnlyPrinterTest.java` | 子 Agent 回退父流时只隔离文件卡，不发布根会话文件事件 | `docs/architecture/workspace-and-artifacts.md` |
| `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/workspace/LocalFsWorkspaceProviderWatchTest.java` | 目录监听、文件变化、目录删除 `invalidated`、释放句柄 | `docs/architecture/workspace-and-artifacts.md` |
| `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/file/WorkspaceFileWatchApplicationServiceTest.java` | watcher 注册授权、根会话解析、观察会话路由、释放与上限 | `docs/reference/api-catalog.md` |
| `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentWorkspaceWatchControllerTest.java` | watch 注册/释放 HTTP 语义与越权边界 | `docs/reference/api-catalog.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentObservationBuilderTest.java` | 内部观察载荷只保留真实身份、usage 与错误，不把模型面字段混入内部结果 | `docs/architecture/runtime/subagent-spawn.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/tool/ToolCollectionWhitelistTest.java` | 未知工具结构化失败与受限上下文白名单 | `docs/reference/tools-and-subagents.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/tool/ToolCollectionUnknownToolHintTest.java` | 未知工具保留失败语义；只做 trim、去末尾问号与显式 alias 归一（如 `Agent`→`agent`、`WebSearch`→`web_search`），未知 CamelCase（如 `SkillView`）不再自动猜测，只给候选 | `docs/reference/tools-and-subagents.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolObservationFormatterTest.java` | Agent 前后台模型文本与 SendMessage/TaskStop 投影 | `docs/reference/tools-and-subagents.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentChildSessionPersistenceTest.java` | 子会话落库失败不升级为已创建身份 | `docs/architecture/runtime/subagent-spawn.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/tasklist/SubAgentTreeQuotaTest.java` | 树配额拒绝与终态释放 | `docs/architecture/run-registry-and-background-task-lifecycle-contract.md` |
| `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/tasklist/MyBatisTasklistPersistenceBackgroundTaskTest.java` | 后台任务树字段 round-trip 与 `closing_turn_count` 空值兜底 0 | `docs/architecture/run-registry-and-background-task-lifecycle-contract.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/llm/LlmPromptObservabilityWarningDedupTest.java` | Prompt 缓存 MISS/RISK 告警按会话时间窗降噪且账本状态不变 | `docs/architecture/llm-usage-and-stream-tool-identity.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/WebFetchStructuredResultTest.java` | WebFetch 结构化失败分类、缓存/熔断与 XML/图片路由提示 | `docs/reference/webfetch-error-taxonomy.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/WebFetchSmartExtractToggleTest.java` | WebFetch 智能提炼开关：关闭后入参仅 `url`、直接返回原文、零二次模型调用；开启后保持模型提炼 | `docs/reference/webfetch-cache-and-circuit-breaker.md` |
| `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/SessionProjectionServiceTest.java` | `workspace.watch` notice 直达 live sink、不进入时间线且不推进增量水位 | `docs/reference/event-catalog.md` |
| `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentSessionStreamHubTest.java` | 常驻控制流在空闲与 run 终态后保持连接 | `docs/architecture/runtime/sse-stream.md` |
| `Cute-agent-app/src/test/java/org/wwz/ai/test/trigger/AgentStreamContractTest.java` | Case 帧到 HTTP 响应的 wire 字段保真，含 `contentMode` 不丢失 | `docs/architecture/timeline-render-contract.md` |
| `ui/src/utils/timeline/timelineStore.test.ts` | `contentMode` 正文合并、committed 快照替换、重连快照不截短正文与终态防回退 | `docs/architecture/timeline-render-contract.md` |
| `cute-tool/tests/test_web_fetcher.py` | WebFetch 下载、chunked 读取、JSON、HTML Reader 回退、内容、重定向与体积错误码 | `docs/reference/webfetch-error-taxonomy.md` |
| `cute-tool/tests/test_web_fetch_api.py` | WebFetch API 结构化错误响应 | `docs/reference/webfetch-error-taxonomy.md` |
| `cute-tool/tests/test_document_url_router.py` | WebFetch PDF/Office/CSV URL 后缀、路径段、查询参数路由与 provider 类型提示 | `docs/reference/webfetch-cache-and-circuit-breaker.md` |
| `cute-tool/tests/test_document_providers.py` | Exa/Tavily（含 keyless）/Firecrawl/AnySearch/Diffbot/Exa MCP/Parallel MCP/Jina 文档 provider 请求参数、响应解析与错误映射 | `docs/reference/webfetch-error-taxonomy.md` |
| `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/FeaturedConversationPublicQueryApplicationServiceTest.java` | 精选会话 replay 越权边界 | `docs/reference/featured-conversation-publication-contract.md` |
| `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentBrowserSessionServiceTest.java` | Kernel 浏览器会话隔离与凭证脱敏 | `docs/reference/agent-browser-session-contract.md` |
| `ui/src/conversation/render/buildTurnRenderUnits.test.ts` | 轮次聚合、续跑身份与终态收口 | `docs/architecture/turn-grouping-and-navigation-contract.md` |
| `ui/src/utils/chat/agentPreviewIdentity.test.ts` | 来源会话优先、快照兜底、身份候选整组绑定来源 | `docs/reference/agent-preview-identity-snapshot-contract.md` |
| `ui/src/components/Dialogue/AgentDetailPanel.test.tsx` | 子 Agent 预览五态、回放对齐与派发被拒判定 | `docs/reference/agent-preview-identity-snapshot-contract.md` |
| `ui/src/conversation/render/toolCardModel.test.ts` | 子 Agent 卡身份与 `rejectedDispatch` 判定 | `docs/architecture/timeline-render-contract.md` |
| `ui/src/components/Dialogue/tools/SubAgentToolCall.test.tsx` | 完成子 Agent 不回运行态、后台派发回执未完成时不提前收口 | `docs/architecture/timeline-render-contract.md` |
| `ui/src/conversation/render/ConversationTurnView.test.tsx` | 主会话/子会话统一行渲染、终答与工具顺序、HITL 行 | `docs/architecture/timeline-render-contract.md` |
| `ui/src/components/ChatView/layout.test.tsx` | canonical 行驱动 HITL dock、只读外壳与运行态 | `docs/architecture/timeline-render-contract.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipelineSubAgentIdentityTest.java` | Agent observation → 终态 outcome 身份提升 | `docs/reference/database-schema.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionTruthfulnessTest.java` | WebSearch / WebFetch 顶层失败边界、Reader 回退 `metadata.originalError` 不误判、失败摘要与 `/tmp` 提示 | `docs/architecture/tool-execution-truthfulness-contract.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/workspace/AssetPlaceholderExpanderTest.java`、`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/execute/PrepareAgentContextAssemblyTest.java`、`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/agent/BaseAgentModelQueryTest.java`、`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/memory/WorkingMemoryReplayServiceTest.java`、`Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceSessionFileMaterializerTest.java`、`Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/gateway/CuteFileGatewayUploadPathTest.java` | 占位符校验与展开、模型可见 query、历史回放恢复、附件逐文件物化与上传相对路径 | `docs/architecture/workspace-and-artifacts.md`、`docs/reference/composer-attachment-upload-contract.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/common/DeepSearchToolSchemaTest.java` | `deep_search.reportFileName` 必填契约 | `docs/architecture/deep-research.md` |
| `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/canvas/CanvasPublishToolTest.java` | Canvas 发布 URL、结构化输出与路径边界 | `docs/reference/canvas-publish-contract.md` |
| `ui/src/lib/openui/repairIntent.test.ts` | OpenUI SEARCH/REPLACE 块执行约束 | `docs/reference/openui-intent-repair-contract.md` |
| `ui/src/components/openui/openUiDisplay.test.ts` | OpenUI 流式渐进渲染、最终安全帧保留与修复后切换 | `docs/architecture/openui-protocol.md`、`docs/reference/openui-intent-repair-contract.md` |
| `ui/src/components/openui/OpenUiMarkdown.test.tsx` | OpenUI 流式半截程序不退回准备界面，最终坏程序才显示占位 | `docs/architecture/openui-protocol.md` |
| `ui/src/components/cuteui/CuteUiMarkdown.test.tsx` | cute-ui 围栏完整链路：定版前增量预览完整子树、坏片断保留上一版且不修复、有效历史直接渲染、无效历史先重放补丁再修复、实时闭合块不查历史、定版后终版编译与按需修复、沙箱、点击、跨块 useValue、宿主动作、Timer 合成事件不提交、修复超时降级 | `docs/architecture/cute-ui-runtime.md` |
| `ui/src/components/cuteui/ViewTree.ime.test.tsx` | 中文输入法组字期间重渲染不丢字、不丢焦点，结束后再回沙箱 | `docs/architecture/frontend-architecture.md` |
| `ui/src/components/cuteui/ViewTree.test.tsx` | 节点渲染、未知/非法组件诊断、逐节点入场 class 与错峰、已有 DOM 不重挂载 | `docs/architecture/cute-ui-runtime.md` |
| `ui/src/lib/cuteui/runtime/sandbox.test.ts`、`block-runtime.test.ts`、`message-runtime.test.ts` | 沙箱预算、每次 load 独立顶层作用域（连续 load 顶层 `const` 不报 `redeclaration`）、流式 `preview` 占位与占位值过滤、预览/真实 hook 状态隔离（不覆盖用户已改状态）、失败回滚、按 key 保持子组件状态、LRU 快照恢复（含 preview 标志）、并发操作去重、消息卸载回收；`useQuery` 请求/回灌/refetch 与 `useInterval` 声明/合成 tick | `docs/architecture/cute-ui-runtime.md` |
| `ui/src/lib/cuteui/compile.test.ts`、`runtime/stream-replay.test.ts`、`ui/src/components/cuteui/CuteUiBlock.test.tsx` | hook 补全守卫、三元 `: null` 补全与诊断文案；分片回放验证首个完整 JSX 子树早出首帧、持续增量更新、跳变受控、无 `redeclaration`、同会话与新会话最终树一致；同代码从 preview 切定版必须重新严格发布；查询只在定版后发起、结果本地回灌、隐藏页暂停计时、合成 tick 不触发宿主动作 | `docs/architecture/cute-ui-runtime.md` |
| `ui/src/lib/cuteui/compile-client.test.ts` | 默认 30ms 尾随编译、编译调度、旧结果不串给新请求、被取代请求收口、Worker 正常路径、Worker 失败后当前请求重试与后续块走主线程兜底、基础设施诊断 | `docs/architecture/cute-ui-runtime.md` |
| `ui/src/lib/cuteui/bridge.test.ts` | gestureId、8KB、http/https 与来源标记防护 | `docs/architecture/frontend-architecture.md` |
| `ui/src/lib/cuteui/runtime/host-query.test.ts` | `useQuery` 外部 URL 安全边界、默认无凭据、缓存/强制刷新、响应上限、超时、取消与并发启动限流 | `docs/architecture/cute-ui-runtime.md` |
| `ui/src/lib/cuteui/runtime/sandbox.test.ts`、`ui/src/services/cuteUiRepair.test.ts` | 同名组件不覆盖 JS 内置对象；修复意图保存/重放与 5 秒查询超时 | `docs/architecture/cute-ui-runtime.md` |
| `evals/cuteui/cases.json`、`ui/scripts/cuteui-eval.mjs` | 44 题固定夹具验收与真实模型输出入口（语义断言、多步交互、跨块 blocks、真实组件 props 校验） | `docs/architecture/cute-ui-runtime.md` |
| `ui/src/lib/cuteui/catalog.test.ts`、`component-port.test.ts`、`component-smoke.test.tsx`、`components/advanced.test.tsx` | 组件注册表、旧库覆盖、目录生成、全组件 SSR 冒烟与 26 个新增交互组件的契约/渲染 | `docs/architecture/cute-ui-runtime.md` |
| `ui/src/lib/cuteui/components/chart-events.test.tsx` | RadarChart / ScatterChart 点击事件 payload | `docs/architecture/cute-ui-runtime.md` |
| `ui/src/lib/cuteui/components/children-components.test.tsx` | `Box`/`Col`/`Svg`/`G` 直接渲染 children、`Flashcard` 字符串契约、旧组件适配器不再提供 `renderNode` | `docs/architecture/cute-ui-runtime.md` |
| `ui/src/lib/cuteui/components/media.test.tsx` | `SearchImage` 合法 URL 渲染、旧 query 占位、非法协议拒绝、加载失败占位且无搜索请求 | `docs/architecture/cute-ui-runtime.md` |
| `ui/scripts/cuteui-browser-acceptance.mjs`、`ui/accept-cuteui.html` | Chrome 真实渲染注册表组件、CDP 中文组字、核心控件与扩展交互矩阵；2026-12-25 历史基线为 110 组件，新增 26 组件待全量重跑 | `docs/architecture/cute-ui-runtime.md` |
| `ui/scripts/cuteui-model-gallery.mjs`、`ui/accept-cuteui-model.html`、`ui/src/lib/cuteui/model-gallery.tsx` | 真实浏览器人工验收页：只展示本次有模型输出的题目，走生产 `CuteUiMarkdown` 链路，`--auto` 无头冒烟与逐题截图 | `docs/architecture/cute-ui-runtime.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/cuteui/CuteUiProtocolPromptTest.java`、`CuteUiComponentToolTest.java` | JS 协议提示词互斥注入、目录工具按会话协议选择 | `docs/architecture/cute-ui-runtime.md` |
| `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/agent/CuteUiRepairControllerTest.java`、`Cute-agent-app/src/test/java/org/wwz/ai/test/infrastructure/CuteUiRepairIntentRepositoryTest.java` | JS 修复意图校验、请求/落库/查询上限、批量落库与重放查询 | `docs/architecture/cute-ui-runtime.md` |
| `ui/src/components/openui/openUiValidation.test.ts` | OpenUI 校验分级：运行时系列、稀疏行、游离语句不判死；字面量非数字仍拦截 | `docs/architecture/openui-protocol.md` |
| `ui/src/conversation/render/ConversationRowView.test.tsx` | 正文渲染入口不按 `phase` 分叉，过程行与终答共享 OpenUI 渲染器 | `docs/architecture/openui-protocol.md`、`docs/architecture/timeline-render-contract.md` |
| `ui/src/conversation/render/toolCardModel.test.ts` | 工具卡单一适配器：分流规则、扁平字段解析、read 快照、deep_search 视图、canonical 行映射与 raw 兜底 | `docs/architecture/timeline-render-contract.md` |
| `ui/src/components/GeneralInput/useComposerModelCatalog.test.ts` | Composer 模型选择回退与思考能力推断 | `docs/reference/composer-model-selection-contract.md` |
| `cute-tool/tests/test_script_runner.py` | Skill 脚本隔离执行与产物上传 | `docs/reference/skill-script-runtime-contract.md` |
| `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/AgentToolCollectionFactoryTest.java` | 已退役 docgen 工具不再装配 | `docs/reference/tool-catalog.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/planmode/TaskStopScopeTest.java` | TaskStop 直接子 Agent 与递归范围 | `docs/reference/task-stop-and-child-cancellation-contract.md` |
| `evals/agent/tests/test_workbuddybench_docker_runner.py` | WorkBuddyBench Docker 验证器 | `docs/reference/workbuddybench-docker-verifier-contract.md` |
| `ui/src/components/GeneralInput/uploadQueue.test.ts` | Composer 附件上传状态机 | `docs/reference/composer-attachment-upload-contract.md` |
| `cute-tool/tests/test_e2b_desktop_startup_diagnostics.py` | E2B Desktop 模板启动与自恢复 | `docs/reference/e2b-desktop-template-startup-contract.md` |
| `cute-tool/tests/test_user_sandbox_manager.py`、`test_bash_sandbox.py`、`test_e2b_sandbox_backend.py`、`test_sandbox_routes.py`、`test_desktop_session.py` | 粘性绑定、paused 原 ID 恢复、真 404/503、timeout floor、readiness 同 ID 重连 | `docs/reference/e2b-user-sandbox-lifecycle-contract.md`、`docs/reference/cute-tool-sandbox-error-taxonomy.md` |
| `cute-tool/tests/test_pdf_parser_mineru_flow.py` | MRAG PDF 解析主路径与兜底 | `docs/reference/mrag-document-parsing-contract.md` |

## 它解决什么问题

本文回答“哪类测试保护哪块功能”，而不是列出每个测试文件。大型项目不能靠测试文件名逐个查，必须按功能域建立地图。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-app/src/test/java/`
  - `Cute-agent-domain/src/test/java/`
  - `ui/src/`
  - `evals/agent/tests/`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/StreamResponseHandlerTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/LlmFailureClassifierTest.java`
  - `ui/src/components/ChatView/layout.test.tsx`
  - `evals/agent/tests/test_gate.py`
- 当前测试规模只作为方向性索引，不作为精确基线；测试文件会随工作区变化。需要精确数量时按当前工作区重新统计。
- 保护测试约定见 `docs/reference/testing-contract.md`。

## Java 测试地图

| 功能域 | 测试目录/代表测试 | 保护重点 |
|---|---|---|
| 主 Agent / ReAct | `test/domain/`、`ReactTruncatedToolCallTest.java`、`LlmControlTagSanitizerTest.java` | 循环、截断、工具调用、供应商模板标记清洗 |
| Ledger / Replay | `ExecutionLedgerQueryServiceTest.java`、`ReplayProjectorTest.java`、`SummaryReplayResultResolverTest.java`、`ConversationRowMapperTest.java`、`AbstractToolInvocationProjectorMissingLinkTest.java`、`AgentExecutionRecorderSubAgentIdentityTest.java` | 事件完整性、账本一致性、旧摘要清洗后恢复 artifactKeys、旧终答经行映射清洗、子 Agent 身份回放与派发身份绑定 |
| 时间线 | `TimelineItemMapperIntegrationTest.java`、`ConversationTraceTest.java` | 投影稳定、字段一致 |
| 工作记忆 | `WorkingMemoryCompactorTest.java`、`SessionContextCompactionOutcomeTest.java` | 压缩、工具对保护 |
| 子 Agent | `test/domain/subagent/`、`test/application/agent/run/` | session、inbox、树配额、后台唤醒 |
| 工具系统 | `AgentToolCollectionFactoryTest.java`、`ToolObservation*Test.java`、`DeferredLocalToolCallTest.java` | 工具可见性、输出预算、ToolCall 直连转发 |
| 工具契约 | `ToolContractCoverageTest.java`、`ToolContractRegistry` 相关测试 | 契约完整性、schema 基线、预算由契约驱动、Plan Mode 声明一致性 |
| 工具输出 schema | `ToolOutputSchemaTest.java`、`ToolOutputSchemaPipelineTest.java` | 核心工具 outputSchema 非空、代表性/真实返回通过校验、管线打标且不改写载荷 |
| MCP | `infrastructure/mcp/`、`McpToolResultFormatterTest.java`、`test/domain/mcp/` | 注册、冷却、progress、能力快照；CallToolResult 转 ToolResultPayload 时保留文本/图片/资源与 structuredContent |
| Code Mode | `GraalJsCodeModeExecutorTest.java`、`CodeModeWorkspaceCapabilityTest.java`、`CodeModeFailureCollectorTest.java`、`CodeModeToolIntentTest.java`、`LedgerJsonTest.java` | workspace 边界、请求校验、内部失败只记录不翻红、账本 `input_json` 必须是合法 JSON |
| OpenUI 组件目录 | `GetUiComponentsToolTest.java` | 无参索引、`names`/`category` 子集、未知查询返回可用分组 |
| 数据查询/RAG | `test/domain/dataagent/`、`domain/rag/`、`infrastructure/dataquery/`、`GetDataToolTest.java`、`ListDataSourcesToolTest.java`、`ChatModelCatalogRepositoryTest.java` | SQL guard、NL2SQL、Qdrant、ES、JDBC、get_data 阶段流与预览、取数目录分页 |
| 浏览器/BSK | `trigger/http/browser/bsk/`、`BrowserRelayBoundaryTest.java`、`BskBrowserSkillContractTest.java` | handshake、queue、relay、ownership、skill argv 与 CLI 一致 |
| 认证安全 | `AuthenticationFilterTest.java`、`OutboundUrlGuardTest.java` | token、owner、SSRF |
| Task Review | `TaskReviewApplicationServiceTest.java`、`TaskReviewTraceSanitizerTest.java` | 导出、脱敏、报告 |

### Java 架构依赖守卫

`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/DddArchitectureGuardTest.java` 保护 trigger→domain、case→api、domain→Spring 三条存量白名单只减规则；扫描普通导入、静态导入和全限定名，并忽略注释与字符串。domain→Spring 存量现为 71 个文件。

### Java 字符串工具

`Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/util/StringUtilTextTest.java` 保护 `abbreviate` 与 `firstNonBlank` 对 null、空串和纯空白文本的判断语义。

### Java 图片生成工具

`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ImageGenerationToolTest.java` 保护生成文件列表为 null 或空列表时保留“未返回文件”的失败结果，不登记文件引用或发送文件事件。

### Java 多模态检索工具

`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/MultiModalAgentToolTest.java` 保护 question 为 null 或纯空白时返回原有明确失败结果。

### A3 入站失败响应

`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentIngressHttpContractTest.java`
覆盖主对话与会话续问入口的 `inject_failed` HTTP 503 四字段契约、协议头有无时的一致性，以及 `activeRequestId` 为 null 时仍保留字段。

## 前端测试地图

| 功能域 | 代表测试 | 保护重点 |
|---|---|---|
| 路由 | `router/routes.test.ts`、`pages/Product/Product.test.tsx` | 路由与懒加载；匿名 `/` 展示首页边界、展示页文案与演示/作品控件、登录/已登录入口地址 |
| 流式状态 | `components/ChatView/layout.test.tsx` | loading、HITL dock、只读外壳、运行态收口 |
| 聊天投影 | `conversation/render/buildTurnRenderUnits.test.ts` | 轮次聚合、续跑身份、终态收口 |
| 历史回放 | `conversation/replay/replayProjection.test.ts` | replay 事件到 canonical 行、RUNNING 保护 |
| 会话时间线 | `conversation/data/conversationProjectionStore.test.ts`、`conversation/protocol/rows.test.ts` | 分页、缓存、replay pending、RUNNING 不抢跑、终态补回放 |
| 子会话投影 | `conversation/render/buildTurnRenderUnits.test.ts`、`utils/chat/agentPreviewIdentity.test.ts` | 父链剥离、子项递归计数、Agent 身份卡 |
| 服务层 | `services/agentRun.test.ts`、`agentConversation.test.ts` | 提交、stream URL、鉴权刷新、会话列表 `query` 透传 |
| 侧栏搜索 | `pages/Home/ConversationSidebar.test.tsx`、`conversation/data/conversationProjectionSync.test.ts` | 服务端搜索结果渲染、清空恢复、`sessions-index` 广播与防抖重取 |
| Task Review | `components/TaskReview/*.test.tsx` | 报告渲染 |
| 工作区页面 | `WorkspaceMRag`、`WorkspaceImageGeneration` 测试 | 页面状态与工具调用 |
| 工作区产物解析 | `components/ActionView/workspaceFiles.test.ts` | 路径映射、目录命中不刷新、未命中先等权威刷新、索引晚一拍有界重试 |
| 工作区 watcher | `conversation/data/workspaceFileWatch.test.ts`、`components/ActionView/useWorkspaceFilePreviewWatch.test.tsx` | notice 解析与路径归一、watchId/dirPath 过滤、预览防抖重载与快照重注册 |
| 问数工作区 | `components/ActionPanel/dataQueryModel.test.ts`、`components/ChatView/workspaceTabSentinel.test.ts` | 阶段条、图表预览、失败/截断、CSV 产物仍走任务 tab |
| 面板视图模型 | `components/ActionPanel/panelTaskModel.test.ts` | 终态抗迟到 running、桌面控制/知识引用/deep_search 字段摊平 |

### A2 前端请求设备标识

`ui/src/utils/request.test.ts` 保护 JSON HTTP 与 FormData 上传使用固定设备头，并检查上传仍清除 JSON Content-Type、延长 timeout；`ui/src/utils/querySSE.test.ts` 与 `ui/src/services/agentRun.test.ts` 保护 SSE 和 Agent 提交使用同一设备值。

### B2 ActionPanel provider 依赖环

`ui/src/components/ActionPanel/MarkdownRenderer.test.tsx`、`SearchListRenderer.test.tsx` 与 `fileContentRender.test.ts` 覆盖 provider 消费和主要面板渲染；ESLint 定向检查 `ActionPanel.tsx` 与 `index.ts` 的目录内依赖边界，对外聚合导出由 `index.ts` 保持。

### UI 规范门禁

`ui/src/lib/cuteui/components/children-components.test.tsx` 保护 SVG 子节点和 `info` 语义色映射；`ui/src/components/ActionView/WorkspaceFileTree.test.tsx` 与 `ActionPanel/XlsxSheetTabs.test.ts` 保护树交互和工作表键盘切换，相关截断提示由 `SimpleTooltip` 承载。`pnpm check:tokens` 约束颜色、动效、字号及四类存量计数，`pnpm audit:css` 约束 cascade 基线。

## Python eval 测试地图

| 功能域 | 目录 | 保护重点 |
|---|---|---|
| Task Review | `evals/agent/tests/test_task_review*.py` | 审查、证据、诊断 |
| Semantic Judge | `test_semantic_judge*.py` | verdict、evidence、contract |
| Benchmark | `test_benchmark_*.py` | 套件适配、case |
| AB 实验 | `test_ab_*.py` | 实验配置与报告 |
| Trace / Process | `test_trace_tools.py`、`test_process_view.py` | trace 解析与流程视图 |
| Workspace compare | `test_compare_*.py` | 运行对比和报告 |

## 运行命令

第五十四轮补充（会话身份与能力就绪）：

- `ui/src/types/conversation.test.ts` 保护草稿目标快照与回退。
- `ui/src/pages/Home/homeState.test.ts` 保护最近会话合并顺序：只读打开旧会话不置顶、本地旧快照不覆盖服务端更新时间、发消息后按最新活动时间置顶，以及仅本地新会话参与排序。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/rag/capability/DataAgentCapabilityRegistryTest.java` 保护 AVAILABLE / DEGRADED / DISABLED 状态迁移、失败分类与退避上界。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/rag/capability/DataAgentCapabilityRecoveryServiceTest.java` 保护瞬时失败重试、永久失败关闭、恢复与重复上报抑制。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/dataagent/DataAgentCapabilityHealthIndicatorTest.java` 保护 Actuator 能力状态输出。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/application/auth/AuthValidationTest.java` 保护注册/登录 Bean Validation 边界。

第五十五轮补充（上传附件模型可见清单，已退役并删除）：

> `SessionFileContextFormatter`、`BaseAgentTurnFileContextTest`、
> `LlmRequestAssemblerFileContextTest`、`FileContextProjectionTest` 已随 2026-12-18
> 占位符协议删除；以下条目只作历史记录，不代表当前链路。

- `SessionFileContextFormatterTest.java` 保护清单头部、READY / 失败行、XML 转义、文件名截断与 20 文件上限。
- `BaseAgentTurnFileContextTest.java` 与 `LlmRequestAssemblerFileContextTest.java` 保护清单位于用户 query 之前且按 USER 消息出站。
- `BackgroundTaskNotificationTest.java` 与 `MessageCopyOfTest.java` 保护仍在使用的 `background_notification` 分类和字段保真。
- `WorkspaceSessionFileMaterializerTest.java` 保护逐文件成功、无 URL、下载失败、空内容、超限、非法路径、重复路径、写入失败与工作区不可用状态。

2026-12-18 补充（Composer 附件占位符协议）：

+
  类型识别、非法路径、重复引用、上传中/失败门禁与未引用附件。
- `ui/src/utils/agentRequest.test.ts` 保护 `sessionFiles` 的 `slot` / `kind` / `relativePath` 映射。
- `AssetPlaceholderExpanderTest.java` 保护正文原位展开、类型一致、缺失附件与非 READY 状态 fail closed。
- `PrepareAgentContextAssemblyTest.java` 保护物化后回写最终路径、`modelQuery` 展开与旧清单不再注入。
- `BaseAgentModelQueryTest.java` 保护模型消息使用 `modelQuery`，不额外插入平行附件清单。
- `WorkingMemoryReplayServiceTest.java` 保护工作记忆缺失时从 input artifact 元数据恢复 asset token。
- `CuteFileGatewayUploadPathTest.java` 保护上传相对路径固定在会话附件目录并拒绝 `.` / `..`。

第五十六轮补充（多 Agent 停止与取消展示）：

- `ui/src/components/Dialogue/tools/toolTaskAdapter.test.ts` 保护 `cancelled` /
  `canceled` / `stopped` / `aborted` / `suspended` 投影为 `suspended`，
  `timeout` / `lost` 才是 `error`。
- `ui/src/conversation/render/ConversationTurnView.test.tsx` 保护 canonical
  `itemStatus=CANCELLED` 的 `tool_result` 收口为取消终态，工具行显示“已停止”。
- `ui/src/components/ChatView/useConversationStream.test.ts` 保护停止后账本回放
  水合主卡、Agent 卡、名册与子 Agent 详情，不再由流传输层猜 `SUCCESS`。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/cancel/RunCancellerTest.java`、
  `DefaultRunSettlementServiceTest.java`、
  `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/run/AgentRunStopApplicationServiceTest.java`
  与 `Cute-agent-app/src/test/java/org/wwz/ai/config/RunSettlementWatchdogTest.java`
  保护根停止级联、树级结算、失败兜底与看门狗补结算。

第五十七轮补充（命令幂等与 HITL 续跑恢复）：

- `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/query/GptQueryApplicationServiceTest.java`
  保护 `requestId` 的账本幂等：同会话已落库按 `accepted` 命中，跨会话复用被拒绝，
  未知 `requestId` 仍走新建。
- `ui/src/components/ChatView/agentIngressResult.test.ts` 保护「只有结果未知才复用
  `requestId` 重发」的判定：网络错误 / 5xx 允许最多 2 次，4xx 与 `inject_failed` 不重发。
- `ui/src/components/ChatView/useConversationStream.test.ts` 继续保护 follow 收口计划；
  resume ACK 丢失的集成验收入口是该测试与真实浏览器会话。

第五十八轮补充（服务端会话行投影 032 方案 A）：

- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/conversation/ConversationRowContractTest.java`
  保护 wire 字段名、10 种 row kind 的取值，以及未知 kind / 未知 status 的降级方向
  （未知 kind → `systemNotice`，未知 status → `RUNNING`，不伪造成成功）。
- `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/ConversationRowMapperTest.java`
  保护 `TimelineItemView → ConversationRow` 的映射：run 终态强制收口残留运行行、
  子 Agent 结构化身份进入 payload、派发工具行提升为 `subagent` 行、顶层 `tool_result`
  信封提取、传输噪音不生成行。
- `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/ConversationRowNormalizerTest.java`
  保护去重规则：终答同文只保留终答行、`subagent` 行替换同 `childSessionId` 的派发工具行、
  规范 `subagent:*` 行优先于提升行、终态不被迟到帧改回运行中、空助手正文被丢弃。
- `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/SessionProjectionServiceTest.java`
  保护会话级组装：续跑 run 共享 `turnId` 且不重复用户输入、`hasOlder` 按 run 判断、
  `orderKey` 严格递增。
- `ui/src/conversation/protocol/rows.test.ts` 保护前端 wire 类型契约：未知 kind 降级、
  缺 `rowId` 的行被丢弃、稳定排序。

第五十九轮补充（会话投影实时增量）：

- `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/SessionProjectionTest.java`
  保护行集合的增量语义：终态单向锁、正文追加、同轮终答去重、子 Agent 规范行替换提升行、
  水位递增。
- `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/ConversationLiveProjectorTest.java`
  保护实时链路：首帧生成轮次头/用户输入/助手行、流式文本追加不丢空格、终答收敛、
  续跑 run 共享轮次、文件控制帧不生成行，以及 live 与 cold 的助手行一致。
- 验收口径：`GET /api/agent/conversation/sessions/{sessionId}/rows/stream` 的
  `hello → snapshot → delta*` 顺序由 `SessionProjectionService.openStream` 保证，
  真实浏览器验收在 Phase 3 前端接入后进行。

第六十轮补充（会话投影前端消费，Phase 3）：

- `ui/src/conversation/protocol/delta.test.ts` 保护前端增量协议：四种冻结操作、
  未知 op / 非法字段被丢弃、未知 frameType 被忽略。
- `ui/src/conversation/data/conversationProjectionStore.test.ts` 保护 store 语义：
  快照整体替换、同纪元迟到短快照不截短、只应用 `seq+1`、跨纪元拒绝、
  终态行不接受运行态回写、按 rowId 删除。
- `ui/src/conversation/render/buildTurnRenderUnits.test.ts` 保护轮次分组：
  只按 `turnId` 分组、续跑 run 共享轮次、任一行运行中则整轮运行中；
  本轮已有正文/工具行时，轮次头的迟到 `RUNNING` 不能把整轮重新点亮；
  工具轮之间“所有行都完成”不能当作 run 收口，只有轮次头 run 状态终态才算结束。
- `ui/src/components/Dialogue/AgentDetailPanel.test.tsx` 保护右侧子 Agent 面板：
  运行中无身份显示“正在建立”、终态无身份显示“历史轨迹不可用”、拒绝派发显示
  “未创建子会话”、订阅键是 `childSessionId`、提示词与终答各渲染一次。
- `ui/src/components/Dialogue/SessionTimelinePreview.test.tsx` 保护左侧/右侧会话轨迹：
  直接渲染投影返回的全部轮次，不再按 8 轮截断。
- `ConversationLiveProjectorTest` 新增：mid-run 连接不覆盖冷快照的轮次头/用户输入；
  冷快照之后的续跑 run 仍共享同一 `turnId`；run 收口时轮次头状态必须收敛到终态。
- `SessionProjectionServiceTest` 新增：run 收口关闭订阅后，下一轮 `ensureLive`
  必须重新订阅，避免面板停在上一轮。

第六十一轮补充（032 真实验收修复）：

- `TimelineItemProjectionTest.subAgentRunOwnResultMustStayRunTerminal` 保护子 run
  自己的终答不会被投影成孙 Agent 派发卡。
- `ConversationRowMapperTest.subagentRowUsesItsOwnToolCallIdNotParentDispatchId`
  保护孙 Agent 卡使用自己的 `toolCallId`，不与父派发卡撞 tab key。
- `ConversationLiveProjectorTest` 新增：
  `finalStreamSnapshotReplacesInsteadOfAppending` 保护实时末帧按快照整行替换；
  `runTerminalCompletesRowsLeftRunning` 保护 run 收口收敛残留 `RUNNING`；
  `lateQueryFrameStillFillsMissingUserInput` 与
  `missingQueryFramesFallBackToLedgerPrompt` 保护任何帧都不带 query 时，
  用户输入仍从 Execution Ledger 的 `run.query_text` 回填，且只生成一行。
- 真实验收入口：右侧子 Agent 面板连续发送两轮后不刷新，提示词必须立即出现；
  刷新后与实时一致；从子面板点孙 Agent 卡不得出现“历史身份缺失”。

第六十二轮补充（主会话 Phase 4 灰度）：

- `ui/src/conversation/render/ConversationTurnView.test.tsx` 保护单轮行渲染：
  提示词、附件、终答与撤销/复盘动作都来自行 payload，未传回调时不渲染动作。
- `SessionProjectionServiceTest.userInputCarriesOnlyVisibleInputAttachments`
  保护 `userInput.attachments` 只收 `input + visible` 产物；
  同一测试类还断言 turn header 的 `startedAt` 按服务端时区转成绝对时间。
- 真实验收：发送后用户消息立即出现在行渲染中；运行中 `data-conversation-turn`
  持续增长且 `.chat-dialogue` 为 0；完成后终答只出现一次，无残留“工作中”。

第六十三轮补充（会话投影按 run 分页）：

- `SessionProjectionServiceTest` 新增：
  `tailExpandsToTurnStartWhenWindowBeginsAtContinuation` 保护 tail 落在续跑 run
  上时向前补齐到 turn 起点，不重复用户输入、不拆轮次头；
  `olderSnapshotPagesByCursorWithoutDuplicatingRows` 保护游标分页不重复行、
  `oldestCursor` 指向页内最老 run、没有更早页时游标清空；
  `olderSnapshotRejectsCursorFromAnotherSession` 保护跨 session 游标拒绝。
- `ui/src/conversation/data/conversationProjectionStore.test.ts` 新增：
  更早页按 rowId 合并且不回退实时状态、不修改 `seq/logEpoch`；
  重连 tail 快照保留已加载更早页；`hasOlder=false` 时整体收敛并清空游标。
- 验收口径：主会话首屏 `tailRuns=8`（默认，上限 100），点击“加载更早记录”后上方出现更早轮次，
  不重复、不丢续跑轮次；刷新后仍从 tail 开始并保留“加载更早”入口。

第六十四轮补充（普通会话旧展示链退出）：

- `ChatView` 普通会话不再以 `mainProjection.ready` 或“覆盖旧链最后一轮”为
  行渲染前置条件；投影未就绪时用本地待发送轮占位，旧 `Dialogue` 只保留给集群模式。
- 占位轮去重同时认 `requestId` 与“最新运行轮提示词相同”，保护 requestId 晚于
  投影到达时不会把同一句用户消息渲染成两轮。
- 真实验收：已有会话 `.chat-dialogue` 为 0；新发消息只新增一轮，
  没有重复用户消息；无“当前会话不存在 / 历史身份缺失”。

第六十五轮补充（行模式视觉叶子与旧 Dialogue 对齐）：

- `ConversationTurnView.test.tsx` 新增：终答经 `ConclusionSection` 剥离 `$$$`
  并渲染交付文件卡；思考行使用 `kimi-think` 的 `ThinkingBlock`；连续工具行
  显示“执行了 N 个步骤”；`fileListOnly` 的 `artifact` 行不渲染重复文件卡。
- `ConversationRowMapperTest.fileListOnlyArtifactRowIsNotRenderedInTimeline`
  与 `directoryArtifactUnderWorkspaceWriteIsNotRenderedInTimeline` 保护
  `workspace_write/edit` 的文件事件不进入时间线；冷回放只剩目录行时按父工具
  身份兜底过滤。
- `ConversationTurnView.test.tsx` 还保护已完成轮默认收起过程区、显示
  `data-testid=replay-disclosure`，并按轮次头 `durationMs` 显示“已工作 X”。

第六十五轮补充（HITL dock 迁到 canonical 行）：

- `ui/src/components/ChatView/hitlDockFromRows.test.ts` 保护：desktop 优先于
  更晚的 ask、resolved 行不显示、同一 questionId 的后到行覆盖先到 pending、
  行 payload 原样透传给卡片、无卡片状态时回落行状态、终态行单独让 dock 退场。
- `SessionProjectionServiceTest.settleHitlRefreshesTheLiveRowWithoutANewRunFrame`
  保护：HITL 结算只写业务表时，服务端也会把同一行刷新成 COMPLETED 并推送
  `upsertRow`，前端无需刷新即可看到“已确认”。
- 当时由 `ui/src/lib/turnGroups.test.ts` 保护的续跑判断，现由
  `ui/src/conversation/render/buildTurnRenderUnits.test.ts` 覆盖。
- `ui/src/services/conversationProjection.test.ts` 保护首屏 REST 快照 `silent`：
  新会话尚未落库时不能弹“当前会话不存在”的全局 toast。
- `BaseAgentStreamEventHandlerFinishTest.toolCallEmitsFlatIdentityWithoutLegacyEnvelope`
  保护新实时协议：工具身份在 `eventData` 顶层，且不再出现 `resultMap` 键；
  `toolResultObjectIsProjectedAsWireMap` 同时断言 `toolResult` 是顶层 Map。
- `ReplayAgentStreamRowModelTest.shouldProjectAgentStreamForMiddleAndFinalRounds`
  保护冷回放帧用内层 `messageType` 覆盖外层 `task` 包装，中间轮/终轮正文都留在原位。
- `DeepSearchToolInvocationProjectorTest` 保护专用卡新协议使用显式 `stage`，
  阶段 `messageType`（extend/search/report）不会丢失。
- `SessionProjectionServiceTest.terminalRunWithoutTimelineItemsAddsReplayUnavailableNotice`
  保护 FR-029：终态 run 没有可回放时间线项时，补一条
  `run.replay.unavailable` 系统提示行。
- `ui/src/utils/chat.test.ts` 保护前端 `buildTaskFromEventData` 只消费扁平
  `eventData`，不再展开旧 `resultMap` 信封。
- `ConversationRowMapperTest.toolRowReadsIdentityAndPayloadThroughNestedToolResultEnvelope`
  保护工具卡从扁平 `eventData` 的嵌套 `toolResult` Map 里读取 `toolName / toolCallId / input / output`；
  `streamingArgumentPreviewDoesNotBecomeAToolRow` 保护没有稳定身份的 `tool_call_delta`
  不生成空工具行；`flatRealtimeEnvelopeRendersRunningToolWithStreamingArguments`
  保护真实三层信封下 delta 仍能读到 `toolName / streamToolKey / argumentsRaw`。
- `TimelineItemProjectionTest.shouldReadToolIdentityFromNestedToolResultEnvelope`
  保护嵌套信封下 `tool:<toolCallId>` 身份与 `COMPLETED` 终态。
- `TimelineItemProjectionTest.flatToolEnvelopeKeepsRunningToolIdentity`、
  `toolCallDeltaWithoutIdUsesStableStreamRowId` 保护运行中工具行与
  `tool:<streamToolKey>` 临时身份；`finalReasoningSegmentCompletesWhileRunStillRunning`
  保护思考段 `isFinal=true` 时行先 `COMPLETED`、整轮 run 仍可运行。
- `StreamPayloadResolverTest.resolvedViewReadsFlatFields`、
  `toolResultMapIsReadableAsItsOwnLayer`、`stageReadsExplicitStageWithoutToolResultLayers`
  保护扁平 `eventData`、`toolResult` 层与显式 `stage` 的读取，且不再遍历
  `resultMap` 链。
- `ConversationLiveProjectorTest.streamingToolDeltasKeepOneCardAndMergeIntoCanonicalTool`
  保护连续 delta 只有一张卡、临时行被 `tool:<toolCallId>` 吸收、`tool_result` 不换卡。
- `ConversationLiveProjectorTest.mcpCardKeepsReadableServerNameAcrossTerminalFrame`
  保护 MCP 工具行跨 `tool_call` / `tool_result` 帧合并后按合并事实重投影 display：
  服务可读名 `__mcpServerName` 不会在终态退回归一化片段，且不进入 `parameters`；
  `ToolLedgerRecorderBlankIdTest.mcpDisplayMetadataSurvivesToolRemoval` 保护元数据按工具名缓存，
  工具从注册表移除后终态帧仍能取到展示名；
  `McpToolNamePolicySegmentTest.nonAsciiSegmentFallsBackToStableAscii` 保护纯中文服务名回退为
  稳定 ASCII 片段而不是纯下划线。
- `SessionProjectionTest.toolStreamDraftIsAbsorbedIntoCanonicalToolRow`、
  `completedToolKeepsIdentityWhenLateDeltaArrives`、
  `terminalDraftStatusSurvivesCanonicalAbsorption` 保护工具字段级合并与终态不回退。
- `BaseAgentStreamEventHandlerFinishTest.toolCallEmitsFlatIdentityWithoutLegacyEnvelope`
  保护实时工具帧只输出扁平身份，不再输出旧兼容信封。
- `ConversationRowMapperTest.hitlRowCarriesSelfContainedPlanApprovalPayload`
  与 `hitlRowCarriesAskAndDesktopPayload` 保护行 payload 自包含
  `questions / controlId / streamUrl / approvalId / planContent /
  planFilePath / hitlStatus / resolved`。
- `ChatView` 的 dock 普通会话只认行；旧任务树仅在投影首帧未到或集群模式兜底。

第六十六轮补充（Home 精品对话管理 hook 抽取）：

- `ui/src/pages/Home/useFeaturedAdmin.test.tsx` 保护后台弹窗的操作人回退，
  以及保存草稿后重新加载首页精品卡片的行为。

第六十七轮补充（Home 会话文件 hook 抽取）：

- `ui/src/pages/Home/useSessionWorkspaceFiles.test.tsx` 保护当前会话可见文件过滤、
  无内容时跳过 ensure，以及实时事件合并后触发 250ms 强制对账。

第六十八轮补充（低频专用卡与后台唤醒轮对齐旧 Dialogue）：

- `ConversationRowMapperTest.deepSearchRowCarriesCardTypeAndStagePayload`
  保护 `deep_search` 行同时带卡片类型与扁平阶段 `stage`，且 wire 不再带
  `resultMap`；
  `sessionTasksNoticeCarriesTodoSnapshot` 保护 `session_tasks` 落成
  `systemNotice` 行且 Todo 快照在 `stage` 中。
- `ConversationLiveProjectorTest.wakeControlFrameMarksNextHeaderAsBackgroundWake`
  保护 `run_wake` 控制帧不再丢失，后续内容帧的轮次头带
  `runKind=background_wake`；`SessionProjectionServiceTest` 的
  `backgroundWakeRunCarriesRunKindOnTurnHeader` 保护冷回放同一口径。
- `ConversationTurnView.test.tsx` 新增：`deep_search` 复用旧搜索卡、
  `browser` 复用旧步骤卡、`session_tasks` 复用旧 Todo 差异行、
  后台唤醒轮显示提示条且不渲染用户气泡。
- `ConversationRowMapperTest.terminalRunForcesLeftoverRunningRowToTerminal`
  同时保护 artifact 父工具过滤在 `toolName` 为空时不再用 `null` 查
  `Set.of(...)`（原实现会直接 NPE，导致整份行投影失败）。

第六十九轮补充（真实 E2E 验收发现的适配与标题回归）：

- `ui/src/conversation/render/conversationToolTask.test.ts` 保护
  `deep_search` 专用卡从扁平 `payload.stage` 读取阶段事实，确保
  `searchResult.query/docs` 能到达
  `DeepSearchPreviewItem`。
- `AgentExecutionLedgerRepositoryTest.shouldNotLetBackgroundWakeOverwriteSessionHead`
  保护后台唤醒轮不覆盖会话标题与 `latestQueryText`，并保护旧
  “后台任务已完成，正在继续处理”标题在读取时从首个非空 run query 恢复。
- `ExecutionLedgerFixtureFactory.InMemoryDialogueRunLedgerDao`
  补齐 `queryBySessionIdBefore`，使会话分页相关测试可重新编译。

第七十轮补充（终答身份对齐 ZCode 的“轮次终态 + 最后一行”规则）：

- `TimelineItemProjectionTest.finalAgentStreamSnapshotOwnsFinalPhase` 保护终轮
  `agent_stream`（`isFinal=true`、`moreRounds=false`）标 `FINAL`；
  `intermediateAgentStreamSnapshotStaysIntermediate` 保护中间轮即使 `isFinal=true`
  也保持 `INTERMEDIATE`。
- `ConversationRowNormalizerTest.prefersAssistantResponseRowOverSyntheticRunFinal`
  保护同一 run 同时有 `llm:*` 终答行与 `run:*:final` 别名时，保留真实助手行；
  旧数据只有 `run:*:final` 时仍按兼容路径渲染。
- `ConversationRowNormalizerTest.syntheticFinalInheritsAssistantResponseIdFromDuplicatedResponse`
  保护合成终答替换同文流式响应行时继承稳定 `assistantResponseId`，避免界面修复意图和状态 key 在收口时漂移。
- `ConversationLiveProjectorTest.finalStreamSnapshotRemainsCanonicalWhenResultArrives`
  保护实时链路：最终正文快照的行身份不会被迟到的 `result` 别名替换。
- `ConversationTurnView.test.tsx` 新增：运行中的中间回复不会被提升到底部、
  终答行在轮次结束前不进入结论区、多段续跑只把最后一条明确终答放入结论区、
  最新 run 没有终答时上一条终答保持原位。

第七十一轮补充（工具行身份与停止终态根因修复）：

- `ConversationRowMapperTest.liveToolResultObjectStillCarriesToolIdentity`
  保护实时帧里的 `ToolResultStreamPayload` 对象仍能读出
  `toolName/toolParam/toolResult`；`toolRowWithoutNameIsNotRenderedAsToolShell`
  保护只有 `toolCallId` 的行不再渲染成 `tool` 空壳。
- `TimelineFactAssemblerTest.directoryOnlyToolRowIsEnrichedFromLedgerIdentity`
  保护冷回放目录行按 `toolInvocationId` 回查账本，补齐工具名、参数、结果和
  子会话身份。
- `ReactTurnCloseSupportTest.cancelledSuccessCloseWritesStoppedAndNeverSuccessFallback`
  保护取消后的成功收口必须写 `STATUS_STOPPED`、返回停止文案，不能写成功兜底
  终答。
- `BaseAgentStreamEventHandlerFinishTest.toolResultObjectIsProjectedAsWireMap`
  保护实时 `tool_result` 在进入行投影前已从 typed 对象转成 wire Map。
- `AgentRunStopApplicationServiceTest.stopPersistsStoppedAnswerSoRefreshKeepsSameConclusion`
  保护 `/stop` 写账本时把停止文案作为终答落库；刷新后仍是同一结论，
  不会再读回空终答。
- `AgentRunStopApplicationServiceTest.stopWithoutActiveRunSettlesRunningLedgerOrphan`
  保护后端重启后内存里没有 ActiveRun、但账本仍是 RUNNING 时，点击停止仍会按
  账本补写 `USER_STOP` 并刷新投影。
- `AgentRunStopApplicationServiceTest.stopWithoutActiveRunKeepsAlreadyTerminalLedgerStatus`
  保护已终态 run 不会被迟到的 stop 覆盖。
- `ConversationRowMapperTest.rowTimestampUsesSameZoneAsTurnHeader`
  保护冷回放行时间与轮次头使用同一服务端时区；禁止再出现行按 UTC、
  轮次头按本地时区导致“已工作”多出 8 小时。
- `ui/src/conversation/render/conversationToolTask.test.ts` 新增：
  `toolName` 缺失时不再回落成字面量 `tool`。

第七十二轮补充（停止竞态行投影抗坏数据）：

- `ConversationRowMapperTest.unknownDirectoryItemDoesNotKillOtherRows`
  保护未知/空 `logicalType` 归 `unknown` 且不生成行，单条坏目录行不得让
  整条会话行投影 500。
- `ConversationRowMapperTest.runFinalDirectoryRowFallsBackToRunSummary`、
  `stoppedRunFinalDirectoryRowUsesCanonicalSummaryWhenLedgerSummaryBlank`
  保护 `run:*:final` 目录行不依赖 `eventData.messageType`：正文缺失时回落到
  run 终态摘要，`STOPPED` 无摘要时使用规范停止文案。
- `ReplayProjectorFinalAnswerTest.stoppedRunWithoutLedgerSummaryStillProducesReadableResult`、
  `TimelineItemProjectionTest.directoryFinalRowCarriesSelfDescribingMessageType`
  保护停止 run 的目录行与 `result` 事件都能还原出同一条可读终答。
- `DefaultRunSettlementServiceTest` 断言 `STOPPED` 结算写入规范摘要；
  停止被接受后的 `loading` 收口现由
  `ui/src/components/ChatView/layout.test.tsx` 保护（`canStop=false` 立即退出 busy）。

第七十三轮补充（文件事件不得冒充 run 身份）：

- `TimelineItemProjectionTest.payloadRequestIdMustNotHijackRunOwnership`
  保护文件事件 payload 里的 `requestId/runId`（文件作用域 ID）不能覆盖
  调用方传入的当前 run；展示行归属仍是真实 `requestId`。
- `ConversationLiveProjectorTest.sessionScopedRunIdMustNotCreateTurn`
  保护 `runId == sessionId` 的控制帧不会生成一个永远 `RUNNING` 的幽灵轮次。
- 真实 E2E（Ego + `scripts/start-all.ps1`）：新会话首条“写文件”任务完成后，
  canonical 只有一个 `COMPLETED` 轮次，顶部/底部/输入框均退出“工作中”；
  刷新后冷回放与实时一致，文件卡可直接打开且内容可见。

第七十四轮补充（会话行连接收口）：

- `ui/src/conversation/data/sessionConnection.test.ts` 保护连接租约：
  同一 session 的多个消费者只建一条 rows SSE；最后一个释放后 keep-warm
  5 秒再 abort；keep-warm 内重开面板复用原连接；`requestResync` /
  `resyncSessionConnection` 只重启一次并重新取快照；`tailRuns` 增大时按更大
  快照重启；不同 session 各自一条连接。
- `sessionConnection.test.ts` 还保护消费语义：snapshot 帧整体落 store；
  跳号 delta 触发重连，不在前端猜测补哪一段。
- `sessionConnection.test.ts` 同时保护静默检测：30 秒无帧触发重开；心跳帧会续期；
  只剩 keep-warm、没有消费者时不因静默检测而重连。
- 验收口径：真实浏览器打开主会话并连续点开 3 个 Agent tab，Network 中同一
  `sessionId` 的 `rows/stream` 只有 1 条；关闭面板后 5 秒内不闪断。

第七十四轮补充（跨标签页投影收敛，2026-12-09）：

- `ui/src/conversation/data/conversationProjectionSync.test.ts` 保护广播协议：
  同一会话 80ms 内多次水位只发一条且取最大 `seq`；自己的广播被忽略；
  缺少 BroadcastChannel 时静默降级，不抛错。
- `ui/src/conversation/data/sessionConnection.test.ts` 保护收敛策略：
  更高 `seq` / 不同 `logEpoch` 才重取完整快照；同 `seq`、更小 `seq` 和本标签页
  未打开的会话都不重连；收到广播后 200ms 内本地流追上则不重连；
  同一会话最多 1 秒重取一次，连续广播会合并到最新水位。
- `ui/src/conversation/data/conversationProjectionStore.test.ts` 保护广播时机：
  快照/增量落库后广播新水位；被拒绝的迟到短快照不广播；只补历史页
  （`prependOlderRows`）不广播。
- 验收口径：两个标签页打开同一会话，A 触发新 run/delta，B 无需刷新最终拿到
  同一份行集合；旧标签页的迟到广播不会让新标签页回退。

第七十五轮补充（会话完整快照 state）：

- `Cute-agent-case/.../SessionProjectionTest.java` 新增：
  `snapshotAndLiveDeltaCarryDerivedSessionState` 保护快照 state 与实时
  `updateState` 一致（control 相位/可停止、pendingInteractions、subagents、plan）；
  `textAppendDoesNotEmitStateDelta` 保护普通正文增量不触发全量状态归约。
- `ui/src/conversation/protocol/delta.test.ts` 保护 `updateState` 是第五种冻结操作，
  非法/缺失 state 直接丢弃。
- `ui/src/conversation/data/conversationProjectionStore.test.ts` 保护快照恢复 state、
  `updateState` 字段级整体替换、旧服务端无 state 时为 null。
- `ui/src/components/ChatView/hitlDockFromRows.test.ts` 保护 HITL dock 以
  `state.pendingInteractions` 为权威：不在集合里的旧 pending 行不能顶掉输入框；
  state 说仍在等待时，卡片保持 pending。
- 验收口径：运行中刷新后 HITL 仍在；回答后工具与源 run 一起收口；
  工具轮之间停止按钮不再提前消失；计划优先读 `state.plan`。

第七十六轮补充（121 真实验收缺陷）：

- `ui/src/utils/sseParsers.test.ts` 保护扁平 `eventData` 不再要求 `resultMap` 键，
  以及控制帧允许显式 `resultMap: null`：
  `follow_idle` 等无业务载荷的帧归一成 `{}`，不能因 Zod 校验整帧丢弃；
  真实验收中刷新后的 `Error parsing SSE message` 由此消失。
- `ui/src/conversation/render/buildTurnRenderUnits.test.ts` 保护轮次时长口径：
  长流式行只在创建时落 `createdAt`，后续增量推进 `updatedAt`；计算“已工作 X”
  时必须同时看两者，否则实时显示 42 秒、刷新后按账本显示 54 秒。
- `ui/src/pages/Home/ConversationSidebar.test.tsx` 保护会话行不产生嵌套
  `<button>`：整行是可键盘操作的 `div[role=button]`，展开子会话、查看 Agent 树
  和“更多”保持独立按钮，刷新后不再出现 React DOM nesting hydration warning。

第七十七轮补充（turn_id 持久化与 live/cold parity）：

- `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/ConversationProjectionParityTest.java`
  保护同一 run 的实时增量与冷回放身份一致：终答正文、工具 `toolCallId/toolName`、
  子 Agent `childSessionId/childRequestId` 和行状态逐字段相同；实时只允许补发
  `isFinal` 快照，不能多出第二套终答身份。
- `SessionProjectionServiceTest.explicitTurnIdGroupsContinuationWithoutResumePrefix`
  保护显式 `turnId` 优先：即使续跑 requestId 不带 `resume_` 前缀，也按同一个
  `turnId` 归组，不重复生成用户输入。
- `ui/src/pages/TaskReview/runSelection.test.ts` 保护任务复盘分组：显式 `turnId`
  优先于 `resume_` 前缀，续跑 run 与源 run 只形成一个可复盘轮次。
- 迁移 `20261209_dialogue_run_turn_id.sql` 已在本地库执行并核对：
  `ai_agent_dialogue_run.turn_id` 无空值；历史续跑 run 的 `turn_id` 等于源 run
  的 `request_id`，没有一条退化为自身 `resume_*`。
- 真实 E2E（2026-12-09）：`session-1796804192114-7227` 先产生
  `1796804196295-2091`，回答 `ask_user_question` 后续跑
  `resume_3182e2a7380244d7b94bc973bc007b4f`，两者 `turn_id` 均为
  `1796804196295-2091`；刷新后只显示一条用户输入和一个轮次头，终答不重复。

第七十八轮补充（旧任务树读取退役）：

- 删除 `ui/src/components/Dialogue/AgentStepTimeline.tsx`、旧过程模型
  `agentProcessModel.ts`、`utils/chat/sessionTrace.ts`、
  `utils/chat/backgroundSettlement.ts` 及其测试；这些模块只服务旧派生链，
  删除后 `pnpm exec vitest run` 仍全量通过。
- 当时这批测试先改成只喂 canonical 行适配后的 `chat.tasks`；后续
  “单一事实源”改造已把 `chat.tasks` 也删掉，等价保护现由
  `conversation/render/buildTurnRenderUnits.test.ts`、
  `components/ChatView/hitlDockFromRows.test.ts`、
  `components/ChatView/layout.test.tsx` 承担。

第七十九轮补充（run timeline SSE 整栈退役）：

- 删除后端 `RunTimelineStreamController`、`RunTimelineStreamService`、
  `RunTimelineQueryService`、`RunTimelineSnapshot` 及其测试；会话观察只保留
  会话级 raw/control 流与 `/api/agent/conversation/sessions/{sessionId}/rows/stream`。
- 删除前端 `ui/src/hooks/useRunTimeline.ts`、`buildRunTimelineStreamUrl`、
  `ui/src/utils/timeline/mergeTimelineItems.ts` 及其测试；前端不再按
  `requestId + afterSeq` 维护第二套 run 级时间线游标。
- `useConversationStream.test.ts` 删除 `shouldObserveRunTimeline` 断言；
  新建会话仍以“session 行落库后才建 rows 流”为唯一时机。
- 保护网：`SessionProjectionServiceTest`、`ConversationProjectionParityTest`、
  `ConversationRowMapperTest`、`ConversationLiveProjectorTest`、
  `AgentSessionStreamHubTest`、`conversationProjectionStore.test.ts`、
  `sessionConnection.test.ts`。

第八十轮补充（渲染零推断 6.1）：

- 后端 `turnHeader.payload` 增加 `state / endedAt / activeMs / workSegments`；
  冷回放由 `SessionProjectionService#turnHeaderRows` 从整轮 runs 汇总，
  实时由 `ConversationLiveProjector` 在 run 收口时收敛、续跑开始时重新打开。
- `SessionProjection#updatePayload` 负责字段级更新轮次头 payload；
  `updateStatus` 只允许 `turnHeader` 从终态重新回到 RUNNING，普通行仍终态单向。
- 保护测试：`SessionProjectionServiceTest`（续跑轮 `activeMs=120000`、两段
  `workSegments`）、`ConversationLiveProjectorTest`（收口与续跑重新打开）、
  `buildTurnRenderUnits.test.ts`（status/activeMs/workSegments 只读服务端）。
- 验收口径：结束后计时立刻停止，刷新前后一致；工具组只在轮次 RUNNING 时
  显示运行态，已完成轮不再扫光。

第八十一轮补充（渲染零推断 6.2/6.3）：

- `turnHeader.payload` 增加 `runOutcome`，由 `ConversationRunOutcomes` 统一派生；
  停止、失败、等待输入、成功、缺终答不再由前端文案或行状态猜。
- 停止结果帧显式携带 `runStatus=stopped`，`BaseAgentStreamEventHandler` 不再把它
  统一标成 `success`；实时轮次头和刷新后的冷回放都收敛到 `CANCELLED/stopped`。
- STOPPED 账本里若残留“未能生成最终说明”文案，`ConversationRowMapper` 与
  `RunFinalEventAssembler` 会替换为规范停止摘要。
- 前端 `ConversationTurnView` 对 `stopped` / `incomplete` 显示独立状态提示，
  不再把缺终答文案画成成功结论；工具卡缺少 `toolName` 时显示明确身份缺失提示。
- 保护测试：`SessionProjectionServiceTest`（stopped/incomplete/success 三种
  `runOutcome`）、`ConversationLiveProjectorTest`（停止终帧）、
  `AgentRunStopApplicationServiceTest`（`runStatus=stopped`）、
  `BaseAgentStreamEventHandlerFinishTest`、`ConversationRowMapperTest`、
  `ReplayProjectorFinalAnswerTest`、`buildTurnRenderUnits.test.ts`、
  `ConversationTurnView.test.tsx`、`conversationToolTask.test.ts`。

第八十二轮补充（Phase 5 workspace 文件事实）：

- `WorkspaceFileApplicationService` 新增 `/api/agent/workspace/files/tree`、
  `/api/agent/workspace/files/stat` 和内容端点；本地实现直接读根 workspace，
  子会话沿 `parent_session_id` 上溯共享同一根目录。
- `WorkspaceFileApplicationServiceTest` 保护内部目录排除、路径穿越拒绝、
  内容 URL 不带 token，且按 session/path 可直接读取。
- `useSessionWorkspaceFiles.test.tsx` 改为验证“事件只触发重新读取 workspace 树”，
  不再把事件载荷直接拼进文件列表。
- 真实 Ego 验收（2026-12-09）：新会话写入 `e2e-page.html` / `e2e-report.md` 后，
  左侧列表立即出现，第一次点击即可预览；刷新并重新打开会话后列表与预览仍一致；
  文件面板保持打开时，Agent 调用 `workspace_write` 写出 `phase5-event2.md` 后
  列表自动出现，不需要手动刷新；子会话 `sub_7703eb456fa04112` 读取到父根
  workspace 的同一批文件。

第八十三轮补充（思考块流式跟随）：

- `ThinkingBlock.test.tsx` 新增 `resolveThinkingScrollState` 保护：组件自己吸底
  产生的 `scroll` 事件即使内容在派发前又长高，也不能把跟随关掉；用户向上滚动
  立即停止跟随，内容继续增长也不恢复；只有重新回到底部附近（70px）才恢复。
- 组件侧规则：吸底写入 `scrollTop` 前先登记目标位置与 `lastScrollTop`；
  `onWheel` 向上时先于 `scroll` 事件关闭跟随，避免下一帧吸底把用户拽回底部。

第八十四轮补充（WorkspaceStore 存储端口）：

- 新增 domain 端口 `WorkspaceStore`（list / stat / open），本地实现
  `LocalFsWorkspaceStore`；`WorkspaceFileApplicationService` 只负责会话授权和
  URL 映射，不再直接依赖 `Path` / NIO。接远端沙箱或对象存储时替换实现即可，
  预览 URL 契约不变。
- `LocalFsWorkspaceStoreTest` 保护内部目录排除、空根返回空树、路径穿越拒绝和
  内容读取；`WorkspaceFileApplicationServiceTest` 改为 fake store，保护无 token
  URL、目录不暴露内容 URL 和 Resource 透传。

第八十五轮补充（US6 队列 / 协议守卫 / 诊断）：

- `SessionProjectionTest#queueChangesEmitStateWithoutTouchingRows` 保护“队列只更新
  state、不新增/删除行、不推进行水位”。
- `ui/src/conversation/protocol/rows.test.ts` 保护队列项归一化：只保留合法
  `itemId + PENDING/CLAIMED/HELD`，未知状态和缺身份项直接丢弃。
- `ui/src/conversation/data/sessionConnection.test.ts` 保护主版本不兼容时
  不落 store、进入错误态并停止自动重连。
- 后端队列读模型与取消路径由 `MyBatisSessionInboxPersistence` /
  `session_inbox_mapper.xml` 的 `selectOutstandingUserMessages`、`cancelPending`
  覆盖；诊断接口只返回计数、状态和哈希，不返回正文。

第八十六轮补充（2026-12-09 收尾验收）：

- `Cute-agent-app/src/test/java/org/wwz/ai/test/application/ConversationColdReplayTest.java`
  保护续跑合并成一个 turn、`run:*:final` 别名去重、两次冷回放 rowId/顺序稳定、
  只有旧目录行时仍能渲染终答。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/application/ProjectionResumeDeciderTest.java`
  保护 `COLD_SNAPSHOT / LIVE_SNAPSHOT / RESYNC_LIVE` 三种续订决策；
  `ProjectionResumeDecider` 是生产类，已接回 `SessionProjectionService.querySnapshot()`。
- `ui/src/components/ChatView/VirtualizedTurnList.test.ts` 保护顶部加载更早记录
  的 prepend 判定、真实可见行锚点选择与高度补偿。
- `AgentSessionPrinterSubAgentFinishTest` 保护 HITL 让步帧
  `runStatus=waiting_input`；`ConversationLiveProjectorTest#hitlYieldStaysWaitingInputInsteadOfIncomplete`
  保护实时轮次头为 `WAITING_INPUT / waiting_input`，不再误判缺终答。

第八十七轮补充（2026-12-10 刷新恢复与控制态收口）：

- `ui/src/utils/rendererNavigation.test.ts` 保护 renderer reload 判定：
  `reload` 才恢复，`navigate / back_forward / 空列表` 都按冷启动处理。
- `ui/src/pages/Home/viewedSessionStorage.test.ts` 保护 viewed session 按 scope
  读写、清除和空 ID 不写入；它只回答“用户正在看哪个会话”，不承担 run 续跑。
- 刷新恢复用例当时在 `ui/src/pages/Home/sessionBootstrap.test.ts`；该文件随
  旧壳删除，等价保护现由 `ui/src/conversation/data/conversationProjectionStore.test.ts`
  与 `ui/src/pages/Home/viewedSessionStorage.test.ts` 承担。
- `ui/src/components/ChatView/layout.test.tsx` 保护控制态：
  `control.canStop=true` 时即使已有助手正文仍传 `busy` 和 `onStop`；
  `canStop=false` 时即使 `streamLoading=true` 也不再回退 busy。
- `ui/src/components/Dialogue/tools/SubAgentToolCall.test.tsx` 保护派发卡稳定
  测试属性：`agent-dispatch-card`、`data-agent-tool-call-id`、
  `data-agent-child-session-id`。
- 真实 E2E 选择器：停止按钮 `data-testid="composer-stop"`；嵌套 Agent 卡
  按 `data-agent-tool-call-id` / `data-agent-child-session-id` 定位。

第八十八轮补充（2026-12-10 子 Agent progress 不建行）：

- `ConversationRowMapperTest.subagentProgressIsNotRenderedAsRow` 保护
  `subagent_progress` 即使被历史帧带进来，也不能生成 `SUBAGENT` 行。
- `ConversationRowMapperTest.subagentRowWithoutDispatchIdentityIsNotRendered`
  保护没有 `toolCallId` / `childSessionId` 的 SUBAGENT 行不进入时间线。
- `ConversationLiveProjectorTest.subagentProgressPatchesDispatchRowWithoutCreatingAnotherRow`
  保护 progress 只补丁已有派发行的阶段、耗时和进度行，不新增卡片。
- `ConversationLiveProjectorTest.subagentProgressWithoutDispatchTargetIsDropped`
  保护子会话自己的心跳没有父派发目标时直接丢弃。
- `SessionProjectionTest.subagentProgressPatchesExistingDispatchRow` 与
  `subagentProgressWithoutDispatchTargetIsDropped` 保护投影层的补丁/丢弃语义。
- `ui/src/utils/chat/subagent.test.ts` 新增 progress-only Agent-like payload
  不是派发卡；`ui/src/utils/chat/agentRuntimeProjector.test.ts` 保护它不进入名册；
  `ui/src/conversation/render/ConversationRowView.test.tsx` 保护无身份 SUBAGENT 行不渲染。

第八十九轮补充（2026-12-10 canonical 单一传输）：

- `SessionProjectionServiceTest.workspaceWatchNoticePublishesDirectlyAfterRunSubscriptionCompleted`
  保护 `workspace.watch` 在 run 订阅结束后仍能直接写入 live sink，且不产出时间线行。
- `SessionProjectionServiceTest.runWakeBecomesNoticeWithoutGhostTurn`
  保护 `run_wake` 产出 `background.wake` 通知且不新增幽灵轮次。
- `ui/src/conversation/data/sessionNoticeBus.test.ts` 保护按会话路由与未知/空 kind 丢弃。
- `ui/src/conversation/data/sessionConnection.test.ts` 新增：
  `notice` 帧转发到通知总线、不消费 delta 序号；snapshot 后只发会话快照通知，
  不再伪造文件失效信号。
- `ui/src/utils/streamStats.ts` 只做连接计数观测；开发环境入口
  `window.__cuteStreamStats()`，不参与连接决策。

第九十轮补充（2026-12-10 follow 退役、跨标签页单连接、两阶段懒加载）：

- `canonicalStreamMode` 开关已删除；canonical 行流是唯一实时传输，
  旧 follow GET 与常驻控制流均不再建立。
- `ui/src/conversation/data/streamLeader.test.ts` 用假 Web Locks +
  BroadcastChannel 保护：只选一个 leader、follower 收到当前快照、
  leader 释放后 follower 接管。
- `ui/src/conversation/data/conversationProjectionStore.test.ts` 新增
  `mergeRows`：按轮补齐只 upsert 行，不改变实时 `seq`。
- `SessionProjectionServiceTest.summaryDetailKeepsOnlyInputAndFinalAnswerAndTurnRowsRestoresTrajectory`
  保护 `detail=summary` 只留轮头/输入/终答，轮头带 `toolCount/hasTrajectory`，
  按轮接口能恢复完整轨迹。
- `ui/src/conversation/render/ConversationTurnView.test.tsx` 新增
  `hasHiddenTrajectory`：summary 轮没有工具/思考行时为 true，补齐后为 false。
- `ui/src/conversation/data/turnSummaryMode.test.ts` 保护两阶段懒加载开关
  的默认值与显式开关。

第九十一轮补充（2026-12-10 启动前拒绝识别）：`ui/src/utils/chat/subagent.test.ts`
保护「单个 Agent 的直接子节点已达上限」这类启动前拒绝被识别为
`NO_CHILD_SESSION`，不会误报历史身份缺失。

第九十二轮补充（2026-12-11 工具卡类型化视图模型 Phase 2 真实 E2E）：

- `ConversationRowMapperTest.runningDeepSearchToolRowCarriesExtendStage`
  保护只有 `tool_call` 的目录行也能补出 `deep_search/extend` 阶段与查询方向；
  `completedDeepSearchToolRowCarriesReportStage` 保护终态补成 `report`，
  不再退化成普通工具行。
- `ui/src/utils/deepSearch.test.ts` 新增：report 阶段只有顶层 `query` 时
  仍显示真实查询方向；`extend` 阶段进入 `cancelled` 后 `loading=false`，
  显示“已停止”。
- 真实浏览器验收：实时首帧显示“正在搜索”，刷新后显示“报告完成/搜索完成”，
  点击富卡可打开来源与 Markdown 报告。

第九十三轮补充（2026-12-11 工具卡类型化视图模型 Phase 3 第一步）：

- `ui/src/conversation/render/toolCardModel.test.ts` 新增
  `keeps subagent identity and prompt inside the agent presentation`：
  保护 `childSessionId / childRequestId / prompt / agentType / status`
  只从行 payload 进入 `presentation.view`。
- `ui/src/components/Dialogue/tools/SubAgentToolCall.test.tsx` 改为先构造
  `AgentToolCardModel` 再渲染，保护派发卡测试标识、toolCallId 与子会话身份
  都来自模型，而不是组件内部再解析 `CHAT.Task`。
- `ui/src/components/Dialogue/AgentDetailPanel.test.tsx` 新增
  `优先使用行适配器给出的 Agent 模型`：传入 `model` 后即使 `tool` 的
  `subagent_type` 不同，也只显示模型里的身份，证明面板不再二次解析。

第九十四轮补充（2026-12-11 工具卡类型化视图模型 Phase 4 第一步）：

- `ui/src/conversation/render/hitlCardModel.test.ts` 保护
  `ask_user / plan_approval / desktop_control` 三种 HITL 行到只读模型的
  字段解析，包括问题/回答、审批终态和桌面控制完成态。
- `ui/src/components/ChatView/hitlDockFromRows.test.ts` 新增
  `desktopModel / askModel / models` 断言：dock 选槽读模型，已 resolved
  的行不再产出 pending 模型。
- `ui/src/conversation/render/sessionTaskCardModel.test.ts` 保护
  `session_tasks` 行从 `stage` 读取当前 Todo 快照，缺快照时返回 null。
- `ConversationRowView.test.tsx` 继续保护 HITL 行的摘要文案与终态，
  证明 direct 渲染替换 `ToolItem` 后视觉与状态不漂移。

第九十五轮补充（2026-12-11 工具卡类型化视图模型 Phase 4 第二步）：

- `ui/src/components/ActionPanel/panelTaskModel.test.ts` 保护右侧预览面板的
  单一适配边界：终态不会被迟到的 `running` 帧改回运行中、桌面控制直接给出
  `streamUrl / status`、知识引用列表摊平、`deep_search` extend 文案。
- `ui/src/components/ActionPanel/panelContent.test.ts` 改为通过
  `toPanelTaskModel` 断言 code / reasoning 的 Markdown 选择。
- `ui/src/components/ActionPanel/dataQueryModel.test.ts`、
  `fileContentRender.test.ts` 继续保护问数阶段与文件分派；面板内部已不再
  直接读 `resultMap`。

第九十六轮补充（2026-12-11 工具卡类型化视图模型 Phase 5：删除 `Task.resultMap`）：

- `ui/src/utils/chat/toolCalls.test.ts`、`taskIdentity.test.ts`、`subagent.test.ts`、
  `agentPreviewIdentity.test.ts` 保护扁平任务身份：`toolCallId / childSessionId /
  childRequestId / streamToolKey` 只从任务顶层读取。
- `ui/src/utils/chat/deepSearchCanonicalizer.test.ts`、`deepSearch.test.ts`、
  `conversationToolTask.test.ts` 保护“行 `messageType=deep_search`、阶段在
  `stage.messageType`”的语义，并保留未知阶段的兜底诊断。
- `ui/src/utils/chat.test.ts` 保护 `mergeToolCallStreamingTask` 终态后
  清空扁平 `progress*` 字段，迟到帧不能把已完成卡片改回运行中。
- `ui/src/components/Dialogue/AgentDetailPanel.test.tsx`、`SubAgentsPanel.test.tsx`、
  `SubAgentDirectoryPanel.test.tsx`、`tools/SubAgentToolCall.test.tsx` 继续保护
  子 Agent 身份与终态；夹具已改为扁平任务，不再构造 `resultMap`。
- `ui/src/utils/taskArtifacts.preview.test.ts`、`components/ActionView/workspaceFiles.test.ts`、
  `components/ActionPanel/fileContentRender.test.ts` 保护文件任务扁平字段与
  `fileListOnly` 判定。
- `ui/src/conversation/render/ConversationTurnView.test.tsx` 继续保护
  `hasHiddenTrajectory`；新增覆盖停止轮首屏没有过程行时仍保留展开箭头。
  真实浏览器额外验证：停止轮刷新后过程区自动补拉，
  思考、ToolDescribe、deep_search 卡和来源列表都能恢复。
- `Cute-agent-case/.../SessionProjectionServiceTest` 保护停止轮从会话账本
  `parent_session_id` 补回子 Agent 派发卡，且派发卡排在终答之前。

- 单测：`docs/guides/how-to/run-a-single-test.md`
- 文档检查：`scripts/check-docs.ps1`、`scripts/check-docs-extended.ps1`
- 评测启动：`scripts/start-eval.ps1`

## 修改检查清单

- 新增功能域是否有保护测试？
- 新增测试是否属于已有地图？
- 是否把禁用测试误当保护网？
- 是否同步更新 `testing-contract.md` 中列出的不变量？

## 第九十七轮补充（协议 2.0：行 payload 判别联合；历史记录，已由 3.0 取代）

> 本节记录 2.0 阶段的历史保护网：当前协议已是 3.0（2.0 连接会被门禁拒绝），
> 最新口径见本文顶部「会话级名册与后台结果轮补充（2026-12-14）」。

- `Cute-agent-domain/.../ConversationRowPayloadWireTest`：10 种 row kind 的
  wire payload 只包含 schema 字段，未知键在序列化边界丢弃，HITL/工具身份字段
  不丢；`ConversationRowContractTest` 固定 `protocolVersion=2.0`。
- `ui/src/conversation/protocol/rows.test.ts`：按 kind 解析 payload，
  未知 kind 降级 `systemNotice` 并保留 `unknownKind`。
- `ui/src/conversation/data/sessionConnection.test.ts`：协议 2.0 快照可应用，
  主版本不兼容（`3.0`）时不落 store、不自动重连。
- `ui/src/conversation/render/*`：工具卡、HITL、计划、轮次头只从对应 kind 的
  payload 读取；`conversationProjectionStore.appendText` 只对
  `assistantText` / `reasoning` 生效。

## 第九十八轮补充（实时帧判别联合）

- `Cute-agent-case/.../ConversationFrameWireTest`：`hello / snapshot / delta /
  notice / heartbeat / error` 六种帧的 `payload` 直接是业务对象，不出现
  `{"snapshot": …}` 之类的额外信封；同时读取共享 fixture，约束后端序列化
  至少覆盖 fixture 声明的字段。
- `ui/src/conversation/protocol/frameContract.test.ts`：同一份
  `protocol/__fixtures__/frames.json` 约束前端 `normalizeConversationFrame`
  解析成对应判别分支。
- `ui/src/conversation/protocol/delta.test.ts`：snapshot / delta / notice /
  heartbeat 的 payload 在边界一次解析；非法 delta op 与缺 `kind` 的通知被丢弃。
- `ui/src/conversation/data/sessionConnection.ts`：快照、增量、通知不再各自
  二次解析帧载荷，直接消费判别联合。

## 第九十九轮补充（工具卡视图与 Agent 预览身份）

- `ui/src/conversation/render/toolCardModel.test.ts`：askuser / desktop /
  browser 三个专用卡的视图由 `presentation` 直接携带；agent 卡同时携带
  `rejectedDispatch / phase / nestedCount` 元数据。
- `ui/src/conversation/render/toolPreviewRef.ts`：Agent 预览身份只取
  `ToolPreviewRef`；`ui/src/utils/chat/agentPreviewIdentity.test.ts` 保护
  “实时 ref 优先、快照只兜底、不跨候选拼字段”的优先级。
- `ui/src/components/Dialogue/AgentDetailPanel.tsx`：面板只吃
  `AgentToolCardModel + ToolPreviewRef`，不再从旧任务对象二次解析。

## 第一百轮补充（非展示消费者类型收口）

- 当时新增的 `CHAT.SessionTurnSummary` 中间类型已在 2026-12-17 的单一事实源
  改造中删除；非展示消费者现在统一读 `TurnRenderUnit` / `ToolCardModel`。
- 等价保护：`conversation/render/buildTurnRenderUnits.test.ts` 覆盖轮次聚合与
  终答判定，`conversation/render/toolCardModel.test.ts` 覆盖工具卡模型，
  `components/ChatView/hitlDockFromRows.test.ts` 覆盖 HITL dock 入参。

## 第一百零一轮补充（连续发消息的 canonical 收口）

- 等价保护现由 `ui/src/components/ChatView/layout.test.tsx` 的 canonical
  收口用例承担：`control.canStop` 与最后一轮终态共同决定 busy / 停止按钮。
- `docs/reference/chatview-refactor-e2e-2026-12-11.md` 是真实浏览器复测入口，
  覆盖连续 5 轮发送、运行中刷新、三层 Agent、多标签页和 HITL。

## 第一百零二轮补充（500 行首屏与更早页验收）

- `ui/src/services/conversationProjection.test.ts` 保护 `/rows/older` 走
  `silent` 请求：游标过期时由投影 hook 静默保留当前快照，不弹全局错误 toast。
- `docs/reference/chatview-refactor-e2e-2026-12-11.md` 记录本地 500 run / 500
  invocation fixture 的真实浏览器验收：首屏点击到首批行 `872ms`，37 次向上分页
  到达最早页，导航轨与虚拟窗口证明离屏行不是数据丢失。

## 第一百零三轮补充（0-run 刷新恢复与导航轨全量虚拟化）

- `ui/src/pages/Home/sessionBootstrap.test.ts` 新增
  `isRestorableSessionDetail` 用例：只要 `sessionId` 存在就允许恢复，
  `runs=[]` 不再被当成空会话；同时保护 0-run 会话 hydrate 后仍返回
  带 `sessionId` 的空壳会话。
- `ui/src/pages/Home/index.tsx` 的“当前查看会话”改为显式已提交状态：
  提交首条消息即写 `viewedSession`，新建任务清空；`canRenderChatView`
  不再依赖行数。
- `ui/src/components/Dialogue/TurnNavigatorMarks.tsx` 改用
  `@tanstack/react-virtual` 全量虚拟化，删除 `resolveMarkWindow` 及其
  单测；`ui/src/lib/conversationNavigator.test.ts` 保留指针行、刻度中心
  （`resolveTickCenter`，跟随滚动复用）、刻度比例和活跃项定位测试。真实 E2E 见
  `docs/reference/chatview-refactor-e2e-2026-12-11.md` 的“后续修复复验”。
- `ui/src/components/GeneralInput/browserExtensionReady.test.ts` 保护浏览器扩展
  就绪消息识别（老 Cute `browser-extension-ready` 与 bsk
  `bsk-extension-ready`），供浏览器 chip 在扩展晚注入时补发 pairing，保证默认自动连接。

## 第一百零四轮补充（file 事件不再生成时间线文件卡）

- `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/ConversationRowMapperTest.java`
  新增 `browserFileEventWithoutFileListOnlyIsNotRenderedInTimeline`：
  `code_mode.browser` 的截图 `file` 事件不再落成 `artifact` 行；
  `documentArtifactRowCarriesFileInfoPreviewUrls` 保护文档产物行从
  `fileInfo[0]` 读取 `previewUrl / downloadUrl / path / title / size`。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/CliArtifactMaterializerTest.java`
  的 `shouldEmitSingleFileEventWithoutAbsolutePath` 新增
  `fileListOnly=true` 断言：CLI 产物只同步文件索引。
- `ui/src/conversation/render/ConversationRowView.test.tsx` 新增
  “有 URL 的 artifact 行渲染文件卡 / 无 URL 的 artifact 行不渲染”两条用例。
- `ui/src/components/ActionView/workspaceFiles.test.ts` 新增
  “没有 URL 的 artifact 行不进入文件侧栏”，保护文件侧栏不再出现死文件。

## 第一百零五轮补充（workspace 文件预览版本化与缓存对账）

- `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/agent/AgentWorkspaceControllerTest.java`
  保护内容端点的三种缓存语义：`v` 匹配走 immutable、旧版本走 no-cache、
  `If-None-Match` 命中返回 304。
- `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/file/WorkspaceFileApplicationServiceTest.java`
  新增版本透传断言：`files/tree` / `files/stat` 返回 `version`，内容 URL 带 `v`。
- `ui/src/services/agentWorkspace.test.ts` 保护 `toChatWorkspaceFile` 不丢
  `version` / `modifiedAt`。
- `ui/src/components/ActionView/workspaceFiles.test.ts` 新增“同路径工具卡文件与
  workspace 文件共用路径身份，并保留最新版本”用例。
- 同文件新增“workspace 清单的版本化 URL 不被当前运行工具卡快照覆盖”用例。
- `ui/src/components/ActionView/fileTabFreshness.test.ts` 保护 catalog 新版本 URL
  覆盖工具卡旧快照 URL；catalog 缺失时才保留 tab 兜底。
- `ui/src/pages/Home/useSessionWorkspaceFiles.test.tsx` 新增 `workspace.watch`
  缺 `changedPath` 时重读整份清单、带 `changedPath` 时只 stat 受影响文件、
  `invalidated` 通知重读整份清单，以及 stat 失败回退整树重读的用例。
- `SessionProjectionServiceTest` 新增 `workspaceWatchNoticePublishesDirectlyAfterRunSubscriptionCompleted`：
  run 终态关闭 Agent 事件订阅后，watcher notice 仍能送达当前观察流。
- `LocalFsWorkspaceStoreTest` 新增 `reportsSameVersionForListStatAndOpen` 与
  `versionChangesAfterFileIsModified`：list / stat / open 版本一致，文件变化后版本变化。

## 第一百零六轮补充（资源预算与终态修复，R1–R34）

- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/budget/RunBudgetWiringTest.java`
  保护 run 级预算挂载、树级预扣与子 Agent 累计消耗收口。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolObservationBudgetTest.java`
  保护工具结果按字节而非字符计量、中文内容不再按名义上限 3 倍入模，以及媒体总预算超限转占位。
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/llm/LlmControlTagSanitizerTest.java`
  保护流式控制标记未闭合时的有界扣留、跨 chunk 状态延续与线性复杂度。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/tool/mcp/McpToolNamePolicySegmentTest.java`
  保护纯中文工具名回退为稳定短 hash、超长截断去尾分隔符，以及撞名注册稳定后缀。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/llm/content/ModelContentCodecTest.java`
  保护脏数据走宽松解码降级、不打断历史会话重放，写入侧仍严格校验。
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/workspace/AssetPlaceholderExpanderTest.java`
  保护字面量 `[Image #1]` 无附件时放行、缺 slot 时拒绝。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/planmode/TaskStopScopeTest.java`
  保护 `task_stop` 的 `oneOf` 恰好二选一、`recursive` 不扩展范围，以及旧 `task_id` deprecated 参数别名仍可用。
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/artifact/FileArtifactUploaderTest.java`
  保护产物写入路径与大小边界。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/RunSqlToolTest.java`
  保护并行查询落盘文件名不再同秒覆盖。
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/conversation/display/ToolDisplayProjectorTest.java`
  保护工具卡展示未知终态与输出截断标记。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/trigger/events/InternalEventSecurityNonceTest.java`
  保护 nonce 按来源隔离、时间窗过期与条数上限淘汰。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/trigger/events/WebhookBodySizeFilterTest.java`
  保护验签前请求体超限即返回 413。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/trigger/events/EventGatewayAdaptersTest.java`
  保护 GitHub 事件 summary 截断到列长度。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/events/EventIngestApplicationServiceTest.java`
  保护事件重放 CAS、`PROCESSING` / `SUPERSEDED` 终态与换 eventId 重试不再永久卡住。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ExecCommandToolTest.java`
  保护 `exec_command` 的 `cwd` 生效，以及 pipe 模式取不到退出码时返回未知而非 0。
- `Cute-agent-app/src/test/java/org/wwz/ai/config/RunSettlementWatchdogTest.java`
  保护多实例看门狗按实例身份与心跳租约判定，不抢写他实例仍在跑的 run。
- `Cute-agent-app/src/test/java/org/wwz/ai/config/cute/BoundedCapabilityRetrySchedulerTest.java`
  保护重试调度器 schedule 与 put 原子化，不丢重试。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/CodeModeToolIntentTest.java`
  保护 code-mode 失败总数不被 20 条展示上限截断。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentExecutionLedgerRepositoryTest.java`
  保护标题回填与 upsert 不覆盖 `custom` 标题或更新更晚的标题。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/FeaturedConversationPublicQueryApplicationServiceTest.java`
  与 `FeaturedConversationPublicControllerTest.java` 保护精选 replay 旧端点兼容转调新实现。
- `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/channel/binding/ChannelBindingQrServiceTest.java`
  保护扫码先落 `COMPLETED` 再起连接，起连接失败标 `FAILED` 可重试。
- `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/file/WorkspaceWatchRegistryConcurrencyTest.java`
  保护 fanOut 并发注销安全、订阅失败不留僵尸监听、注册不持全局锁做文件系统 IO。
- `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/SessionTitleApplicationServiceTest.java`
  保护手改标题标 `custom` 后 AI 不再覆盖。
- `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/browser/bsk/BskCliRelayTest.java`
  保护窗口关闭 `stopped` 为空数组时不回退误杀同名窗口。
- `cute-tool/tests/test_document_providers.py`
  保护文档抓取响应体有界读取，超限即中止。
- `cute-tool/tests/test_shell_session.py`
  保护 Shell 输出环形缓冲有界、截断标记与 `SHELL_MAX_BUFFER_BYTES` 配置。
- `cute-tool/tests/test_e2b_session_sync_security.py`
  保护沙箱文件同步先校验大小、保留可执行权限位。
- `cute-tool/tests/test_docread_import_no_side_effect.py`
  保护 docread 模块 import 不再创建目录。
- `ui/src/components/openui/openUiValidation.lazy.test.ts`
  与 `openUiValidation.test.ts` 保护 legacy spec 懒加载、不可渲染程序只解析一次。
- `ui/src/conversation/data/pendingCommandRegistry.test.ts`
  保护乐观命令本地账本有条数和长度上限，超限给出明确提示。
- `ui/src/utils/taskArtifacts.preview.test.ts` 保护“一份带 relativePath、一份只有
  下载地址”的同一文件仍合并成一张卡。
- `cute-tool/tests/test_e2b_session_sync_resilience.py` 保护 Windows 文件占用时的
  替换重试、manifest 的锁内合并、恢复下载失败降级为 `partial`，以及下一轮仍会
  重试 `pending_retry` 中的文件。
- `SessionProjectionTest#contextUsageChangesEmitStateWithoutTouchingRows` 与
  `ConversationLiveProjectorTest#contextUsageFrameBecomesSessionStateWithoutNoticeRow`
  保护“`context_usage` 进会话 state、不生成 notice 行”；`SessionInboxBaseAgentDrainTest`
  新增“同一 run 重复 claim 必须立即 ACK”的断言，防止已投递消息被累加成 FAILED。
- `SessionProjectionTest#snapshotAndStateSyncKeepContextUsage` 保护快照和状态增量
  都不能丢掉上下文用量；`SessionInboxMapperIntegrationTest#exhaustedFailureCanStillBeClosedAsDeliveredIdempotently`
  保护 `FAILED` 行仍可被 ACK 收口、重复 ACK 幂等。

### 会话权威模型（2026-12-16）

- `AgentExecutionRecorderCreateRunTest#acceptedRunIsReusedInsteadOfInsertingAgain`
  与 `#sameRequestIdInAnotherSessionIsRejected` 保护“准入即事实”与仓储幂等兜底：
  submit 先落 run，同一 requestId 重复创建只复用不重复插入、不重复累加 `run_count`，
  跨会话复用被拒绝。
- `ConversationSessionStateInputRoutingTest` 保护 `inputRouting` 投影：运行中 guide、
  HELD 队列 choice、空闲 startNow。
- `ConversationRewindApplicationServiceTest` 保护账本级撤销只允许“最后一轮且已结束”，
  运行中与其他会话的请求必须拒绝。
- `ui/src/conversation/data/optimisticCommands.test.ts` 保护临时轮次的生成、按
  turnId / 队列项回收，以及停止后同身份收敛为 stopped。
- `ui/src/utils/chat/subAgentRoster.test.ts` 保护子 Agent 入口与计数以服务端
  `subagents` 投影为准，历史行未加载完整时仍显示 5 个而不是 2 个。

### 执行账本 run 身份幂等（2026-12-15）

- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/AgentExecutionRecorderCreateRunTest.java`
  `#initializeRunBindsPrebuiltRunWithoutCreatingAgain`、`#initializeRunRejectsMismatchedPrebuiltIdentity`、
  `#initializeRunCreatesOnceWhenNoPrebuiltId`、`#initializeRunFailsWhenCreatorReturnsNull`
  保护“一个 run 只有一个创建者”：准入预建的 `ledgerRunId` 在派发阶段只校验绑定、不再创建，
  归属不匹配或创建失败时明确失败；无预建身份的入口才创建一次。
- 同测试类 `#insertWithoutGeneratedIdLooksUpPersistedRunAndCountsOnce`、
  `#concurrentDuplicateInsertReusesSameSessionRunWithoutCountingAgain`、
  `#insertWithoutGeneratedIdAndLookupReturnsNullFailsWithoutCompensation`
  保护仓储层确定性幂等：按 `requestId` 回查复用、拿不到主键明确失败并补偿，
  不再依赖 MySQL 驱动 `ON DUPLICATE KEY UPDATE` 的受影响行数语义。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentExecutionRunIdentityMySqlIntegrationTest.java`
  在真实 MySQL 下保护准入预建、派发绑定、重复创建不重复计数、LLM/工具挂载到主 run、
  终态收口与派发前失败收口。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentRunIdentitySessionProjectionRegressionTest.java`
  保护主 run 带最终答复与工具卡、随后后台结果 run 插入时，冷/热投影都保留主轮且不残留 `RUNNING`。
- `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/query/GptQueryApplicationServiceTest.java`
  保护准入成功后发布非空 `ledgerRunId`，以及派发失败时按已知 `runId` 收口。

### 会话标题 AI 命名（2026-12-14）

- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/conversation/GeneratedTitleParserTest.java`
  保护 `<think>` 清洗、fenced / 裸 JSON、纯文本首行、泛化标题拒绝与超长截断。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/conversation/SessionTitleGeneratorTest.java`
  保护配置模型 → 会话模型 → 默认模型的回退顺序、流式标题调用（不走非流式 `complete`，超时取消底层流）、推理模型标题输出预算（8192，且不超过模型上限），以及失败返回 empty。
- `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/SessionTitleApplicationServiceTest.java`
  保护首轮调度、`delegated/custom/generated` 跳过、后台唤醒/短输入跳过、
  `latest_request_id` 写回守卫和 `session_title` 通知。
- `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/SessionProjectionServiceTest.java#sessionTitleNoticePublishesAfterRunSubscriptionCompleted`
  保护 run 终态关闭事件总线订阅后，晚到的 AI 标题仍推送到已打开的会话行观察流。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/AgentExecutionRecorderCreateRunTest.java`
  保护首轮 `first_input`，以及后续 run 不覆盖 `custom` / `delegated` 标题。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SubAgentSessionPortAdapterTest.java`
  保护父 Agent 的 `description` 落成 `delegated`，空描述回落 `default`。
- `ui/src/pages/Home/homeState.test.ts` 保护 `custom > delegated > generated >
  first_input > default` 的前端合并优先级；侧栏行内重命名入口由
  `ui/src/pages/Home/ConversationSidebar.test.tsx` 与动作菜单测试保护。

### 子 Agent 停止不中断与规范文案（2026-12-14）

- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolBatchRunnerTest.java#agentDispatchCancellationMustNotInterruptAgentLogicThread`
  保护 `Agent` 派发 future 只取消等待、不中断子 Agent 逻辑线程；普通工具仍允许
  `cancel(true)` 释放阻塞资源。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentRunnerLifecycleTest.java#cancelledRunUsesCanonicalStopSummaryAndReturnsStopped`
  保护子 Agent 中途取消时，子会话 `result` 与账本摘要都使用
  `ExecutionLedgerConstants.STOPPED_USER_FACING_SUMMARY`，并返回结构化
  `STATUS_STOPPED` 与 `PARENT_CANCELLED` 原因码，不再把续跑提示推到子会话预览。

### WebFetch / DeepSearch 共用回退链（2026-12-14）

- `cute-tool/tests/test_web_fetcher.py` 保护搜索侧抓取链保持为 `AUTO_PROVIDER_ORDER` 的子序列、HTML/PDF 按 Exa → Tavily → Firecrawl → AnySearch → Diffbot → Tavily keyless → Exa MCP → Parallel MCP → Jina 回退、Office/CSV 只走支持该格式的子链；同时保护 HTML 直连 403/连接失败后进入兜底、全部失败时保留原始 404/403/传输错误与 `upstreamStatus`，以及带 `url_validator` 的 DeepSearch 不发送不安全 URL。
- `cute-tool/tests/test_document_providers.py` 保护 AnySearch Extract、Exa MCP `web_fetch_exa`、Parallel MCP `web_fetch` 的请求参数、响应解析与 provider 错误映射。
- `cute-tool/tests/test_url_fetch_cache.py` 保护 DeepSearch 并发章节对同一规范化 URL 的兜底抓取只触发一次，并复用成功/失败缓存。
- `cute-tool/tests/test_deepsearch_engine_selection.py` 保护搜索结果正文策略：provider 正文足够且无截断标记时跳过 WebFetch，正文为空/过短/带截断标记时全部走 WebFetch，抓取失败保留 provider 正文。

### ZCode Agent 派发对齐（2026-12-14）

- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/AgentDispatchContractTest.java`
  保护 `agent` 输入 schema（`description` 必填、`subagent_type` 可选且动态 enum）、`completed / async_launched` 模型输出、无 `outputFile` / `canReadOutputFile` 与工具描述结构。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentReadyGateTest.java`
  保护后台 ACK 必须等子会话就绪；setup 失败、ready 前取消不会返回 `async_launched`，且不残留 running 任务。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentDispatchTest.java`
  保护 `launch -> run | start` 分叉及 `parentToolUseId` 透传。
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/BackgroundAgentLedgerStatusTest.java`、
  `BackgroundSubAgentCancelledSettlementTest.java`
  保护后台 ACK 即工具调用完成、后台终态不覆盖父工具账本行，以及取消结算。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/planmode/SendMessageToolTest.java`、
  `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/planmode/TaskStopScopeTest.java`、
  `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SendMessageResumeTest.java`
  保护 `send_message` 必填字段与 `delivery` 输出、`task_stop` 用 `oneOf` 约束 `agent_id` / `session_id` 恰好二选一、旧 `task_id` 仅执行入口 deprecated alias、不暴露 `recursive`、后台续跑等 ready gate。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/tasklist/BackgroundTaskNotificationTest.java`
  保护无 `output-file` 的 `task-notification` XML、`<task-id>` 为 agentId、`<usage>` 内嵌 token/tool/duration。
- `ui/src/utils/chat/subagent.test.ts`、`ui/src/utils/chat/agentRuntimeProjector.test.ts`、
  `ui/src/conversation/render/toolCardModel.test.ts`、`ui/src/conversation/protocol/rows.test.ts`、
  `ui/src/components/Dialogue/tools/SubAgentToolCall.test.tsx`
  保护 `async_launched / isAsync / backgroundTaskId / totalTokens`、ZCode 文本与旧协议兼容、终态单向锁、`SendMessage` delivery、`errorMsg` 回退与异步卡展示。
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/conversation/display/ToolDisplayProjectorTest.java`、
  `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/ConversationRowMapperTest.java`、
  `ui/src/conversation/render/toolCardModel.test.ts`、`ui/src/conversation/protocol/rows.test.ts`、
  `ui/src/components/Dialogue/tools/toolRegistry.test.ts`
  保护工具卡展示归类：`agent_list` / `skills_search` / `list_data_sources` / `recall_schema` /
  `tool_search` / `list_mcp_resources` / `session_search` / `get_ui_components` 投影为 `list`；
  `get_model_schema` 投影为 `schema`；`tool_describe` 投影为 `describe`；
  `memory` 投影为 `keyvalue`；`run_sql` 投影为 `table`；`read_mcp_resource` 投影为 `read`；
  图片生成 / OCR / 画布投影为 `artifacts`；browser 裸 JSON 不生成预览摘要；
  `task_stop` 投影为 `task_stop`；`send_message` 的所有投递模式投影为 `message`；
  `agent` / `task` 只有带真实派发身份才生成 Agent 卡；终端族五工具 / Search / Todo / Message /
  Plan / AskUser / Skill / MCP / List / Schema / Describe / Artifacts 只读
  `display.kind` 的封闭字段，未知字段在 wire 边界被丢弃；`code_execution` 卡片保护
  入参代码保持原样、出参直接显示最终结果且不渲染状态/截断等附加字段。

### 执行轨迹懒加载与读路径性能（2026-12-15）

- `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/SessionProjectionServiceTest.java`
  - `resolveTurnIdForRequestUsesRunSummaryWithoutScanningRuns` / `resolveTurnIdForRequestRejectsRunFromAnotherSession`
    保护按 `requestId` 查 run 摘要取轮次，不再扫描 run 列表，且跨会话 requestId 返回空；
  - `queryTurnRowsColdUsesDirectTurnQuery` / `queryTurnRowsColdKeepsResumeRunsInSameTurn`
    保护按 `turnId` 直查整轮并保留同一 turn 的 resume 续跑段、不调用全会话 run 扫描；
  - `queryTurnRowsColdFallsBackForLegacyRunWithoutTurnId` 保护缺少 `turn_id` 的历史数据仍有界兼容回退。
- `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/SubagentDirectoryApplicationServiceTest.java`
  保护目录翻页不再调用三路各 500 条全量名册（`queryDirectSubagents` /
  `findBackgroundTasksByParentSessionId` / `queryDirectSubagentDispatches`），当前页只补
  页内子会话元数据；同时覆盖无子会话后台任务、degraded 保留 lastKnown 与 revision 幂等。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/infrastructure/LocalFsWorkspaceProviderTest.java`
  保护 `includeDirectories=true` 只返回当前层目录/文件、子目录按 `path` 展开、忽略目录不进入，
  以及条目数刚好等于 `limit` 时不误报截断；`WorkspaceFileApplicationServiceTest` 保护
  `includeDirectories` 默认兼容与透传。
- `ui/src/components/Dialogue/AgentDetailPanel.test.tsx` 保护面板未打开时普通子会话订阅
  `enabled=false`；`ui/src/components/ChatView/AgentPreviewTab.test.tsx` 保护来源会话只读
  已有 projection、不新建 live 连接。
- `ui/src/components/ActionView/useWorkspaceDirectoryBrowser.test.tsx` 保护打开才加载根层、
  展开只请求该目录、缓存复用、watcher 变化按目录防抖刷新、`invalidated` 裁剪子树、
  未启用不请求与切换会话清空；
  `WorkspaceFileTree.test.tsx` 保护折叠/加载/错误/空目录/截断提示；
  `workspaceFiles.test.ts` 保护精确 `statFile` 路径解析；`useSessionWorkspaceFiles.test.tsx`
  保护未显式加载完整清单时事件不触发整树扫描。
- 工具模型可见内容块补充（2026-12-16）：
  `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/llm/content/ModelContentCodecTest.java`
  保护内容块 JSON 编解码与未知块跳过；`ModelContentBudgetTest.java` 保护 8 个媒体块、
  10MB 单媒体上限与超限文本占位；`WorkingMemoryContentBlocksTest.java` 保护工作记忆
  完整媒体写入与 hydrate；`Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/SpringAiMessageMapperMediaTest.java`
  保护 Provider 图片映射与视频/文件/资源链接降级；
  `ToolInvocationLedgerToolResultTest.java` 保护账本 `withoutBinary()` 审计投影；
  `evals/agent/src/cute_evals/tool_content.py` 及 task review / process view 测试保护
  Python 侧 `modelContent` 回退。

### E2B Shell 会话恢复与文件流式传输（2026-12-19）

- `cute-tool/tests/test_e2b_session_sync_resilience.py` 保护小文件批量/大文件独立成批、
  `FileChunkStream` 重试可重复打开、`files.read(format="stream")` 流式落盘、size/hash
  校验失败保留旧文件、异常清理临时文件和禁止 `format="bytes"` 回退。
- `cute-tool/tests/test_bash_sandbox.py` 保护 skill 下载走流式并校验远端 `size` 与 `sha256`，
  以及上传入口统一使用流式分类。
- `cute-tool/tests/test_shell_session.py` 保护 `yield_time_ms` 观察窗口不因输出提前结束、
  PTY sentinel 终态、前台完成不写 completion、后台完成/终止才写 completion、截断
  cursor 只推进已返回字节、账本跨进程恢复（含后台标记）、恢复失败标记
  `SHELL_SESSION_LOST`、owner 不匹配拒绝接管和重连 reader 代际竞态。
- `cute-tool/tests/test_shell_process_cleanup.py` 保护进程归属五条件确认、PID 复用/缺标记/
  cwd 越界/非后代转 `orphan_unconfirmed`、最深后代优先、只清理 confirmed 进程和
  `commands.list` 仅作候选发现。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ExecCommandToolTest.java` 保护
  运行中 `ok=false`、前台终态不登记后台任务、非零退出码后台任务转 `failed`、PTY 命令失败 `ok=false`；
  `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/factory/ToolOutputSchemaTest.java`
  保护 `exec_command` / `write_stdin` 输出 schema。
- `cute-tool/tests/test_shell_session.py` 保护 PTY 输出过滤器：分段 OSC/CSI、shell 提示符、内部
  wrapper 回显和 stdin echo 不进入 `output`，命令结果本身保持完整。
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipelineObservationTest.java`
  保护 shell 会话运行中状态（`running_command`）不被 `ok=false` 误判失败；
  `ToolDisplayProjectorTest` / `ui/src/components/Dialogue/tools/toolRegistry.test.ts`
  保护 `exec_command` / `write_stdin` / `code_execution` / `code_mode` / `host_cli`
  五个终端族 display kind 的独立投影与渲染；`code_execution` 出参由 `ExecuteOutput`
  直接展示最终结果；`ToolDisplayProjectorTest` 同时保护 Python 诊断字典 stdout
  收敛为最终输出、`code_mode` 的 `preview` 截断 JSON 提取主输出并隐藏外层诊断字段
  （`display` 与兜底 `output.text` 同步收敛），
  以及 `code_execution` JSON 信封提取 `stdout`。

### 工具卡展示收敛（2026-12-20）

- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/conversation/display/ToolDisplayProjectorTest.java`
  保护 `browser` 命令拼接、stdout 输出与失败原因提取，`image_generation` 产物 URL 且
  不输出生成结果文本，`image_ocr` 只输出识别文本且参数仅保留 `file_path`，
  `canvas_publish` 顶层文件字段投影为 artifacts 文件卡，以及旧 `Bash` 映射为
  `exec_command` 且不展示 `workspace_sync` 等 JSON 包装。
- `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/ConversationRowMapperTest.java`
  新增 `imageGenerationFileEventIsNotRenderedAsLiveArtifactRow` 与
  `imageGenerationDirectoryArtifactIsNotRenderedInTimeline`，保护图片生成的索引型
  file 事件在实时与冷回放两条链路都不会多生成临时 artifact 卡；新增
  `imageGenerationReplayToolResultCarriesArtifactRefsToArtifactsDisplay`，保护回放的
  `tool_result` 事件带 `artifactRefs` 时能映射成 `artifacts` 展示并携带预览 URL。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolInvocationProjectorStatusTest.java`
  新增 `failedBrowserReplayKeepsStructuredErrorDetail` 与
  `failedBrowserWithoutStructuredResultFallsBackToErrorCode`，保护 `browser` 失败回放
  保留 `detail.stderr` 完整原因，无结构化结果时才回落到错误码。
- `ui/src/components/Dialogue/tools/toolRegistry.test.ts` 保护 Browser 失败卡可展开并
  展示具体原因、图片生成卡显示 `generated-image-strip` 且不显示旧文本、MCP 非 compact
  结果进入可滚动代码块（保留换行/复制，不再截断前 8 行）。
- 2026-12-20 补充：`Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/mcp/registry/McpToolResultFormatterTest.java`
  保护 MCP 文本 + `structuredContent` 同时保留、空值不追加伪块、图片转 `ImageBlock`
  且展示文本不泄漏 base64、文本/图片顺序、audio / embedded resource / resource_link
  转换与错误前缀，以及 modern MCP 内容类型转换。
- `ui/src/components/ActionView/FilePreview.test.ts` 保护任务预览主文件解析：目录命中
  优先用目录文件，目录未命中时 `artifacts` 回退到 `display.files[].url`，非产物卡保持
  无主文件；`ui/src/utils/taskArtifacts.preview.test.ts` 保护 `normalizeToolDisplayFile`
  保留 URL、MIME 与相对路径；`ui/src/components/Dialogue/tools/toolMeta.test.ts` 保护
  `image_generation` 展示名为“生成图片”。
- `ui/src/components/ai-elements/code-block.test.tsx` 保护 CodeBlock 首帧直接输出完整
  代码、不出现 Loading 占位，并区分自动换行与横向滚动布局；`ui/src/lib/shikiTokens.test.ts`
  保护 `peekTokenizedCode` 同步命中缓存且不触发额外分词。
- `ui/src/components/Dialogue/tools/toolMeta.test.ts` 保护 `toolCallIntent()` 只读代码型
  工具的 `intent`、兼容流式未闭合 JSON、空白回退；`toolRegistry.test.ts` 保护
  `exec_command` / `write_stdin` / `code_execution` / `code_mode` / `host_cli` /
  `browser` / `agent_browser` 摘要优先展示 intent、没有 intent 时展开后仍保留命令/源码摘要，
  以及所有工具卡头部摘要/次级文本/文件 chips/diff 计数在展开后不收回；
  终端/浏览器命令与输出使用 `text-ui-caption` 字号。
- `ui/src/conversation/protocol/rows.test.ts` 保护 `web_search` display 白名单与结果字段
  清洗；`ui/src/components/Dialogue/tools/toolRegistry.test.ts` 保护 WebSearch 折叠摘要
  显示「聚合检索「query」」与耗时、展开显示站点标题/域名/链接且不输出原始 `hits` JSON，
  以及失败卡可展开显示具体错误；`ToolDisplayProjectorTest.projectsWebSearchHitsForFrontendList`
  保护 `WebSearch` 投影为 `web_search` 并解析域名（去 `www.`、保留子域、坏链接降级）。
- `rows.test.ts` 同时保护 `web_fetch` display 白名单（`url / domain / durationMs`，
  丢弃 `content` 等未知字段）；`toolRegistry.test.ts` 保护 WebFetch 卡显示
  「阅读 `<domain>`」与耗时、整段可点击新标签跳转、不输出正文和旧「搜索/查找」文案，
  以及缺域名回退完整 URL、失败态保留错误原因；`ToolDisplayProjectorTest.projectsWebFetchAsReadableLink`
  保护 `WebFetch` 投影为 `web_fetch`，最终 URL 优先、入参 URL 回退、域名去 `www.` 与耗时解析。
- 站点图标：`ui/src/components/Dialogue/tools/toolRegistry.test.ts` 保护 WebSearch 卡片
  优先使用搜索源返回的 `faviconUrl`，源未提供时请求 `/api/agent/favicon?domain=...`
  而非直连站点 `/favicon.ico`；`WebSearchFaviconFieldTest` 保护 Tavily 请求
  `include_favicon=true`、Exa `favicon` 与 Brave `meta_url.favicon` 解析，并拒绝非 http/https；
  `ToolDisplayProjectorTest.projectsWebSearchHitsForFrontendList` 保护 `faviconUrl` 透传与缺省；
  `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/conversation/favicon/FaviconResolverTest.java`
  保护首页 `<link rel="icon">` 发现、根域名与 `www` 互为回退、拒绝 HTML 假图标与截断图标、
  拒绝内网/畸形域名；`FaviconApplicationServiceTest.java` 保护成功/失败结果缓存、空白域名不抓取、
  重启后磁盘缓存复用与同域名并发请求合并；
  `AuthenticationFilterTest.faviconEndpointRemainsAnonymousToJwtFilter` 保护 `<img>` 匿名访问；
  `OutboundUrlGuardPinnedFetchTest.faviconFetchFollowsRedirectAndReturnsContentType` 保护
  重定向跟随、最终 URL 与 Content-Type 透传。

### WebSearch 时间筛选、图片与 DeepSearch 来源元数据（2026-12-20）

- Java WebSearch：`WebSearchDateRangeTest` 保护 schema 只暴露 `start_date/end_date`、日期与
  起止顺序校验、Tavily/Exa/Brave/Firecrawl 日期映射、相对窗口匹配及 `provider/query/unsupported`
  降级；`WebSearchToolDescriptionTest` 保护描述注入当前日期/时区且不写冗长“尽力而为”说明；
  `WebSearchImageTest` 保护 `include_images=true` 时 Tavily/Exa/Firecrawl 图片 URL 解析与默认关闭；
  `ToolObservationFormatterTest` 与 `ToolDisplayProjectorTest` 保护顶层 `timeFilter/imageResult`
  只出现一次、模型文本输出 `Published/Author/Images`、前端 display 输出
  `publishedDate/faviconUrl/imageUrls` 且不泄漏 `author/timeFilter`。
- Java DeepSearch：`DeepSearchMetadataTest` 保护 `SearchDoc` 顶层字段与 `data` 兜底读取、
  `DeepSearchStageEventMapper` 与 `DeepSearchStructuredResultBuilder` 透传
  `publishedDate/faviconUrl/author`，以及 observation `## Sources` 的短年份与 `unknown` 不伪造。
- Python：`test_search_time_metadata.py` 保护 provider 日期/图片/元数据解析、router fallback
  时间语义优先级、DeepSearch 章节 `date_scope`、action 日期校验、reviewer/light reflection
  继承与越界丢弃、WebFetch 只补缺失元数据且不覆盖 `timeFilter`、`dateScopeMatch` 计算、
  大纲/推理 prompt 注入当前日期时区，以及 `/web_search` 顶层 `timeFilter/imageResult`
  与命中元数据；`test_web_search_providers.py`、`test_search_router.py`、
  `test_deepsearch_query_process.py`、`test_deepsearch_iterative_flow.py`、
  `test_deepsearch_engine_selection.py`、`test_source_ledger.py`、`test_web_search_api.py`
  保护既有 provider 请求、回退、DeepSearch 迭代、账本与 API 契约不退化。
- `cute-tool/tests/test_truncate_files_metadata.py` 保护 `truncate_files()` 重建 `Doc` 时不会把
  `to_dict()` 的顶层元数据投影当作 `Doc` 构造参数，同时保留 `publishedDate / author /
  dateScopeMatch`、`unique_id` 与截断后的正文，防止 DeepSearch 章节摘要因元数据投影报错。
- 前端：`rows.test.ts` 保护 `web_search.hits` 的 `publishedDate/imageUrls/faviconUrl`
  白名单与 `DeepSearchSource` 元数据清洗；`toolRegistry.test.ts` 保护 WebSearch 卡片日期标签
  与最多 3 张缩略图、未请求或无图时不显示图片墙；`deepSearch.test.ts` 保护
  `MESSAGE.Doc` → `DeepSearchCardItem` 透传并过滤 `unknown`；`SearchListRenderer.test.tsx`
  保护 DeepSearch 来源卡显示 favicon 回退与短日期且不展示 `author/timeFilter`；
  `toolCardModel.test.ts` 保护 DeepSearch 行模型携带来源元数据。

### DeepSearch 多阶段展示、累计结果与报告预览（2026-12-20）

- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/conversation/display/ToolDisplayProjectorTest.java`
  新增 `projectsDeepSearchNestedDocsAcrossQueries`（递归展开按查询分组的嵌套 docs，来源不再为空）
  与 `projectsDeepSearchChapterStreamingFlag`（`chapterStreaming` 透传前端时间线）。
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/common/DeepSearchStructuredResultBuilderSnapshotTest.java`
  新增 `payloadCarriesReportFileMetadata` 与 `liveStagesAccumulateQueriesAndResults`，保护报告输出携带
  `reportFileName/reportSaved`，以及实时 `extend/search` 阶段累计查询方向与来源、不丢失前面阶段结果。
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/common/DeepSearchMetadataTest.java`
  与 `DeepSearchToolInvocationProjectorTest` 保护阶段累计结果、来源元数据与投影；`ToolObservationFormatterTest`
  新增 `deepSearchMentionsSavedReportFile` 与 `deepSearchDoesNotClaimUnsavedReport`，保护
  `## Output File` 只在确认落盘时提示“直接引用、无需重复写入”，上传未确认时明确禁止声称已落盘。
- `ui/src/utils/deepSearch.test.ts` 新增 `report 阶段保留累计来源、章节和查询方向`，
  保护报告阶段不清空已有搜索方向、来源与章节；`ui/src/components/Dialogue/DeepSearchPreviewItem.test.tsx`
  保护对话区只保留主工具卡与章节卡，不再内联搜索方向、来源、章节正文或报告正文，
  并保护章节卡的标题、状态与“点击在右侧查看”文案。
- `ui/src/pages/Home/useSessionWorkspaceFiles.test.tsx` 保护会话文件清单的 `workspace.watch` 重读、
  失效通知整树刷新与 stat 失败回退；`ui/src/components/ActionView/FilePreview.test.ts` 保护目录未命中时
  产物 URL 回退，使 DeepSearch 新报告能在右侧预览中打开而不是退回纯文本摘要。
- `ui/src/conversation/protocol/rows.test.ts` 新增 `keeps tool artifact previewUrl as previewable url`，
  保护工具行 `artifacts[].previewUrl/downloadUrl/relativePath` 归一化后仍带可点击预览地址，避免
  DeepSearch 报告已登记但前端 `normalizeTaskFile` 判成 missing、右侧不自动切换。
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/common/DeepSearchStageEventMapperTest.java`
  新增 `searchStageKeepsCompletedChapterSummary` 与 `chapterSummaryStageCarriesExistingChapters`，
  保护实时 `search` 帧保留已完成章节总结、`chapter_summary` 帧携带累计章节与 `chapterSummary`。
- `ui/src/components/ActionPanel/fileContentRender.test.ts` 新增
  `deep_search 报告阶段有正文时优先流式展示正文，不被来源列表占位`、
  `deep_search 尚无来源和总结时展示进度面板，而不是暂无内容` 与
  `deep_search 报告开始但正文未到时展示生成报告进度`，以及
  `deep_search 章节 tab 按 chapterId 展示指定章节`；保护 `DeepSearchProgressPanel`
  兜底、`report` 正文优先与章节 tab 的右侧定位。
- `ui/src/conversation/render/ConversationRowView.test.tsx` 新增
  `drops a deep_search artifact row that duplicates the tool card`，保护 DeepSearch
  报告 artifact 不再重复画成对话区文件卡。
- `cute-tool/tests/test_deepsearch_refusal.py` 新增 `strips_duplicate_chapter_title_from_summary`、
  `strips_duplicate_chapter_title_with_order_prefix`、
  `keeps_summary_when_first_line_is_not_the_title` 与 `merge_chapters_emits_single_chapter_heading`，
  保护章节总结首行与标题重复时报告只保留一个 `## N. 标题`。
- `ConversationRowMapperTest` 新增 `artifactUnderAnyToolCallIsDroppedWithoutToolNameAllowlist`、
  `artifactPayloadToolCallIdIsAlsoTreatedAsIndexOnly` 与
  `standaloneArtifactWithoutParentToolCallStillRenders`，保护“产物按父子身份去重”而不是按工具名：
  DeepSearch / OCR / 多模态 / 代码执行 / 任意未来工具只要同轮有工具卡，artifact 就不再单独成卡；
  没有父工具卡的独立文件产物仍然保留。
- `DeepSearchStageEventMapperTest` 新增 `iterationTraceSurvivesResponseAndResultMapRoundTrip`，
  保护 `iterations / stopReason / summaryVersion` 在阶段响应与 `searchResult.chapters[]` 中往返不丢字段。
- `cute-tool/tests/test_deepsearch_iterative_flow.py` 新增迭代轨迹断言：每轮 review 缺口、search 查询与
  新增来源、edit 版本号与操作片段都会进入 `ResearchState.iterations`，并覆盖
  `SUFFICIENT / NO_NEW_EVIDENCE / MAX_ROUNDS` 三条停止路径。
- `ui/src/utils/deepSearch.test.ts` 新增 `章节工作区归一化迭代轨迹并保留未知停止原因`；
  `DeepSearchPreviewItem.test.tsx` 新增“已迭代 N 轮 + 停止原因短标签”；
  `DeepSearchChapterPanel.test.tsx` 保护右侧研究过程默认展开最新一轮、历史折叠、未知枚举不崩溃。
- DeepSearch 实时收口补充（2026-12-21）：`DeepSearchStageEventMapperTest.reportStageCarriesChaptersWithoutQueryResults`
  保护 `report` 阶段无 `queries/results` 时仍携带 `chapters`；`ConversationLiveProjectorTest`
  新增 `deepSearchCompletionFrameKeepsReportChaptersAndAnswer` 与
  `deepSearchReportFrameWithoutAnswerKeepsEarlierAnswer`，保护 `tool_result` 兜底帧和缺正文的
  `report` 阶段帧不覆盖已有报告与章节；`ui/src/components/ActionPanel/fileContentRender.test.ts`
  新增“deep_search 报告阶段缺正文但已有章节时展示章节面板，不永久转圈”。

### 工作区五文件工具对齐 ZCode（2026-12-21）

- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceTextCodecTest.java`、`WorkspaceStructuredPatchTest.java`、`WorkspaceTextSearchEngineTest.java` 保护 BOM/换行/编码、10MB 以上流式范围读取、`structuredPatch` 生成与算法内超时、Grep 取消/超时、跨块 UTF-8 解码与 context/glob/entries 语义。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceFileAccessToolTest.java`、`WorkspaceEditToolTest.java`、`WorkspaceReadImageLimitTest.java`、`WorkspaceReadDedupTest.java`、`WorkspaceReadStateCrossTurnTest.java`、`SkillFileAccessToolTest.java` 保护五工具的路径边界与 symlink 防逃逸、结构化错误、Read `offset/limit`（含超过 `Integer.MAX_VALUE` 的跨轮状态）、图片透传与超限、先读后写/编辑、stale 与 read-state 隔离。
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/factory/ToolContractCoverageTest.java` 与 `ToolOutputSchemaTest.java` 保护五工具新入参/出参 schema 与基线指纹；`ui/src/components/Dialogue/tools/toolDiff.test.ts`、`toolPreviewSource.test.ts`、`toolRegistry.test.ts`、`ReadInlineContent.test.tsx` 保护新字段驱动的前端工具卡与 diff 渲染。

### 工具入参契约对齐与命名统一（2026-12-22）

- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/planmode/TaskStopScopeTest.java` 与 `ToolInputSchemaValidatorTest` 保护 `task_stop` 的 `oneOf` 恰好二选一：仅 `agent_id`、仅 `session_id` 通过，两者都传或都不传在结构校验阶段失败；不加 `not`，不暴露 `recursive`；旧 `task_id` 仅作为执行入口 deprecated alias。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/planmode/PlanModeToolGuardTest.java`、`PlanModeToolsTest.java` 保护 `exit_plan_mode` 的 `plan` 必填、空值/纯空白失败且不从 `.cute/plan.md` 或 state 读取兜底；成功路径仍写入 `.cute/plan.md` 并进入待审批。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/AgentDispatchContractTest.java`、`SubAgentDispatchTest.java` 保护 `agent` 空 `description` 直接失败、`subagent_type` 可选且从 `SubAgentRegistry` 动态生成稳定排序 enum、省略时默认 `general-purpose`。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/image/ImageGenerationExecutionKernelImplTest.java`、`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ImageGenerationToolTest.java` 与 `WorkspaceImageGenerationServiceTest.java` 保护 `image_generation` 模型 schema 不含 `mode`、`fileNames` 推导 `edits/images`、`maskFileNames` 缺 `fileNames` 时调用网关前失败，以及下游结果/持久化/回放仍保留推导出的 `mode`。
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/common/DeepSearchToolSchemaTest.java` 保护 `deep_search.reportFileName` 必填、`maxLength=20`，描述明确可省略 `.md` 自动补全、补全后不超过 20 个字符（含 `.md`）。
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/factory/ToolContractCoverageTest.java`、`SubAgentDefinitionToolNameContractTest.java`、`ToolCollectionUnknownToolHintTest.java`、`Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/AgentToolCollectionFactoryTest.java` 保护 canonical snake_case 工具名、显式 alias 入口、未知 CamelCase 不自动猜测、数据库种子与契约 baseline 一致。
- `ui/src/components/Dialogue/tools/toolRegistry.test.ts`、`toolMeta.test.ts`、`ui/src/conversation/render/toolCardModel.test.ts`、`ui/src/pages/ToolCatalog/ToolCatalog.test.tsx`、`ui/src/lib/toolIcon.test.tsx` 保护前端只消费 canonical 名称并落到正确工具卡与图标。

### Execution Ledger 读写端口归属（2026-12-25）

- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/memory/WorkingMemoryReplayServiceTest.java` 保护工作记忆回放按 run 读取 LLM、tool、artifact 事实，并保留按 runId 查询 run 的既有写端口路径。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/settlement/DefaultRunSettlementServiceTest.java` 保护结算通过读仓储定位 run 与读取运行中子行，再通过写仓储关闭子行、写入终态。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/AgentExecutionRecorderCreateRunTest.java` 与 `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderFinishRunNullTest.java` 保护 Recorder 的 requestId 幂等回查与完成汇总读取；`Cute-agent-case/src/test/java/org/wwz/ai/application/agent/run/AgentRunStopApplicationServiceTest.java` 保护无活动上下文时的 stop 终态边界。

### Home 文件服务阶段 1（2026-12-29）

- `cute-tool/tests/test_home_paths.py` 保护 owner 校验、cwd 相对解析与 `..` 逃逸/绝对/盘符/UNC/`~`/NUL 拒绝、段名原样保留、`skills/<name>` 回退系统技能根 readonly、symlink 逃逸拒绝，以及 stat/list 游标分页/tree 截断与 knownVersion/read 字节与行切片语义。
- `cute-tool/tests/test_home_denylist.py` 保护密钥类 denylist：`.env`/`.ENV`/`id_rsa`/`credentials.json`/`.ssh/config` 等大小写不敏感、嵌套与 cwd 绕行、symlink 别名拒绝，list/tree 隐藏且不占分页/截断计数，普通文件不受影响，API 层同码 `HOME_PATH_INVALID`。
- `cute-tool/tests/test_home_store.py` 保护 `home_file`/`home_change`/`home_replica`/`home_sync_pending` 四表、懒连接不建库、upsert/delete 与批量记账单事务回滚、home_version、changes_since 上界与 min_change_seq、bulk_index 不写日志、list_files 前缀/游标分页、副本水位线 MAX 守卫不回退与 remote_cursor/baseline_state 旧库 ALTER 迁移、pending 登记/清除、delete_replica、prune_changes 保最新不回退版本、WAL。
- `cute-tool/tests/test_home_sync_scope.py` 保护全 Home 同步黑名单（密钥 denylist ∪ 依赖 ∪ 编译产物 ∪ `.cute/tmp|trash|worktrees` ∪ 执行瞬态源）、`.cute/artifacts` 与一般隐藏文件放行、目录剪枝，以及远端注入谓词源码与本地语义一致。
- `cute-tool/tests/test_fake_e2b.py` 与 `cute-tool/tests/fake_e2b.py` 保护真文件系统假远端（临时目录映射远端根、commands.run 真执行 python 脚本并重映射绝对路径、files 真落盘与真实 mtime、未知 shell 命令 127 不假成功）、`stat_remote_files` 定点 stat，以及 `snapshot_remote_files` 默认旧隐藏语义不变与 `use_sync_scope=True` 全 Home 黑名单模式。

### Home E2B 增量同步阶段 4 步骤 3-5（2026-12-29）

- `cute-tool/tests/test_e2b_home_watcher.py` 保护沙箱 Home watcher：远端 `<workdir>/home` + `<workdir>/.cute-home-sync/`（journal.jsonl/cursor/lock/overflow/pid）布局、启动建基线不回传历史、ensure 幂等与 ready 等待、轮询 stat diff 的改/删/新建 journal 条目（seq/op/path/size/mtime_ns/hash）、黑名单（密钥/依赖/`.cute/tmp`）不进 journal 而 `.cute/artifacts` 进、去抖同 path 合并最新、新建又删除不落条目、stop 哨兵停机、重启断档 overflow 标记与 seq 不回退；假远端真子进程跑通。
- `cute-tool/tests/test_e2b_home_sync_push.py` 保护 Home 镜像 push：owner 映射（`user:<id>` 剥离、`visitor:*` 拒绝共享 Home）、基线重建（剪枝扫描 + bulk_index + 远端 snapshot 比对、全量推 syncable、黑名单不进、artifacts 进、远端多余文件禁删一轮进 pending 下轮删、同内容不重传）、水位线增量改 3 只传 3 清单断言、折叠最新 op、删除同步与禁用删除进 pending 不涨 attempts、超 100MB 跳过明说且水位线推进、基线/journal hash 回声抑制（含远端被删补传）、单文件失败 pending 重试与 3 次隔离退避、extra_paths tmp 一次性上传不记基线且密钥拒绝、日志裁剪/沙箱变化触发重建。owner 锁与冲突副本命名提升到 `home/locking.py` / `home/conflicts.py`，tool_ops 共用。
- `cute-tool/tests/test_e2b_home_sync_pull.py` 保护 Home 镜像 pull：journal 增量下载记账与 produced_paths、冲突矩阵（远端改+本地未越基线覆盖、远端改+本地已改/已删/双方独立新建落 `.conflict-<时间>` 副本本地不动、远端删+本地未改删本地、远端删+本地已改保留冲突）、deletion_sync=False 跳删进 pending 下轮补删且游标推进、自己 push 回声不下载不冲突、游标重置重跑幂等不堆冲突副本、真 watcher 全链回拉、下载失败 pending 游标推进下轮重试、黑名单/超 100MB journal 条目跳过明说、无 journal/overflow 转对账收敛、pull 后 push 不重传。
- `cute-tool/tests/test_e2b_home_callers.py` 保护阶段 4 步骤 6 调用方切换：身份双路校验（路径 owner 与 owner_key 不一致/visitor 指向用户 Home 报错、非 Home 形态回退）、tmp 引用提取、shell cwd Home 逻辑路径、direct allowed roots 含 Home 根、cleanup remote_root 优先 Home、bash 两会话同 owner 交替互见、tmp 按需带入与系统技能落 `.cute-system-skills` 不污染 Home、owner inflight 与并发删除只最后一家 settle 真删、shell/backend Home 执行与 visitor 回退。
- `cute-tool/tests/test_e2b_home_reconcile.py` 保护阶段 4 步骤 7/8：对账兜底（远端同 size 漏检修改、本地未记账修改、双方都改冲突副本、本地删远端、禁用删除延后）、pull overflow/journal 缺失转对账清标记、日志裁剪水位线+保留期与旧副本阻塞、delete_replica 清 pending 命名空间、沙箱重建与裁剪后重连基线重建禁删一轮、黑名单各类不进沙箱而 `.cute/artifacts` 进。性能脚本 `cute-tool/scripts/home_sync_perf.py`（5 万文件改 3 个实测，数字见 cute-tool 运行时契约）。
- `cute-tool/tests/test_home_api.py` 保护 `/v1/home/{stat,list,tree,read}` 契约、错误形状与错误码、tree knownVersion 304 + ETag；`cute-tool/tests/test_service_role_routing.py` 保护 home 路由只挂 api/all、不挂 sandbox。

### Home 工具语义阶段 2 子段 A（2026-12-29）

- `cute-tool/tests/test_home_tool_golden.py` 为 Java 工具测试转 pytest 黄金用例：编解码（BOM 剥离写回保持、GB2312/GBK/GB18030 矩阵、原子写保权限拒 symlink）、structuredPatch（3 行上下文/多 hunk/no-newline/上限超时）、edit 8 级逐级与引号保持/歧义/replace_all 跳宽松级、glob 矩阵（`**/` 零层、brace 字面、字符类不支持、mtime 序截断、VCS/denylist/symlink 跳过）、grep 双引擎一致性（content/count/分页/multiline/only-matching/type 映射/上下文优先级/逗号 glob 分歧/pattern 不 trim/lookahead 分歧/超时/denylist 排除）。
- `cute-tool/tests/test_home_tool_ops.py` 保护 write/edit 服务层：create/update、编码换行 BOM 保持、if-match 冲突 409 不盲重试、edit CAS 重读重应用（外部改动保留、old_string 被改没报 not found 不覆盖）与 3 次冲突副本、字节模式 read GBK 解码标注 encoding 且 edit 写回保原编码、幂等重放不重复记账、home_change/home_version 记账、只读系统技能与 denylist 拒绝、glob/grep 服务形态与错误码。
- `cute-tool/tests/test_home_tool_api.py` 保护 `/v1/home/{write,edit,glob,grep}` 契约、camelCase/snake_case 参数、409 details 与语义错误码形状。
- `cute-tool/tests/test_file_table_op.py` 的 `HomeRegisterRootTest` 保护 `CUTE_HOME_ROOT` 进入 register 允许根且 Home 内文件登记成功。

### Home Java 工具阶段 2 子段 B（2026-12-29）

- `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/adapter/port/CuteToolHomeFileClientTest.java` 保护 Home client write/edit/glob/grep 请求字段（`ifMatch`、幂等键、grep pattern 不 trim）、`structuredPatch`/`casRetried`/`attempts` 解析与 409 `details` 透传。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/WorkspaceHomeWriteEditToolTest.java` 保护 Java write/edit/glob/grep 经 Home client 执行、未读/stale write 拒绝、edit CAS 重应用收敛、`workspace_cd` 进入项目持久化与逃逸拒绝；`WorkspaceHomeReadListToolTest.java` 继续保护 read/list Home 路径与已读 version 登记。

## 前端直连传输补充（uploadFile 封装）

- `ui/src/services/homeTransfer.test.ts` 保护直连三步顺序与传参（apply→PUT 不带鉴权→confirm 回传直传 homePath/hash）、直传失败不 confirm、confirm/apply 失败抛后端文案、skill-parse 不 confirm，以及 attachment/skill/catalog 旧入口返回映射兼容。
