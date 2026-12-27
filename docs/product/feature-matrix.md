---
title: 功能矩阵
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-27
verified_commit: working-tree
scope: product capability inventory
source_zread:
supersedes:
superseded_by:
---

# 功能矩阵

WebSearch 多 provider 路由见 `docs/reference/websearch-provider-routing-contract.md`；图片生成 Grok 路由与编辑模式见 `docs/reference/file-and-image-tools.md`。

## 它解决什么问题

本文把项目“能做什么”按用户可见能力列出来，并指向代码入口和主文档。它回答的是“这个项目有哪些功能”，不是“某段代码怎么实现”。

> 2026-12-27：Cute UI 组件目录收敛到 104 个正式组件。合并项复用原视觉实现，历史旧名映射到正式组件；雷达、热力、漏斗、日历热图和实时图保留独立入口及各自数据契约。固定评测 44/44，Chrome 亮暗主题组件矩阵 104/104、扩展交互 34/34。

## 对话与运行

| 功能 | 用户可见表现 | 代码入口 | 主文档 |
|---|---|---|---|
| 普通对话 | 输入消息，流式看到思考、工具、结论 | `AiAgentController.java`、`GptQueryApplicationService.java` | `request-flow.md` |
| 继续追问 / 注入指导 | 当前 run 中追加用户指导 | `AgentRunInjectApplicationService.java` | `request-flow.md` |
| 乐观发送 | 发送后立即显示临时轮次；同一会话相同文案仍在 pending 时明确提示“上一条相同内容还在发送中，请稍候或修改后再发”，不再静默丢弃；本地待确认账本最多 20 条、单条文本最多 8000 字符 | `pendingCommandRegistry.ts`、`useConversationStream.ts` | `architecture/timeline-render-contract.md` |
| 跟随运行 | 切回正在运行的 session 继续观察 | `AgentRunFollowApplicationService.java` | `frontend-architecture.md` |
| 停止运行 | 停止当前 run | `AgentRunStopApplicationService.java` | `runtime/sse-stream.md` |
| 会话历史 | 查看历史会话、分页、按标题或首条提问全局搜索、回放 | `AgentConversationHistoryController.java` | `request-flow.md` |
| 单轮执行轨迹回放 | 在某一轮最终回复下点击回放，一次请求取回该轮与子 Agent 树；前端复用真实聊天的组件与归约链路快速重放思考、正文、工具卡、HITL 与子会话，不重新执行模型/工具；支持暂停、继续、重播、跳过与退出 | `ConversationTurnReplayApplicationService.java`、`useTurnReplay.ts`、`replayScript.ts`、`AgentDetailPanel.tsx` | `architecture/timeline-render-contract.md`、`architecture/frontend-architecture.md` |
| 会话标题命名 | 首轮展示首条问题截断；首轮后台通过流式模型调用生成更准确的标题（为推理模型的思考 token 预留输出预算）；子会话显示父 Agent 的任务短描述；支持手动重命名且不再被自动覆盖 | `SessionTitleApplicationService.java`、`SessionTitleGenerator.java` | `plans/archive/2026-12/2026-12-14-zcode-session-title-ai-naming-port-plan.md` |
| 智能界面（cute-ui） | 助手回答中的 `cute-ui` 代码块在流式生成期间从首个完整 JSX 子树开始增量显示；尚未流到的数据只用于丢弃式预览占位，静态骨架可先出现；大批布局子节点按帧显示，实时收尾沿用当前界面，保留手动分类选择，新节点带平滑入场动画，中间坏片断保留上一版且不闪错误；围栏定版后再做严格校验、展示诊断并按需自动修复，完成后成为可交互界面。普通图表统一为 `Chart.type` 和行对象数据，迷你图统一为 `Sparkline.type`；专用图表保持独立名字和数据形状。单选、多选分别由 `RadioGroup` / `CheckBoxGroup` 承接原有外观，向导面板由 `Steps` 承接，图标按钮由 `Button` 承接。图片组件展示模型通过搜索拿到的真实 URL，旧 `SearchImage` 消息只显示占位。新增宿主图形/画布/画板/3D/点云/关系图、实时图表/虚拟表格、CodeMirror 代码编辑、TipTap 富文本、dnd-kit 拖拽/看板、文件元数据选择、音频视频/图片标注对比、树/时间线/Diff 组件与地图热力/路径/区域；`useQuery` 可访问外部公网 http(s) API，由宿主统一校验、限流、取消、超时和缓存，`useInterval` 由宿主时钟调度且合成 tick 不能触发宿主动作 | `CuteUiMarkdown.tsx`、`CuteUiBlock.tsx`、`compile-client.ts`、`host.tsx`、`ViewTree.tsx`、`runtime/sandbox.ts`、`runtime/host-query.ts`、`components/advanced-*.tsx`、`lib/openui/components/media.tsx` | `architecture/cute-ui-runtime.md`、`architecture/frontend-architecture.md` |
| 时间线 | 工具、任务、思考、结论的投影视图 | `Timeline.tsx`、`agentProcessModel.ts` | `timeline-render-contract.md` |
| 右侧工作区 | HTML/PDF/PPTX/Word/Excel/代码预览；Markdown 内嵌图片/音视频、非图片文件卡、HTML 子资源相对路径回退；工作区文件树只在真正打开面板时加载根层，展开文件夹才加载下一层，切换会话不再预扫整棵工作区 | `ActionPanel/`、`AgentFileController.java`、`useWorkspaceDirectoryBrowser.ts`、`WorkspaceHomePanel.tsx` | `frontend-file-preview-contract.md`、`architecture/workspace-and-artifacts.md` |

## Agent 与工具能力

| 功能 | 用户可见表现 | 代码入口 | 主文档 |
|---|---|---|---|
| ReAct Agent | 工具调用循环、多轮执行 | `ReactImplAgent.java`、`ReActAgent.java` | `runtime/re-act-loop.md` |
| PlanSolve | 计划、任务列表、重规划 | `planmode/`、`SessionTaskListStore.java` | `capability-map.md` |
| 子 Agent | 派发、树形层级、独立回放；前台完成/后台就绪后返回对齐 ZCode 的结果；后台任务与通知独立承载终态；`SendMessage` 可排队/注入/后台续跑并以消息卡展示，`TaskStop` 按 `agent_id` 停止并展示停止详情，`AgentList` 按需查询；普通执行轨迹只在打开子 Agent/孙 Agent 面板时加载，运行中继续流式，已结束展示落库轨迹；会话级名册与直接子 Agent 目录拆分运行中与已结束分页；空名册仍保留会话树入口；后台结果轮以类型化标题展示、不画用户气泡；可选 run 级预算（默认关闭）父子共享并预扣子 Agent token，耗尽以 `BUDGET_EXHAUSTED` 收尾 | `SubAgentRunner.java`、`AgentOutputFormatter.java`、`SubagentDirectoryApplicationService.java`、`AgentDetailPanel.tsx`、`SubAgentsPanel.tsx`、`SubAgentDirectoryPanel.tsx`、`RunBudget.java` | `runtime/subagent-spawn.md`、`reference/tool-catalog.md`、`architecture/timeline-render-contract.md`、`plans/archive/2026-12/2026-12-14-zcode-agent-dispatch-alignment-plan.md` |
| 工具卡展示 | 后端 `ToolDisplayProjector` 按工具投影封闭 display；前端按 `display.kind` 分发专用卡片。终端族只展示命令与最终输出（旧 Bash 历史记录也按执行命令展示）；取不到退出码时显示「结果未知」，输出缓冲环形截断时提示「输出不完整：只保留了开头和结尾，中间内容已截断。」，Glob/Grep 只展示一行搜索摘要且不可展开，WebSearch/WebFetch 使用独立卡片（WebSearch 展开站点结果列表，图标优先用搜索源返回的 `faviconUrl`、缺失或失败时经后端解析、仍失败回退首字母圆标，有发布时间显示短日期标签、有图时最多展示 3 张缩略图；WebFetch 显示「阅读 域名」+ 耗时并可点击跳转），DeepSearch 来源卡复用同一 favicon 回退并显示短日期，所有工具卡的头部摘要/次级文本/文件 chips/diff 计数在折叠与展开态均常驻、不随展开收回，Todo 展示步骤与完成计数，TaskStop/SendMessage 展示业务字段，Enter/ExitPlanMode 展示指引与计划预览，AskUserQuestion 只展示题干与答案，Skill 展示技能名/参数/输出；AgentList/SkillSearch/数据目录/召回/工具搜索/MCP 资源与模板/会话检索/UI 组件走对象列表，表结构走字段与指标表，ToolDescribe 走名称/来源/说明，memory 走字段卡，run_sql 走结果表格 + CSV 文件卡，ReadMcpResource 走资源内容/错误提示卡，图片生成卡在工具行下方展示图片小窗且不重复生成 artifact 行，OCR 只展示识别文本且调用详情仅保留 `file_path`；除未知工具兜底外，参数与原始 JSON 一律收进二级「调用详情」并按字段展示；browser 将 `args` 拼成 CLI 命令并展示输出，失败卡可展开具体错误原因，只有带真实 url/title/steps 才自动打开右侧预览；MCP 结果一级展示、参数收进二级调用详情，非 compact 结果使用 ZCode 风格 JSON 高亮代码块（限高滚动、自动换行、复制，不按行数截断），原始结果只在工具卡内展示，不会自动打开右侧面板；任务预览目录尚未命中时 `artifacts` 展示回退到产物 display URL，生图任务 tab 标题显示“生成图片” | `ToolDisplayProjector.java`、`toolCardModel.ts`、`toolRegistry.tsx`、`streamState.ts` | `architecture/timeline-render-contract.md`、`architecture/frontend-architecture.md`、`reference/tool-catalog.md` |
| 工具搜索 | ToolSearch / ToolDescribe / ToolCall | `common/mcp/` | `mcp-tool-runtime.md` |
| MCP 工具 | 外部工具注册、调用、资源/资源模板与 prompt；模型侧保留全部 content 块与 structuredContent，前端 toolResult 只暴露可读文本；FQ 名归一化用 SHA-256 前缀，跨 server 撞名追加稳定后缀，避免路由到错 server | `McpRegistry.java`、`McpToolNamePolicy.java`、`McpToolNameRegistry.java`、`McpToolResultFormatter.java` | `mcp-tool-runtime.md` |
| Code Mode | 受限 JS 脚本调用工作区能力 | `GraalJsCodeModeExecutor.java` | `code-mode.md` |
| Skill | 技能发现、加载、脚本执行 | `runtime/tool/skill/` | `mcp-tool-runtime.md` |
| 浏览器工具 | 配对、网页操作、BSK relay | `AgentBrowserTool.java`、`bsk/` | `browser-relay.md` |
| Web 搜索 | Grok、GPT、Exa、AnySearch、LangSearch、Diffbot、Firecrawl、Tavily（Key / keyless）、Brave、DDGS、Exa MCP、Parallel MCP、Firecrawl Public 多 provider 搜索；命中内容含 403 不会误判为搜索失败；支持精确 `start_date/end_date`（含边界，模型只接收精确日期）与 `include_images`（默认关，只返回图片 URL）；结果顶层返回 `timeFilter`（`provider/query/unsupported`）与 `imageResult`，每条结果带 `publishedDate/author/faviconUrl/images`，缺失写 `unknown`；fallback 不能放宽时间语义；去重优先 `canonicalUrl` 再 `normalizedUrl`；Tavily / Exa / Brave 的 `faviconUrl` 直接透传到展示层，源未提供或加载失败时由 Java 后端解析首页 `<link rel="icon">` 与常见路径（同域名并发合并、成功落盘 24h），前端不再直连 `/favicon.ico` | `WebSearchTool.java`、`websearch/provider/`、`SearchProviderCapabilities.java`、`UrlIdentity.java`、`FaviconResolver.java`、`FaviconApplicationService.java`、`AgentFaviconController.java`；`cute-tool/.../search_component/core/` | `tool-catalog.md`、`websearch-provider-routing-contract.md`、`api-catalog.md` |
| WebFetch | 抓取网页并读取 JSON；HTML 下载失败或正文提取为空时按搜索优先级回退 Exa → Tavily → Firecrawl → AnySearch → Diffbot → Tavily keyless → Exa MCP → Parallel MCP → Jina Reader；PDF 走完整搜索/Reader 链，Office 为 Exa → Firecrawl → Exa MCP → Jina，CSV 为 Exa → Tavily → Firecrawl → AnySearch → Tavily keyless → Exa MCP → Parallel MCP → Jina；DeepSearch 共用并提供缓存与结构化结果；默认只返回抓取正文且入参只需要 `url`，开启智能提炼后才调用二次模型 | `WebFetchTool.java`、`web_fetcher.py`、`document_fetch/` | `reference/webfetch-cache-and-circuit-breaker.md`、`reference/webfetch-error-taxonomy.md` |

## HITL 与人工介入

| 功能 | 用户可见表现 | 代码入口 | 主文档 |
|---|---|---|---|
| AskUserQuestion | 底部交互卡提问 | `AskUserQuestionTool.java` | `runtime/hitl-resume.md` |
| PlanApproval | 计划审批 | `EnterPlanModeTool.java`、`AgentPlanApprovalController.java` | `runtime/hitl-resume.md` |
| DesktopControl | 请求桌面控制并等待确认 | `RequestDesktopControlTool.java` | `runtime/hitl-resume.md` |
| 暂停 / 恢复 | HITL 后恢复 run | `AskUserResumeApplicationService.java` | `runtime/hitl-resume.md` |

## 数据与知识能力

| 功能 | 用户可见表现 | 代码入口 | 主文档 |
|---|---|---|---|
| 数据查询 | 自然语言查库、NL2SQL、SQL 预览 | `DataAgentController.java` | `dataquery-rag.md` |
| 问数流式面板 | 主对话 `run_sql` 工具卡；右侧问数 tab 展示阶段条、SQL、图表/表格与 CSV 下载 | `RunSqlTool.java`、`DataQueryPanel.tsx` | `dataquery-and-get-data-landing.md`、`timeline-render-contract.md` |
| 问数口径与预检 | 指标按 `metric:<code>` 引用并确定性展开；`dryRun` 返回数据库执行计划；可按需查看列值分布 | `MetricPlaceholderExpander.java`、`chat_metric`、`DataQueryExecutionAdapter.java` | `dataquery-and-get-data-landing.md`、`database-schema.md` |
| 向量召回 | schema / 文档向量召回 | `QdrantVectorAdapter.java` | `dataquery-rag.md` |
| 列值召回 | ES 列值检索 | `ElasticsearchColumnValueAdapter.java` | `dataquery-rag.md` |
| 工作记忆 | 会话上下文压缩、session search | `WorkingMemoryCompactor.java` | `memory-system.md` |
| 长期记忆 | 可选 OpenViking / Holographic provider | `memory/openviking/`、`memory/holographic/` | `memory-system.md` |
| DeepSearch | 搜索、章节总结、报告生成；`reportFileName` 必填并由模型显式提供（最长 20 字符）。大纲可为 search action 生成精确日期，章节 `date_scope` 作为硬边界由 reviewer 与 light reflection 继承；不请求图片；WebFetch 只补缺失的 `publishedDate/author/faviconUrl`、不覆盖 `timeFilter`，超范围来源保留并标 `dateScopeMatch`；多阶段时间线展示并行搜索方向、来源卡、章节进展与报告流式正文，`report` 阶段保留累计 `queries/results/chapters` 且来源递归展开；observation 通过 `## Output File` 告知 `reportFileName/reportSaved`，已落盘时模型直接引用工作区报告；报告产物到达后右侧预览自动切到报告并刷新会话文件清单；报告观测 Sources 标题后附短年份，来源卡片展示 favicon 与短日期 | `DeepSearchTool.java`、`deepsearch.py`、`DeepSearchPreviewItem.tsx`、`SearchListRenderer.tsx`、`ChatView/index.tsx` | `deep-research.md`、`deepsearch-iterative-evidence-contract.md`、`timeline-render-contract.md` |

## 热点资讯（AIHOT 移植）

| 功能 | 用户可见表现 | 代码入口 | 主文档 |
|---|---|---|---|
| 热点公开出口 | 匿名获取精选、热点、事件、报告；支持公开 API、RSS、MCP、Agent Markdown、sitemap/llms.txt/OpenAPI 和图片/分享图出口；撤回与仅摘要状态在全部出口保持一致 | `HotspotV1Controller.java`、`HotspotFeedController.java`、`HotspotAgentController.java`、`HotspotMcpController.java`、`HotspotDiscoveryController.java`、`HotspotPublicQueryRepositoryAdapter.java` | `architecture/module-map.md`、`reference/api-catalog.md` |
| 热点公开阅读站 | 匿名浏览首页、全部动态、⌘K/Ctrl+K Spotlight 搜索、条目详情/原文/Markdown 导出、热点榜、事件归档/详情、日报/周报/月报、主题与静态页；提供移动端毛玻璃 TabBar、可拖拽底部 Sheet 与全局明暗主题；桌面端宽屏双栏（时间线 + 当前热点吸顶栏）与弹簧侧栏/分段选择器，统一消费全局 `--apple-*` token 并通过 `check:tokens`/`check:debt` 门禁；工作台侧栏提供「AI热点」入口跳转 `/hotspot` | `ui/src/pages/Hotspot/Public/`、`ui/src/styles/hotspot.css`、`ui/src/pages/Home/ConversationSidebar.tsx`、`ui/src/router/index.tsx`、`ui/src/services/hotspot/publicApi.ts` | `architecture/frontend-architecture.md`、`product/DESIGN.md`、`reference/api-catalog.md` |
| 热点读者个性化与反馈 | 收藏、已读筛选、深浅色/阅读字体（仅热点作用域）、最近搜索、反馈草稿与截图提交；公开反馈接口匿名限流/封禁，后台可处理与审计 | `ui/src/pages/Hotspot/Public/readingStore.ts`、`ReadingControls.tsx`、`Starred/index.tsx`、`Feedback/index.tsx`、`HotspotFeedbackController.java`、`HotspotFeedbackService.java` | `reference/api-catalog.md`、`architecture/frontend-architecture.md`、`reference/database-schema.md` |
| 站点 API 与搜索 | `/api/hotspot/site/**` 提供时间线、池子、条目、事件、报告、主题、可用性与搜索；搜索按标题 ×3、摘要 ×2、正文 ×1 加权，过载返回 503 + Retry-After | `HotspotSiteController.java`、`HotspotSiteQueryService.java`、`HotspotStoryQueryService.java`、`HotspotReportQueryService.java`、`HotspotTopicService.java`、`HotspotSearchRepository.java` | `reference/api-catalog.md` |
| SEO 预渲染 | worker 定时用 Playwright Java 输出公开页面 HTML 快照，失败保留旧快照与 SPA 回退 | `HotspotPrerenderService.java`、`HotspotPrerenderJob.java`、`hotspot/prerender-routes.json` | `reference/configuration-catalog.md` |
| Agent 接入页 | 打开 `/hotspot/agent` 查看 MCP、RSS、公开 API、Agent Markdown 地址与可直接复制的示例，无需登录 | `ui/src/pages/Hotspot/Public/AgentConnect/index.tsx`、`ui/src/router/index.tsx` | `architecture/frontend-architecture.md` |
| 热点运营后台 | 管理员查看信源与抓取记录、运行总览/队列积压/失败任务、内容全链路、预算/模型/通知目标；支持试抓、立即抓取、重试、批量重排队、人工改分/标题/摘要/可见性/SEO、归组纠正、事件合并和综述重写 | `ui/src/pages/Hotspot/Admin/`、`ui/src/services/hotspot/adminApi.ts`、`Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/admin/` | `reference/api-catalog.md`、`architecture/frontend-architecture.md` |
| 热点后台权限与审计 | 匿名访问后台返回 401，非管理员返回 403；每个写操作要求理由并写审计，版本冲突返回 409，相同重跑/重分组 `requestId` 不重复入队 | `RequireAdmin.tsx`、`AuthenticationFilter.java`、`HotspotAuditService.java`、`HotspotAdminRepositoryAdapter.java` | `reference/api-catalog.md`、`reference/test-suite-map.md` |
| 热点运维与故障恢复 | 后台查看告警、心跳、队列和推送状态；手动备份/清理、触发 IndexNow/百度推送；通知按目标+去重键幂等；进程重启、MySQL 短暂不可用、模型 429/500/超时和结果不明回执可恢复且不重复付费 | `HotspotAdminOperationsService.java`、`HotspotAlertService.java`、`HotspotDeliveryService.java`、`HotspotBackupService.java`、`HotspotCleanupService.java`、`HotspotDiscoveryPushService.java`、`scripts/hotspot/fake-openai/server.mjs` | `reference/api-catalog.md`、`reference/configuration-catalog.md`、`reference/database-schema.md`、`reference/test-suite-map.md` |
| SelectBench 评测 | 导入评测运行和逐案例结果，按模型查看 gold/decision/score/relevance，用于精选与关系判断质量对比；原版后台不内置评测执行器，运行由脚本产出后导入 | `HotspotEvaluationService.java`、`HotspotAdminEvaluationController.java` | `reference/api-catalog.md` |

## 热点需求与成功标准证据（Phase 9）

对照 `specs/033-aihot-java-port/spec.md`，需求按簇给出代码入口与保护测试；
真实模型精选/关系对拍、实时对拍、压测与桌面/移动截图已实跑并产出报告；黄金标签仍待人工抽检，
精选召回边界与参照站数据稀疏场景见下方“成功标准”说明。

| 需求 | 代表证据 | 状态 |
|---|---|---|
| FR-001～FR-007 六类信源、分级门槛、回填与游标、SSRF、推送令牌、后台信源管理 | `SourceAdaptersTest`、`SourceConfigValidatorTest`、`SecurityHardeningTest`、`HotspotAdminContractTest`、`ContentProductionFlowTest`、`HotspotSourceCadenceTest`、`HotspotOpsServicesTest` | 已实现（X 采集写入 `authorUserId`/`replyTo` 并学习 `xUserId`，x-renames 每周同步已接线） |
| FR-008～FR-011 身份判重、正文抽取、媒体元数据、修订不覆盖 | `ContentPipelineTest`、`ContentProductionFlowTest`、`HotspotMigrationSqlTest`、`BodyExtractionFallbackTest` | 已实现（Jina/RSC/X article 正文回退已补齐） |
| FR-012～FR-019 预筛、双评分、结构化事实、中文写作与翻译、反幻觉、按步骤配模型、分析留痕、SelectBench | `ContentPipelineTest`、`HotspotCalibrationParityTest`、`HotspotAdminCorrectionFlowTest`、`HotspotEvaluationService`、`HotspotWorkerSchedule`、`QuoteTranslationBatchTest`、`HotspotEvaluationImportTest` | 大部分实现（正文翻译、英文文案缓存翻译、引用翻译已由 worker 定时任务接入；评测产物已支持入库 SelectBench；英文版事件/报告/主题/搜索完整内容仍待补） |
| FR-020～FR-027 事件四分类、向量+文字+硬冲突、72h/96h 窗口与多签名 complete-link、无向量回退、讨论帖灰区模型仲裁、综述与时间线、人工覆盖优先、撤回传播、48 小时半衰期热度、社区信号去重、精选新增信息判断 | `GroupingPolicyTest`、`HotspotSignalGroupingTest`、`HotspotEmbeddingTextParityTest`、`HotspotGrayPromptParityTest`、`HotspotEmbeddingGatewayTest`、`EmbeddingServiceProxyTest`、`HotspotAdminCorrectionFlowTest`、`PublicOutletsConsistencyTest`、`HotspotHeatService`、`GoldenSampleFixtureTest`、`HotspotSelectionValueServiceTest`、`HotspotSelectionGateTest`、`HotspotRelatedStoryServiceTest`、`HotspotReportClassificationCorrectorTest` | 大部分实现；事实合并、每事实席位、讨论帖 Tier0/预筛/10 帖批量仲裁、48h 向量等待环重匹配、人工改分类联动报告修订均已补齐；事件 embedding 文本/质心、召回时间衰减、综合稿 0.8 候选分与灰区提示词已与 AIHOT 对齐 |
| FR-028～FR-031 日报规则编排、周月报汇编、北京时间周期与补刊、空期跳过 | `daily-reports.json` 黄金样本、`HotspotReportQueryService`、`HotspotReportJob` | 已实现（规则与黄金样本已固化；实时对拍因参照站日报为空跳过） |
| FR-032～FR-041 公开读取统一规则、v1 API、RSS、MCP、Agent Markdown/llms/sitemap、匿名只读、零模型调用、ngram 搜索、搜索隔离与 503 | `PublicContractsTest`、`PublicOutletsConsistencyTest`、`PublicReadNoModelCallTest`、`HotspotSiteContractTest`、`HotspotMcpProtocolTest` | 大部分实现（预渲染已接入；后台 UI 4 页签外入口、英文事件/报告/主题/搜索仍待补） |
| FR-042～FR-046 后台全链路诊断、人工更正审计、预算熔断、回执不重发、任务队列幂等与优雅停机 | `HotspotAdminContractTest`、`HotspotAdminSecurityTest`、`BudgetConcurrencyTest`、`ReceiptRecoveryTest`、`JobQueueRecoveryTest`、`GracefulShutdownTest`、`HotspotOpsServicesTest` | 已实现（运营日报、反馈转发、信源周报、X 改名同步已接线；`content.english-demand` 队列 handler 待补） |
| FR-047～FR-051 告警、飞书/钉钉通知、反馈限流封禁、备份清理与推送、缓存语义与失效 | `NotificationDeliveryTest`、`FeedbackFlowTest`、`CleanupRetentionTest`、`PublicCacheInvalidationTest`、`FaultRecoveryFlowTest`、`HotspotAlertDeliveryTest` | 已实现（告警扫描已接入投递目标并按 NOW/LATER 分级/恢复；`notify.selected` 已接入精选账本） |
| FR-052～FR-056 公开页面全集、深浅色/字体/收藏/阅读组/移动端、SEO 元数据、并入现有前端、示范信源与可调配置 | `ui/src/pages/Hotspot/`、`Home.test.tsx`、`All.test.tsx`、`ItemDetail.test.tsx`、`accessibility.test.tsx`、`readingStore.test.ts`、`HotspotPrerenderJobTest` | 已实现（阅读组可展开并按需拉取报道、`/hotspot/en` 英文路由与语言切换已接；英文事件/报告/主题/搜索完整内容仍待补；预渲染需镜像内装浏览器） |
| FR-057～FR-060 效果对拍、只迁代码配置信源、范围限定开源仓、读者匿名与后台管理员 | `HotspotCalibrationParityTest`、`GoldenSampleFixtureTest`、`HotspotQualityEvalCli`、`HotspotRelationJudge`、`HotspotAuthBoundaryTest`、`HotspotAdminSecurityTest` | 代码与评测工具已就绪；真模型、实时对拍、压测与截图已实跑，结果见下方成功标准 |

| 成功标准 | 证据 | 状态 |
|---|---|---|
| SC-001 用户可见能力全部有入口 | `feature-matrix.md` 本表、前端 `pnpm build` 通过 | 部分满足：后台 UI 仅信源/运行/内容/预算与模型 4 页签，反馈/评测/运维页缺入口 |
| SC-002 精选一致率 ≥ 95% | `HotspotQualityEvalCli` 2026-12-26 复跑 120 条：一致率 `0.962`（≥0.95）；Java precision `1.0` / recall `0.582`，AIHOT `1.0` / `0.618`；召回相对下降 `0.036`，超出 0.02 门限（差 2 个临界样本，输入已字节级对齐） | 部分满足 |
| SC-003 关系 macro-F1 差 ≤ 0.03 | 2026-12-26 复跑 120 对：AIHOT `0.893` vs Java `0.917`，差 `-0.024`；同事件 precision Java `0.966` ≥ AIHOT `0.964` | 满足（本轮） |
| SC-004 热度 Top 20 重合 ≥ 90% | 实时对拍：AIHOT 热榜为空（0 条），Java 2 条，Top20 重合率无法计算 | 跳过（参照站数据稀疏） |
| SC-005 日报规则编排一致 | 实时对拍：AIHOT 日报为空，跳过；4 期日报黄金样本规则已固化 | 跳过（参照站数据稀疏） |
| SC-006 出口字段/排序/分页/撤回/缓存兼容 | 实时对拍 24/24 公开出口通过、7 项空数据跳过；公开读模型调用 `0` | 满足（空数据项除外） |
| SC-007 缓存命中 p95 < 100ms 等性能目标 | `scripts/hotspot/load-public.js` 10 分钟 50 QPS + 1 分钟 200 QPS 搜索过载：42,006 请求 0 失败；cache p95 `13.55ms`、detail `13.66ms`、miss `16.2ms`、search `12.76ms`；`search_unexpected_rate=0` | 满足 |
| SC-008 不重复计费、预算生效 | `BudgetConcurrencyTest`、`IdempotencyTest`、`ReceiptRecoveryTest`；真实 MySQL 8.4 热点全量 218 用例 0 失败 0 跳过 | 满足 |
| SC-009 进程终止后 10 分钟内回收 | `JobQueueRecoveryTest`、`FaultRecoveryFlowTest`、`GracefulShutdownTest`；真实 MySQL 8.4 热点全量 218 用例 0 失败 0 跳过 | 满足 |
| SC-010 人工更正/撤回 5 分钟内全出口生效 | `PublicCacheInvalidationTest`、`HotspotAdminCorrectionFlowTest`、`PublicOutletsConsistencyTest`；真实 MySQL 8.4 热点全量 218 用例 0 失败 0 跳过 | 满足 |
| SC-011 桌面/移动端关键路径可用 + SEO 元数据 | 前端 2157 项测试与 `pnpm build` 通过；18 个公开页面 × 桌面/移动截图已生成并检查首页渲染；后台 `/workspace/hotspot` 需管理员登录 | 部分满足（后台需登录） |
| SC-012 文档与代码同步、检查无失败 | `scripts/check-docs.ps1`：热点相关文档已同步；仍有 6 条既有 BrowserStack 断锚点失败和 208 条历史告警 | 部分满足（既有断链） |

**剩余缺口**：SC-002 召回边界差 2 个临界样本（输入与 AIHOT 字节级一致，属模型采样波动）；
SC-004/005 参照站数据稀疏，需补数据后复跑；后台 4 页签外入口、英文按需队列及英文事件/报告/主题/搜索完整内容仍待补；Linux 实机部署验证待做。

## 文件与多模态

| 功能 | 用户可见表现 | 代码入口 | 主文档 |
|---|---|---|---|
| 工作区读写 | 五文件工具对齐 ZCode 字段：Read 文本 `file_path/offset/limit` + token 续读、图片原图媒体块（`supportsImage` 门控）；Write/Edit 先读后写、stale 检测、原子写、保留编码/换行并返回 `structuredPatch`；Glob 全量收集按 mtime 排序、跳过 VCS/符号链接、返回工作区相对路径；Grep 打包 ripgrep 14.1.1 + 完整 Java fallback，支持 `output_mode`/上下文/分页/`type`/`glob`/`multiline`；PDF/视频/notebook 后置 P7 | `runtime/tool/workspace/`、`WorkspaceTextSearchEngine.java`、`WorkspaceStructuredPatch.java` | `workspace-browse-tool-contract.md`、`workspace-and-artifacts.md`、`workspace-edit-diff-contract.md` |
| 文件产物 | `$$$` 文件卡、artifact 预览 | `FileArtifactUploader.java` | `workspace-and-artifacts.md` |
| 上传附件模型感知 | 用户粘贴图片/文件时正文保留占位符，退格/Delete 可一次删除整个占位符，模型在原位置看到附件名、工作区相对路径和可读取状态；聊天记录不重复展示系统清单 | `AssetPlaceholderExpander.java`、`WorkspaceSessionFileMaterializer.java`、`BaseAgent.java`、`assetTokens.ts` | `workspace-and-artifacts.md`、`composer-attachment-upload-contract.md` |
| 图片生成 | 工作台图片生成；Agent 生图工具固定单图，`fileName` 支持工作区相对路径并自动建目录落盘，产物带 `relative_path` | `AgentImageGenerationController.java`、`ImageGenerationTool.java` | `workspace-image-generation-and-history-contract.md`、`file-and-image-tools.md` |
| OCR | 图片 OCR | `ImageOcrTool.java` | `file-and-image-tools.md` |
| 文件读取 | PDF/Word/Excel/CSV/HTML 由脚本按需读取；图片在模型 `supports_image=1` 时由 `workspace_read` 返回原图媒体块（不缩放/压缩/重编码，超 20MB 输入或 5MB base64 失败），否则用 OCR 工具识别 | `WorkspaceReadTool.java`、`ImageOcrTool.java`、`CodeExecutionTool.java` | `workspace-browse-tool-contract.md`、`file-and-image-tools.md` |
| 文档生成 | code_execution / Skill 脚本 | `runtime/tool/common/CodeExecutionTool.java`、Skill Runtime | `skill-script-runtime-contract.md` |
| Canvas | HTML 发布和预览 | `CanvasPublishTool.java` | `canvas-publish-contract.md` |

会话树状态批量投影见 `docs/reference/session-tree-status-contract.md`；运行中历史与实时轨迹合并见 `docs/architecture/session-trace-merge-contract.md`。

Agent Browser 云端会话见 `docs/reference/agent-browser-session-contract.md`；会话 Todo 整表替换见 `docs/reference/session-todo-contract.md`；前端 Turn 分组与导航见 `docs/architecture/turn-grouping-and-navigation-contract.md`。

HTML 画布发布见 `docs/reference/canvas-publish-contract.md`；OpenUI 意图修复执行器见 `docs/reference/openui-intent-repair-contract.md`；Composer 模型选择见 `docs/reference/composer-model-selection-contract.md`。

OpenUI 历史 legacy spec（`spec-legacy.json`，约 112KB）改为官方 parser 失败后按需动态加载，不再进入首屏 bundle；加载期间历史程序不会被送进付费修复。

Skill 脚本执行见 `docs/reference/skill-script-runtime-contract.md`；文件产物交付见 `docs/architecture/workspace-and-artifacts.md`；TaskStop 取消见 `docs/reference/task-stop-and-child-cancellation-contract.md`；WorkBuddyBench Docker 验证器见 `docs/reference/workbuddybench-docker-verifier-contract.md`；附件上传队列见 `docs/reference/composer-attachment-upload-contract.md`。

E2B Desktop 启动自检见 `docs/reference/e2b-desktop-template-startup-contract.md`；MRAG 文档解析服务见 `docs/reference/mrag-document-parsing-contract.md`。

Skill 发现与提示索引见 `docs/reference/skill-discovery-index-and-refresh-contract.md`；MCP Prompt / Completion 见 `docs/reference/mcp-prompt-and-completion-contract.md`。workspace_edit 的 diff 渲染见 `docs/architecture/workspace-edit-diff-contract.md`；PR 自动审查见 `docs/dev-ops/pr-ocr-review-contract.md`；共享 HTTP 容量与指标见 `docs/dev-ops/http-client-capacity-and-metrics-contract.md`。

渠道终答直推见 `docs/reference/channel-terminal-push-contract.md`；统一文件预览见 `docs/reference/frontend-file-preview-contract.md`；auto_analysis 分析内核见 `docs/architecture/auto-analysis-code-agent.md`；Agent 树可视化见 `docs/reference/agent-tree-visualization-contract.md`。

认证会话见 `docs/reference/auth-session-and-refresh-contract.md`；A/B 实验内核见 `docs/reference/ab-experiment-cell-contract.md`；MCP 冷却探测见 `docs/reference/mcp-cooldown-probe-scheduler-contract.md`；提示词装配见 `docs/architecture/prompt-assembly-and-digital-employee-contract.md`；E2B 会话隔离验证见 `docs/reference/e2b-session-context-verification-contract.md`。

MCP InputRequired 续跑见 `docs/reference/mcp-input-required-resume-contract.md`；模型连接测试见 `docs/dev-ops/model-connection-testing-contract.md`；评测 CI 门禁见 `docs/dev-ops/evaluation-ci-contract.md`。

共享运行预算见 `docs/architecture/run-budget-and-final-answer-reserve.md`；评测 Trace 1.1 见 `docs/reference/evaluation-trace-contract.md`；HITL 让出配对见 `docs/architecture/runtime/hitl-yield-pairing-contract.md`；浏览器配对与内部 RPC 见 `docs/reference/browser-pairing-and-internal-rpc-contract.md`。

Code Mode 堆水位熔断见 `docs/code-mode.md`；官方 benchmark evaluator 与 task-server 有效性边界见 `docs/reference/benchmark-official-runners-and-task-servers.md`；Cute-BrowserStack 子模块能力边界见 `docs/reference/browserstack-capability-boundary.md`；虚拟线程容量差异见 `docs/dev-ops/java21-virtual-threads.md`。

子 Agent 种子与前向迁移见 `docs/reference/subagent-definition-seed-migration-contract.md`；Agent 预览身份快照见 `docs/reference/agent-preview-identity-snapshot-contract.md`；cute-tool 沙箱错误分类见 `docs/reference/cute-tool-sandbox-error-taxonomy.md`；E2B 用户沙箱生命周期见 `docs/reference/e2b-user-sandbox-lifecycle-contract.md`，绑定丢失人工恢复见 `docs/guides/runbooks/e2b-sandbox-binding-recovery.md`；GenUI 3D 预览生命周期见 `docs/reference/genui-3d-preview-contract.md`。

后台任务完成回传的用户可见行为：父会话空闲时开启独立的“后台结果轮”，标题来自服务端 `originMeta`
（多任务合批最多展示前 3 个标题 + `+N`），不显示为用户气泡；父 run 仍在执行时通知并入当前轮，
不新增轮次。子 Agent 头部胶囊只在有数据时显示，会话树按钮始终常驻；右侧目录区分运行中与已结束，
已结束条目支持分页且不受完整会话树 100 节点上限影响。

渠道二维码绑定轮询见 `docs/reference/channel-integration.md`；SubAgent 管理草稿同步见 `docs/reference/subagent-definition-admin-contract.md`；Task Review 回合分组见 `docs/architecture/evaluation-and-task-review.md`；Benchmark Docker / 子集 / 许可证阻断 / 契约评分模式见 `docs/reference/benchmark-adapter-mode-contract.md`。

“新建任务”现在只创建本地草稿，首条消息发送时才提交会话；空草稿不进入最近会话列表，切换会话会丢弃未发送草稿。最近会话按真实消息活动时间排序，只读打开旧会话不会改变位置。

命令执行边界见 `docs/reference/command-execution-boundary-contract.md`；对照评测运行器见 `docs/reference/agent-comparison-runner-contract.md`；HTML 元素拾取见 `docs/reference/html-preview-element-picker-contract.md`；启动装配边界见 `docs/reference/startup-assembly-boundary.md`。

后台 Agent 邮箱见 `docs/reference/background-agent-mailbox-contract.md`；LLM 重试与 fallback 见 `docs/reference/llm-retry-and-model-fallback-contract.md`；连续性与记忆评测见 `docs/reference/continuity-and-memory-evaluation-contract.md`。

执行器容量见 `docs/reference/agent-executor-capacity-contract.md`；子 Agent 定义管理见 `docs/reference/subagent-definition-admin-contract.md`；Badcase 回放闭环见 `docs/reference/badcase-draft-and-replay-contract.md`；评分器归一化见 `docs/reference/evaluation-framework-scorers-contract.md`。

代码解释器权限与运行时守卫见 `docs/reference/code-interpreter-permission-and-runtime-guard-contract.md`；会话内追问与 Todo 展示见 `docs/architecture/session-inline-followup-and-task-display-contract.md`；DeepSearch 证据链见 `docs/architecture/deepsearch-iterative-evidence-contract.md`；回合收口与记忆结算见 `docs/architecture/runtime-close-and-memory-settlement-contract.md`。

PlanSolve 执行树见 `docs/architecture/plansolve-execution-and-orchestration.md`；流事件聚合见 `docs/architecture/agent-stream-accumulator-contract.md`；工具批次与让出隔离见 `docs/architecture/runtime/tool-batch-and-yield-isolation-contract.md`；MCP 进度路由见 `docs/reference/mcp-progress-routing-contract.md`；浏览器命令策略见 `docs/reference/browser-relay-command-policy-contract.md`；session_search 见 `docs/reference/session-search-tool-contract.md`。

Skill 导入安全见 `docs/reference/skill-import-security-and-trust-policy-contract.md`；Token 与工具 Schema 缓存见 `docs/reference/llm-token-and-tool-schema-cache-contract.md`；BaseTool 无状态约束见 `docs/reference/base-tool-stateless-contract.md`；Provider 隐藏状态隔离见 `docs/reference/working-memory-provider-state-isolation-contract.md`；BSK 设备授权与续期见 `docs/reference/bsk-device-authorization-and-token-renewal-contract.md`。

文件与图片工具边界见 `docs/reference/file-and-image-tools.md`；Prompt 冻结与推理拆分见 `docs/reference/llm-prompt-freeze-and-reasoning-split-contract.md`；多模态检索工具见 `docs/reference/multimodal-agent-tool-contract.md`；DataQuery 基础设施生命周期见 `docs/reference/dataquery-infrastructure-lifecycle-contract.md`。

工作区浏览工具见 `docs/reference/workspace-browse-tool-contract.md`；活跃 Run 与后台任务生命周期见 `docs/architecture/run-registry-and-background-task-lifecycle-contract.md`；会话行流见 `docs/architecture/runtime/sse-stream.md`；出站 URL 安全见 `docs/reference/outbound-url-guard-contract.md`；SSE 生命周期见 `docs/reference/sse-lifecycle-contract.md`；工具入参安全见 `docs/reference/tool-argument-normalization-contract.md`；Benchmark 来源与预算见 `docs/reference/benchmark-source-and-budget-contract.md`。

长期记忆围栏与抽取见 `docs/reference/ltm-memory-fence-and-extraction-contract.md`；工作台图片生成历史见 `docs/reference/workspace-image-generation-and-history-contract.md`；工具产物注册表见 `docs/reference/tool-artifact-registry-contract.md`；桌面预览 URL 安全见 `docs/reference/desktop-preview-url-contract.md`。

会话跟随与活投影见 `docs/architecture/session-follow-and-live-projection-contract.md`；工具模型可见内容块与预算见 `docs/reference/tool-observation-and-output-budget-contract.md`；HITL 决策续跑 API 见 `docs/reference/hitl-decision-and-resume-api-contract.md`；延迟启动闸门见 `docs/architecture/deferred-run-launch-gate-contract.md`；密码策略见 `docs/reference/password-hashing-policy-contract.md`；Inbox payload 见 `docs/reference/session-inbox-payload-contract.md`；Message 字段保真见 `docs/reference/message-copy-and-handoff-field-contract.md`。

Timeline Item 身份与回放装配见 `docs/architecture/ledger-timeline-item-projection-contract.md`；工具账本记录见 `docs/reference/tool-invocation-ledger-recording-contract.md`；终答解析见 `docs/reference/react-final-answer-resolution-contract.md`；QQ Bot 身份安全见 `docs/reference/qqbot-channel-identity-and-security-contract.md`；MRAG 评测与韧性见 `docs/reference/mrag-recall-evaluation-and-retrieval-resilience-contract.md`；工具回放投影器见 `docs/reference/tool-invocation-replay-projectors-contract.md`。

## 管理与平台能力

| 功能 | 用户可见表现 | 代码入口 | 主文档 |
|---|---|---|---|
| 登录注册 | 账号、JWT、refresh | `AuthController.java` | `auth-and-authorization.md` |
| 模型管理 | 配置模型、API、catalog | `AiClientModelAdminController.java` | `architecture/catalog-and-admin.md` |
| MCP 管理 | 配置 MCP 服务与 prompt | `AiClientToolMcpAdminController.java` | `architecture/catalog-and-admin.md` |
| Skill 管理 | 配置技能 | `SkillAdminController.java` | `architecture/catalog-and-admin.md` |
| 子 Agent 管理 | 配置子 Agent 定义 | `SubAgentDefinitionAdminController.java` | `reference/subagent-definition-admin-contract.md` |
| 渠道绑定 | QQ Bot 绑定与使用 | `ChannelBindingController.java` | `reference/channel-integration.md` |
| 精选会话 | Featured conversations 管理 | `FeaturedConversationAdminController.java` | `feature-matrix.md` 本表 |
| 产品展示首页 | 未登录访客在 `/` 或随时在 `/product` 看到 Apple 风格产品首页：玻璃球首屏、滚动并入 Logo、三阶段任务演示、智能体协作展示、四类示例作品与精选回放入口；已登录用户 `/` 仍直达工作台 | `ui/src/pages/Product/index.tsx`、`BrandWave.tsx`、`TaskDemo.tsx`、`Showcase.tsx`、`ui/src/router/index.tsx` | `product/DESIGN.md` §19、`architecture/frontend-architecture.md` |
| 精选会话公网详情与 replay | 公网卡片、详情和受控 replay；旧单 run replay 端点处于兼容期并返回 `Deprecation` / `Link` 响应头，前端走 canonical `/rows` | `FeaturedConversationPublicQueryApplicationService.java`、`AgentFeaturedConversationController.java` | `reference/featured-conversation-publication-contract.md`、`reference/api-catalog.md` |
| Task Review | 审查、trace bundle、评测报告 | `AgentTaskReviewController.java` | `evaluation-and-task-review.md` |
| 评测 | PR/nightly/release 自动评测 | `scripts/start-eval.ps1`、`evals/agent/` | `evaluation-and-task-review.md` |

## 维护规则

- 新增用户可见能力时，必须更新本表。
- 新增能力若没有稳定文档入口，只能在主文档列填 `feature-matrix.md 本表`，随后必须补专题文档。
- 本表只写功能，不堆代码细节；代码细节放在架构和参考文档里。
