# Cute-agent 文档覆盖矩阵

> 这份表不是教程，而是“还有哪里没写”的总账。每次补文档后都要更新它，并由修改代码的 Agent 自行复核代码与文档覆盖关系。

## 目标

把项目的高价值代码区域、功能域、工具、接口、事件、配置和测试地图映射到文档。目标不是逐文件写文档，而是确保每个重要的代码簇都有稳定入口，能被人和 Agent 按图索骥。

## 标记说明

- `已覆盖`：有稳定文档入口，且文档中有代码锚点、保护测试或修改检查清单。
- `部分覆盖`：有文档，但只是概览、历史计划或散落在多个文档中。
- `未覆盖`：没有稳定文档入口。
- `生成物/无需逐项`：构建产物、缓存、依赖目录、fixture 数据，不应逐文件写文档。

## 产品演进与待验证架构

以下仅记录讨论与验证范围，当前可用能力仍以 [功能矩阵](product/feature-matrix.md) 为准。

| 讨论范围 | 状态 | 入口 |
|---|---|---|
| 用户场景、功能优先级、工程风险、验收与运营指标 | 讨论稿 | [产品审视与路线](product/product-evolution-review.md) |
| Java 控制与执行角色、业务归属、跨节点调度和恢复 | 提案 | [平台目标架构](rfcs/0005-agent-platform-target-architecture.md) |
| Python 文件服务、算力沙箱、共享存储和版本发布 | 提案 | [共享工作区](rfcs/0006-shared-sandbox-workspace.md) |
| 本地 SSD、Workspace Service、算力池和版本快照 | 提案 | [分层工作区架构](rfcs/0007-layered-workspace-and-sandbox-architecture.md) |

## 主干架构

| 代码/功能区域 | 入口 | 覆盖 | 主文档 |
|---|---|---|---|
| Java 多模块边界 | `pom.xml`、各 `Cute-agent-*` 模块 | 已覆盖 | `docs/architecture/module-map.md` |
| 主请求链路 | `AiAgentController`、`GptQueryApplicationService` | 已覆盖 | `docs/architecture/request-flow.md` |
| 全局数据流 | trigger → case → domain → infrastructure → db | 已覆盖 | `docs/architecture/data-flow-overview.md` |
| 执行账本与回放 | `ledger/`、`replay/` | 已覆盖 | `docs/architecture/data-model.md`、`docs/architecture/runtime/ledger-write.md` |
| SSE / 会话流 | `AgentStreamProjection`、`AgentSessionStreamController` | 已覆盖 | `docs/architecture/runtime/sse-stream.md` |
| HITL | `AskUser`、`PlanApproval`、`DesktopControl` | 已覆盖 | `docs/architecture/runtime/hitl-resume.md` |
| 子 Agent 启动 | `SubAgentRunner`、`SubAgentContextFactory` | 部分覆盖 | `docs/architecture/runtime/subagent-spawn.md` |
| 部署视图 | `docker-compose.yml`、Compose 配置 | 已覆盖 | `docs/architecture/deployment-view.md` |

## 已补的子系统

| 代码/功能区域 | 入口 | 覆盖 | 主文档 |
|---|---|---|---|
| 前端架构 | `ui/src/components/ChatView`、`services`、`hooks` | 已覆盖 | `docs/architecture/frontend-architecture.md` |
| 数据查询/RAG | `dataagent`、`rag`、`dataquery` | 已覆盖 | `docs/architecture/dataquery-rag.md` |
| 记忆系统 | `memory/`、`SessionContext*`、`WorkingMemoryCompactor` | 已覆盖 | `docs/architecture/memory-system.md` |
| 工具/MCP/Code Mode | `runtime/tool`、`mcp`、`codemode` | 已覆盖 | `docs/architecture/mcp-tool-runtime.md` |
| 浏览器中继/BSK | `browserrelay`、`trigger/http/browser/bsk` | 已覆盖 | `docs/architecture/browser-relay.md` |
| 评测/Task Review | `review/`、`evals/agent/` | 已覆盖 | `docs/architecture/evaluation-and-task-review.md` |
| 认证与安全 | `auth/`、`security/`、`ChannelBindingOwnershipAdapter` | 已覆盖 | `docs/architecture/auth-and-authorization.md` |
| 可观测性 | `docs/dev-ops`、`.github/workflows`、`scripts` | 已覆盖 | `docs/dev-ops/observability.md` |
| 热点（AIHOT 对齐）基础、内容生产、公开出口、公开阅读站与后台管理 | `hotspot` 包、49 张表、队列/回执/缓存/鉴权、六类信源采集、内容处理、事件归组、热榜与日报/周报/月报、公开 API、RSS、MCP、Agent Markdown、发现文件、媒体出口、站点 API、公开阅读页面、收藏/已读/主题字体、公开反馈与后台处理、FULLTEXT ngram 搜索、预渲染与 `/workspace/hotspot/**` 运营后台 | 基本覆盖（B1 基础 + B2 内容生产 + B3 公开出口 + B4 公开阅读站 + B5 后台管理 + B6 读者个性化与反馈；已补 Jina/RSC/X Article 正文回退、引用翻译、评测产物入库、告警投递、预筛 UNKNOWN 继续精选、阅读组展开与英文入口；剩余：英文按需队列、英文事件/报告/主题/搜索完整内容、后台 4 页签外入口） | `docs/reference/database-schema.md`、`docs/reference/configuration-catalog.md`、`docs/architecture/module-map.md`、`docs/reference/api-catalog.md`、`docs/reference/test-suite-map.md`、`docs/architecture/frontend-architecture.md` |
| 热点运维、告警、备份与故障恢复 | 告警扫描、通知幂等租约、每日备份与保留期清理、IndexNow/百度推送状态、后台运维接口、本地假模型故障注入 | 已覆盖（B5 运维恢复；告警扫描已接入投递目标并按 NOW/LATER 分级，不再只写日志） | `docs/reference/api-catalog.md`、`docs/reference/configuration-catalog.md`、`docs/reference/database-schema.md`、`docs/architecture/module-map.md`、`docs/reference/test-suite-map.md` |
| 热点效果对拍、压测与安全验收 | `Cute-agent-app/src/test/resources/hotspot/golden/` 黄金样本、`HotspotQualityEvalCli` 真实模型 runner、`HotspotRelationJudge` pair judge、`HotspotEmbeddingTextParityTest`、`HotspotGrayPromptParityTest`、`scripts/hotspot/compare.ps1` 对拍、`scripts/hotspot/load-public.js` k6 压测、`SecurityHardeningTest`、`PublicContractsTest` | 部分覆盖（真模型精选/关系、事件 embedding 向量/字节与最终事件成员对拍、实时对拍、10 分钟压测、桌面/移动截图已实跑；精选一致率 0.962 通过但 recall 0.582 vs 0.618 差 0.036，关系 macro-F1 0.917 vs 0.893、同事件 precision 0.966≥0.964 通过；SC-004/005 因参照站数据稀疏跳过） | `docs/reference/test-suite-map.md`、`docs/reference/api-catalog.md`、`docs/architecture/module-map.md` |
| 热点 Linux 生产部署 | `deploy/hotspot/docker-compose.yml`（单 Java 进程 + MySQL 8.4 + Nginx）、`deploy/hotspot/nginx.conf`、`deploy/hotspot/env.example` | 已覆盖（T160 产物，待 T162 Linux 实机验证） | `specs/033-aihot-java-port/quickstart.md` 第 8 节、`docs/reference/configuration-catalog.md` |

## 全量目录层

| 目录/契约 | 入口 | 覆盖 | 主文档 |
|---|---|---|---|
| 功能全集 | `README.md`、`capability-map`、各前端页面 | 部分覆盖 → 已覆盖 | `docs/product/feature-matrix.md` |
| Agent 工具全集 | `runtime/tool`、`runtime/agent`、配置工具列表 | 部分覆盖 → 已覆盖 | `docs/reference/tool-catalog.md` |
| HTTP/SSE API 全集 | `Cute-agent-trigger/**/*Controller.java` | 部分覆盖 → 已覆盖 | `docs/reference/api-catalog.md` |
| 事件协议全集 | stream frame、timeline、data query、HITL | 部分覆盖 → 已覆盖 | `docs/reference/event-catalog.md` |
| 配置全集 | `application*.yml`、`@ConfigurationProperties` | 部分覆盖 → 已覆盖 | `docs/reference/configuration-catalog.md` |
| 测试地图 | Java/前端/Python eval 测试目录 | 部分覆盖 → 已覆盖 | `docs/reference/test-suite-map.md` |

## 子 Agent 第一轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| LLM 调用、Prompt、失败分类 | 已覆盖 | `docs/architecture/llm-invocation-and-prompt.md` |
| OpenUI / GenUI / Autofix | 已覆盖 | `docs/architecture/openui-protocol.md` |
| Cute UI JS 运行时 / 组件目录 / Autofix | 已覆盖 | `docs/architecture/cute-ui-runtime.md` |
| 评测门禁与 Benchmark | 已覆盖 | `docs/architecture/evaluation-gates-and-benchmarks.md` |
| QQ Bot / 渠道接入 | 已覆盖 | `docs/reference/channel-integration.md` |
| Workspace、产物与预览 | 已覆盖 | `docs/architecture/workspace-and-artifacts.md` |
| 孤儿运行对账与启动恢复 | 已覆盖 | `docs/architecture/ledger-reconciliation.md` |
| 会话预览与预览内追问 | 已覆盖 | `docs/architecture/session-preview-contract.md` |
| Catalog / 管理后台 | 已覆盖 | `docs/architecture/catalog-and-admin.md` |
| 文件与图片工具链 | 已覆盖 | `docs/reference/file-and-image-tools.md` |
| DeepSearch | 已覆盖 | `docs/architecture/deep-research.md` |

## 子 Agent 第二轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 子 Agent 运行时不变量总表 | 已覆盖 | `docs/architecture/subagent-runtime-invariants.md` |
| HITL 卡片字段级参考 | 已覆盖 | `docs/reference/hitl-cards.md` |
| PlanMode 门禁与审批续跑 | 已覆盖 | `docs/architecture/plan-mode-and-task-control.md` |
| `$$$` 文件卡与 artifactKeys | 已覆盖 | `docs/reference/artifact-card-contract.md` |
| cute-tool 运行时契约 | 已覆盖 | `docs/reference/cute-tool-runtime-contracts.md` |
| 数据库迁移链与 schema 差异 | 已覆盖 | `docs/reference/migration-ledger.md` |

## 子 Agent 第三轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 会话级 Skill / MCP 差集开关 | 已覆盖 | `docs/reference/session-capability-toggle.md` |
| Canonical Timeline 事件信封字段 | 已覆盖 | `docs/reference/canonical-event-envelope.md` |
| LLM 流式失败诊断字段与链路 | 已覆盖 | `docs/architecture/llm-stream-failure-diagnostics.md` |

## 子 Agent 第四轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 后台唤醒与 Session Inbox 行锁投递 | 已覆盖 | `docs/architecture/background-wake-and-session-inbox.md` |
| WebFetch 缓存、文档路由链、HTML Reader 回退与按 Origin 熔断 | 已覆盖 | `docs/reference/webfetch-cache-and-circuit-breaker.md` |
| Live SSE 到 Canonical Timeline 信封增强 | 已覆盖 | `docs/architecture/live-timeline-envelope-adapter.md` |
| 会话树批量状态与重启中断显示 | 已覆盖 | `docs/reference/session-tree-status-contract.md` |
| Semantic Judge 证据与缓存链 | 已覆盖 | `docs/architecture/semantic-judge-contract.md` |
| Responses 模型探测与选择门禁 | 已覆盖 | `docs/architecture/model-probe-and-selection-gate.md` |

## 子 Agent 第五轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| Task Review 异步作业服务 | 已覆盖 | `docs/reference/eval-service-api.md` |
| Agent 统一入站协议 | 已覆盖 | `docs/architecture/agent-ingress-protocol.md` |
| 会话流协议契约单一真相源 | 已覆盖 | `docs/architecture/conversation-protocol-contract.md` |
| 旧会话流帧退役条件与删除清单 | 已覆盖 | `docs/architecture/legacy-session-stream-frame-retirement.md` |

## 子 Agent 第六轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 取数原子工具（目录 / 召回 / 表结构 / run_sql 落盘） | 已覆盖 | `docs/architecture/dataquery-and-get-data-landing.md` |
| run_sql 阶段条与主对话右侧问数面板 | 已覆盖 | `docs/architecture/dataquery-and-get-data-landing.md`、`docs/architecture/timeline-render-contract.md`、`docs/reference/frontend-file-preview-contract.md` |
| 官方 Benchmark / Judge Benchmark / A-B 对照 | 已覆盖 | `docs/architecture/benchmark-adapters-and-comparison.md` |
| 前端工具预览源与模型轮次排序 | 已覆盖 | `docs/architecture/tool-preview-source-contract.md` |

## 子 Agent 第七轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| OpenCLI manifest 导入与任务提交 | 已覆盖 | `docs/reference/tool-catalog-task-submission.md` |
| Task Review 行动项与证据定位 | 已覆盖 | `docs/reference/task-review-action-and-evidence-contract.md` |
| 协作模式与 Agent Profile 选择 | 已覆盖 | `docs/architecture/collaboration-mode-and-agent-profile.md` |
| 子会话产物迁移运维流程 | 已覆盖 | `docs/guides/runbooks/migrate-subagent-file-scope.md` |

## 子 Agent 第八轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| cute-tool 服务角色与桌面会话反代 | 已覆盖 | `docs/architecture/cute-tool-service-roles-and-desktop-session.md` |
| Skill frontmatter/scripts.yaml 安全写回 | 已覆盖 | `docs/reference/skill-package-frontmatter-and-script-contract.md` |
| 文件服务产物发布与 ETag/Range/CSP | 已覆盖 | `docs/reference/file-service-artifact-publishing-contract.md` |
| LLM cache token 与流式工具身份 | 已覆盖 | `docs/architecture/llm-usage-and-stream-tool-identity.md` |

## 子 Agent 第九轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| E2B 会话内 Skill 按引用增量同步 | 已覆盖 | `docs/reference/e2b-skill-sync-contract.md` |

## 子 Agent 第十轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 会话切换 Bootstrap 恢复协议 | 已覆盖 | `docs/architecture/session-bootstrap-recovery-contract.md` |
| 后台任务账本/UI/父流三路结算 | 已覆盖 | `docs/architecture/background-task-settlement-contract.md` |
| 远端工具产物适配与 Browser Viewport | 已覆盖 | `docs/reference/remote-tool-artifact-adapter-contract.md` |

## 仍待深化的专题

| 专题 | 当前状态 | 建议 |
|---|---|---|

## 子 Agent 第十一轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 内置策展 LTM、flush 与后台 review fork | 已覆盖 | `docs/architecture/ltm-curated-memory-and-forks.md` |
| 延迟工具目录与 ToolSearch / ToolDescribe / ToolCall | 已覆盖 | `docs/reference/deferred-tool-discovery-contract.md` |
| host/browser CLI 产物捕获与物化 | 已覆盖 | `docs/reference/cli-artifact-capture-contract.md` |
| 会话历史与 run 的 keyset 游标分页 | 已覆盖 | `docs/reference/history-pagination-cursor-contract.md` |
| 会话偏好持久化 | 已覆盖 | `docs/reference/session-preferences-contract.md` |
| 代码型工具调用 intent 字段 | 已覆盖 | `docs/reference/tool-call-intent-contract.md` |
| 会话工作区整包下载 | 已覆盖 | `docs/reference/workspace-archive-api.md` |

## 明确不逐文件覆盖

## 子 Agent 第十二轮审计后补充

## 子 Agent 第十三轮审计后补充

## 子 Agent 第十四轮审计后补充

## 子 Agent 第十五轮审计后补充

## 子 Agent 第十六轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| E2B 用户沙箱生命周期与会话隔离 | 已覆盖 | `docs/reference/e2b-user-sandbox-lifecycle-contract.md` |
| 回放与流式计时 | 已覆盖 | `docs/reference/replay-timing-contract.md` |
| 上下文用量分段与计量 | 已覆盖 | `docs/reference/context-usage-contract.md` |

## 子 Agent 第十七轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 会话树批量状态查询与树节点显示 | 已覆盖 | `docs/reference/session-tree-status-contract.md` |
| 运行中历史、实时与预览轨迹合并 | 已覆盖 | `docs/architecture/session-trace-merge-contract.md` |
| LLM 失败分类、取消与用户提示 | 已覆盖 | `docs/reference/llm-failure-classification-contract.md` |
| cute-tool WebFetch 结构化错误码与文档 provider 回退链错误 | 已覆盖 | `docs/reference/webfetch-error-taxonomy.md` |
| 本地京东评论采集脚本 | 已覆盖 | `docs/reference/local-collector-script-contract.md` |

## 子 Agent 第十八轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 精选会话公网发布与 replay 越权边界 | 已覆盖 | `docs/reference/featured-conversation-publication-contract.md` |
| Agent Browser 云端会话、live view 与凭证脱敏 | 已覆盖 | `docs/reference/agent-browser-session-contract.md` |
| 前端 Turn 分组、导航轨与工作时长口径 | 已覆盖 | `docs/architecture/turn-grouping-and-navigation-contract.md` |
| 会话 Todo 整表替换与持久化一致性 | 已覆盖 | `docs/reference/session-todo-contract.md` |
| Ubuntu server-bundle 打包、填充与模板渲染 | 已覆盖 | `docs/dev-ops/server-bundle-packaging-contract.md` |
| 根 pom 跳测时的 Java 单类直跑脚本 | 已覆盖 | `docs/guides/how-to/run-a-single-test.md`、`docs/reference/testing-contract.md` |

## 子 Agent 第十九轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| HTML 画布发布、参数抢救与链接探活 | 已覆盖 | `docs/reference/canvas-publish-contract.md` |
| OpenUI 意图修复执行器约束 | 已覆盖 | `docs/reference/openui-intent-repair-contract.md` |
| Composer 模型选择与思考能力推断 | 已覆盖 | `docs/reference/composer-model-selection-contract.md` |

## 子 Agent 第二十轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| Skill 脚本隔离执行与产物上传 | 已覆盖 | `docs/reference/skill-script-runtime-contract.md` |
| 文件产物交付与 Skill 脚本生成 | 已覆盖 | `docs/reference/skill-script-runtime-contract.md`、`docs/architecture/workspace-and-artifacts.md` |
| TaskStop 与后台子 Agent 递归取消 | 已覆盖 | `docs/reference/task-stop-and-child-cancellation-contract.md` |
| WorkBuddyBench Docker 官方验证器 | 已覆盖 | `docs/reference/workbuddybench-docker-verifier-contract.md` |
| Composer 附件上传队列状态机 | 已覆盖 | `docs/reference/composer-attachment-upload-contract.md` |

## 子 Agent 第二十一轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| E2B Desktop 模板启动与自检 | 已覆盖 | `docs/reference/e2b-desktop-template-startup-contract.md` |
| MRAG 文档解析的 MinerU / PaddleOCR-VL 外部服务 | 已覆盖 | `docs/reference/mrag-document-parsing-contract.md` |

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 工具失败信号与执行事实真实性 | 已覆盖 | `docs/architecture/tool-execution-truthfulness-contract.md` |
| Agent 级工具重载状态隔离 | 已覆盖 | `docs/reference/agent-tool-reload-state-contract.md` |

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| Judge Benchmark 校准与 license 边界 | 已覆盖 | `docs/architecture/judge-benchmark-calibration-contract.md` |
| 产品轨迹质量 Judge 与 Process / Multi-Agent View | 已覆盖 | `docs/architecture/trajectory-quality-and-trace-views.md` |
| 评测运维采样、定时调度与过拟合检查 | 已覆盖 | `docs/architecture/eval-ops-sampling-and-overfit-contract.md` |

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| MRAG 多模态知识库工作台 | 已覆盖 | `docs/reference/mrag-workspace-contract.md` |
| SOP 工作台与 PlanSOP 召回 | 已覆盖 | `docs/reference/sop-workspace-and-recall-contract.md` |
| Composer Prompt 上下文尾块 | 已覆盖 | `docs/reference/composer-prompt-context-contract.md` |
| 工作区标签页状态与滚动恢复 | 已覆盖 | `docs/architecture/workspace-and-artifacts.md` |
| Office 预览链接安全 | 已覆盖 | `docs/architecture/workspace-and-artifacts.md` |
| Code Interpreter 最终答案判定 | 已覆盖 | `docs/reference/cute-tool-runtime-contracts.md` |

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 前端 window 会话事件 | 已覆盖 | `docs/reference/event-catalog.md`、`docs/architecture/session-preview-contract.md` |
| WebSearch 多 provider 路由 | 已覆盖 | `docs/reference/websearch-provider-routing-contract.md` |
| 图片生成 Grok 路由、编辑模式、Agent 单图工具与工作区路径落盘 | 已覆盖 | `docs/reference/file-and-image-tools.md` |
| 本地一键启动脚本编排 | 已覆盖 | `docs/reference/local-dev-script-contract.md` |

## 子 Agent 第二十二轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| Skill 发现、目录签名 / TTL 缓存、prompt 索引降级 | 已覆盖 | `docs/reference/skill-discovery-index-and-refresh-contract.md` |
| PR OpenCodeReview 自动化、最小权限与 sticky 总结 | 已覆盖 | `docs/dev-ops/pr-ocr-review-contract.md` |
| 共享 OkHttp Dispatcher / 连接池容量与指标 | 已覆盖 | `docs/dev-ops/http-client-capacity-and-metrics-contract.md` |
| workspace_write/edit 的 structuredPatch、算法内超时、真实路径校验与前端 patch 优先渲染 | 已覆盖 | `docs/architecture/workspace-edit-diff-contract.md` |
| MCP Prompt 显式读取、Completion 与 runtime-status | 已覆盖 | `docs/reference/mcp-prompt-and-completion-contract.md` |

## 子 Agent 第二十三轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 渠道终答直推、幂等降级与产物附件推送 | 已覆盖 | `docs/reference/channel-terminal-push-contract.md` |
| 前端统一文件预览类型与面板分派 | 已覆盖 | `docs/reference/frontend-file-preview-contract.md` |
| auto_analysis 代码型分析 Agent 协议 | 已覆盖 | `docs/architecture/auto-analysis-code-agent.md` |
| Agent 树可视化布局与交互 | 已覆盖 | `docs/reference/agent-tree-visualization-contract.md` |

## 子 Agent 第二十四轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 认证会话、refresh token 轮换与 cookie 生命周期 | 已覆盖 | `docs/reference/auth-session-and-refresh-contract.md` |
| A/B 实验指纹、Cell 隔离、重试与报告建议 | 已覆盖 | `docs/reference/ab-experiment-cell-contract.md` |
| MCP 冷却探测调度器单任务与生命周期 | 已覆盖 | `docs/reference/mcp-cooldown-probe-scheduler-contract.md` |
| 提示词装配与数字员工工具描述裁剪 | 已覆盖 | `docs/architecture/prompt-assembly-and-digital-employee-contract.md` |
| E2B 会话上下文隔离真实沙箱验证脚本 | 已覆盖 | `docs/reference/e2b-session-context-verification-contract.md` |

## 子 Agent 第二十五轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| MCP InputRequired 隐藏续跑快照与 fail-closed 恢复 | 已覆盖 | `docs/reference/mcp-input-required-resume-contract.md` |
| 模型连接测试与 Responses probe 边界 | 已覆盖 | `docs/dev-ops/model-connection-testing-contract.md` |
| 评测 CI 触发、发布确认与证据产物 | 已覆盖 | `docs/dev-ops/evaluation-ci-contract.md` |

## 子 Agent 第二十六轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 共享 RunBudget、工具预算门禁与最终答案预留 | 已覆盖 | `docs/architecture/run-budget-and-final-answer-reserve.md` |
| 评测 Trace 1.1 事实字段与缓存效率口径 | 已覆盖 | `docs/reference/evaluation-trace-contract.md` |
| HITL 让出工具调用配对与提交后发卡 | 已覆盖 | `docs/architecture/runtime/hitl-yield-pairing-contract.md` |
| 浏览器配对与内部 RPC 安全边界 | 已覆盖 | `docs/reference/browser-pairing-and-internal-rpc-contract.md` |

## 子 Agent 第二十七轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 远端 Bash 与宿主 CLI 的命令执行安全边界 | 已覆盖 | `docs/reference/command-execution-boundary-contract.md` |
| Cute / Codex 对照评测运行器与 workspace 校验 | 已覆盖 | `docs/reference/agent-comparison-runner-contract.md` |
| HTML 预览同源网页元素拾取协议 | 已覆盖 | `docs/reference/html-preview-element-picker-contract.md` |
| 启动期装配顺序与初始化边界 | 已覆盖 | `docs/reference/startup-assembly-boundary.md` |

## 子 Agent 第二十八轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 后台 Agent 邮箱、通知队列与 SendMessage 路由 | 已覆盖 | `docs/reference/background-agent-mailbox-contract.md` |
| LLM 请求重试与模型 fallback 三层恢复链 | 已覆盖 | `docs/reference/llm-retry-and-model-fallback-contract.md` |
| CompactBench / LongMemEval / MemoryAgentBench 适配器 | 已覆盖 | `docs/reference/continuity-and-memory-evaluation-contract.md` |

## 子 Agent 第二十九轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| Agent 执行器容量、拒绝与可观测性 | 已覆盖 | `docs/reference/agent-executor-capacity-contract.md` |
| 可配置子 Agent 定义管理生命周期 | 已覆盖 | `docs/reference/subagent-definition-admin-contract.md` |
| Badcase 草稿、审批与 Trace 回放闭环 | 已覆盖 | `docs/reference/badcase-draft-and-replay-contract.md` |
| 第三方评分器归一化与 Judge 可信状态 | 已覆盖 | `docs/reference/evaluation-framework-scorers-contract.md` |

## 子 Agent 第三十轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| Code Interpreter 权限策略与运行时 I/O 守卫 | 已覆盖 | `docs/reference/code-interpreter-permission-and-runtime-guard-contract.md` |
| 会话内追问与 Todo 任务条展示 | 已覆盖 | `docs/architecture/session-inline-followup-and-task-display-contract.md` |
| DeepSearch 迭代研究证据链 | 已覆盖 | `docs/architecture/deepsearch-iterative-evidence-contract.md` |
| React / PlanSolve 回合收口与记忆、通知结算 | 已覆盖 | `docs/architecture/runtime-close-and-memory-settlement-contract.md` |

## 子 Agent 第三十一轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| PlanSolve 执行树与协调者编排 | 已覆盖 | `docs/architecture/plansolve-execution-and-orchestration.md` |
| Agent 流事件聚合与回放任务分组 | 已覆盖 | `docs/architecture/agent-stream-accumulator-contract.md` |
| 工具批次并发、取消与让出独占 | 已覆盖 | `docs/architecture/runtime/tool-batch-and-yield-isolation-contract.md` |
| MCP progress 实时进度路由与 UI 生命周期 | 已覆盖 | `docs/reference/mcp-progress-routing-contract.md` |
| 浏览器命令白名单与超时策略 | 已覆盖 | `docs/reference/browser-relay-command-policy-contract.md` |
| session_search 四种调用形态与检索回退 | 已覆盖 | `docs/reference/session-search-tool-contract.md` |

## 子 Agent 第三十二轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| Skill 导入威胁扫描、信任等级与路径防护 | 已覆盖 | `docs/reference/skill-import-security-and-trust-policy-contract.md` |
| LLM Token 估算与工具 Schema 缓存 | 已覆盖 | `docs/reference/llm-token-and-tool-schema-cache-contract.md` |
| BaseTool 无状态与上下文感知描述/schema | 已覆盖 | `docs/reference/base-tool-stateless-contract.md` |
| Responses provider state 持久化隔离 | 已覆盖 | `docs/reference/working-memory-provider-state-isolation-contract.md` |
| BSK 设备授权与 token 续期端点 | 已覆盖 | `docs/reference/bsk-device-authorization-and-token-renewal-contract.md` |

## 子 Agent 第三十三轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 图片 OCR 路径与输出边界 | 已覆盖 | `docs/reference/file-and-image-tools.md` |
| LLM Prompt 冻结、快照折叠、推理拆分与上下文估算 | 已覆盖 | `docs/reference/llm-prompt-freeze-and-reasoning-split-contract.md` |
| `multimodalagent_tool` 远端流式检索 | 已覆盖 | `docs/reference/multimodal-agent-tool-contract.md` |
| DataQuery 基础设施生命周期与 SQL 结构化解析 | 已覆盖 | `docs/reference/dataquery-infrastructure-lifecycle-contract.md` |

## 子 Agent 第三十四轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 工作区五文件工具（Read/Write/Edit/Glob/Grep）与路径语义 | 已覆盖 | `docs/reference/workspace-browse-tool-contract.md` |
| 活跃 Run 注册与后台任务生命周期 | 已覆盖 | `docs/architecture/run-registry-and-background-task-lifecycle-contract.md` |
| 会话展示行 committed snapshot + live delta | 已覆盖 | `docs/architecture/timeline-render-contract.md` |
| 出站 URL 校验与 Pinned Fetch | 已覆盖 | `docs/reference/outbound-url-guard-contract.md` |
| SSE 生命周期与断连检测 | 已覆盖 | `docs/reference/sse-lifecycle-contract.md` |
| 工具入参归一化安全 | 已覆盖 | `docs/reference/tool-argument-normalization-contract.md` |
| 外部 Benchmark 来源与预算策略 | 已覆盖 | `docs/reference/benchmark-source-and-budget-contract.md` |

## 子 Agent 第三十五轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 长期记忆围栏、写入守卫与抽取应用 | 已覆盖 | `docs/reference/ltm-memory-fence-and-extraction-contract.md` |
| 工作台图片生成、落库与历史分页 | 已覆盖 | `docs/reference/workspace-image-generation-and-history-contract.md` |
| 工具产物注册与去重身份 | 已覆盖 | `docs/reference/tool-artifact-registry-contract.md` |
| 桌面预览 URL 安全 | 已覆盖 | `docs/reference/desktop-preview-url-contract.md` |

## 子 Agent 第三十六轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 会话跟随附加与活投影生命周期 | 已覆盖 | `docs/architecture/session-follow-and-live-projection-contract.md` |
| 工具模型可见内容块与输出预算 | 已覆盖 | `docs/reference/tool-observation-and-output-budget-contract.md` |
| 工具契约模型与运行时消费 | 已覆盖 | `docs/reference/tool-contract.md` |
| HITL 决策与续跑 API | 已覆盖 | `docs/reference/hitl-decision-and-resume-api-contract.md` |
| 延迟启动闸门 | 已覆盖 | `docs/architecture/deferred-run-launch-gate-contract.md` |
| 注册密码哈希策略 | 已覆盖 | `docs/reference/password-hashing-policy-contract.md` |
| Session Inbox payload 编解码 | 已覆盖 | `docs/reference/session-inbox-payload-contract.md` |
| Message 复制与 handoff 字段保真 | 已覆盖 | `docs/reference/message-copy-and-handoff-field-contract.md` |

## 子 Agent 第三十七轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| Ledger Timeline Item 身份与回放装配 | 已覆盖 | `docs/architecture/ledger-timeline-item-projection-contract.md` |
| 工具调用账本内部记录 | 已覆盖 | `docs/reference/tool-invocation-ledger-recording-contract.md` |
| ReAct / PlanSolve 终答解析 | 已覆盖 | `docs/reference/react-final-answer-resolution-contract.md` |
| QQ Bot 渠道身份与连接安全 | 已覆盖 | `docs/reference/qqbot-channel-identity-and-security-contract.md` |
| MRAG 召回评测与检索韧性 | 已覆盖 | `docs/reference/mrag-recall-evaluation-and-retrieval-resilience-contract.md` |
| 工具调用回放投影器注册表 | 已覆盖 | `docs/reference/tool-invocation-replay-projectors-contract.md` |

## 子 Agent 第三十八轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| Code Mode 堆水位熔断与进程级冷却 | 已覆盖 | `docs/code-mode.md` |
| Code Mode 配置前缀与环境变量口径 | 已覆盖 | `docs/code-mode.md` |
| 虚拟线程默认 profile 与 prod 容量差异 | 已覆盖 | `docs/dev-ops/java21-virtual-threads.md` |
| 官方 benchmark evaluator 与 task-server 运行面 | 已覆盖 | `docs/reference/benchmark-official-runners-and-task-servers.md` |
| Cute-BrowserStack 子模块能力面与主仓边界 | 已覆盖 | `docs/reference/browserstack-capability-boundary.md` |

## 子 Agent 第三十九轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 子 Agent 种子数据与前向迁移 | 已覆盖 | `docs/reference/subagent-definition-seed-migration-contract.md` |
| Agent 预览身份快照与解析优先级 | 已覆盖 | `docs/reference/agent-preview-identity-snapshot-contract.md` |
| cute-tool 有状态沙箱路由与结构化错误码 | 已覆盖 | `docs/reference/cute-tool-sandbox-error-taxonomy.md` |
| GenUI 3D 预览资源安全与释放 | 已覆盖 | `docs/reference/genui-3d-preview-contract.md` |
| 功能矩阵主文档指针过时 | 已修正 | `docs/product/feature-matrix.md` |

## 子 Agent 第四十轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| SkillsBench / Spider2 / MARBLE / RAG 适配器模式 | 已覆盖 | `docs/reference/benchmark-adapter-mode-contract.md` |
| 四个适配器保护测试 | 已覆盖 | `docs/reference/test-suite-map.md` |
| 渠道绑定二维码前端轮询状态机 | 已覆盖 | `docs/reference/channel-integration.md` |
| SubAgent 管理草稿同步保护 | 已覆盖 | `docs/reference/subagent-definition-admin-contract.md` |
| Task Review 运行选择与回合分组 | 已覆盖 | `docs/architecture/evaluation-and-task-review.md` |
| GenUI 正式文档落点漂移说明 | 已修正 | `docs/architecture/known-drift.md` |

## 子 Agent 第四十一轮审计后补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| Catalog 普通用户写链路与 Skill 包入口 | 已覆盖 | `docs/architecture/catalog-and-admin.md`、`docs/reference/api-catalog.md` |
| DataQuery 启动初始化编排 | 已覆盖 | `docs/reference/dataquery-infrastructure-lifecycle-contract.md` |
| 渠道装配开关与 owner 会话查询边界 | 已覆盖 | `docs/reference/channel-integration.md`、`docs/reference/qqbot-channel-identity-and-security-contract.md` |
| LLM provider 异常跨层清洗 | 已覆盖 | `docs/architecture/llm-stream-failure-diagnostics.md`、`docs/reference/llm-failure-classification-contract.md` |

第 41 轮明确结论：没有新的高价值代码簇需要沉淀；本表记录的是已有专题的细化补充。

## 多会话文档同步入口补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| Agent 开始前先读文档、完成后同步文档的入口规则 | 已覆盖 | `docs/AGENT-DOC-ENTRY.md` |
| 根目录 Agent 入口指向统一文档入口 | 已覆盖 | `AGENTS.md`、`CLAUDE.md` |

## 2026-12-02 E2B 绑定修复补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| E2B paused / 404 / 网络错误分类与同 ID 恢复 | 已覆盖 | `docs/reference/e2b-user-sandbox-lifecycle-contract.md`、`docs/reference/cute-tool-sandbox-error-taxonomy.md` |
| E2B 绑定丢失后的人工备份与回切 | 已覆盖 | `docs/guides/runbooks/e2b-sandbox-binding-recovery.md` |

## 全局文档版本补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 整套文档已吸收到的代码基线 | 已覆盖 | `docs/DOCS-VERSION.md` |
| 全局基线只能在完整自查后提升 | 已覆盖 | `docs/DOCS-VERSION.md`、`docs/AGENT-DOC-ENTRY.md` |

- `ui/dist-doc/`：构建产物。
- `target/`、`node_modules/`：构建和依赖目录。
- `__pycache__/`、`*.pyc`、`.pytest_cache/`、`.ruff_cache/`：缓存。
- `cute-tool/` 内嵌 Python 依赖与工具运行环境：只写边界和调用方式。
- `evals/agent/cases/`、`baselines/`、`fixtures/`：评测数据，不逐条写文档。
- `docs/zread/2026-11-29-111909/`：一次性归档素材，不是当前真相源。

## 2026-12-12 工具路径与预检补充

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 代码/Skill 产物写入当前会话工作区与统一 workspace root 授权边界 | 已覆盖 | `docs/reference/skill-script-runtime-contract.md`、`docs/reference/configuration-catalog.md` |
| `run_sql dryRun` 复用真实静态校验和模型编码物理改写链路 | 已覆盖 | `docs/architecture/dataquery-and-get-data-landing.md`、`docs/reference/tool-catalog.md` |

## 维护节奏

1. 完成一轮代码或文档改动。
2. 运行 `scripts/check-docs.ps1` 和 `scripts/check-docs-extended.ps1`。
3. 由修改代码的 Agent 自行对照当前 diff 复核：找仍未被稳定文档覆盖的代码簇、功能、工具、接口、事件、配置、测试。
4. 若发现缺口，顺手补齐文档，并更新本矩阵。
5. 直到确认没有新的高价值代码簇需要沉淀。

## 会话身份与能力就绪（2026-12-07）

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 新建任务草稿、首条提交目标与空草稿过滤 | 已覆盖 | `docs/architecture/request-flow.md` |
| 会话行流在 session 落库后建连 | 已覆盖 | `docs/architecture/runtime/sse-stream.md` |
| 可选能力 AVAILABLE / DEGRADED / DISABLED 状态机与恢复 | 已覆盖 | `docs/architecture/runtime/README.md` |
| Python `/health` 与 `start-all` 就绪探测 | 已覆盖 | `docs/guides/runbooks/service-wont-start.md` |
| 注册/登录 Bean Validation 边界 | 已覆盖 | `docs/reference/test-suite-map.md` |

## ChatView 重构浏览器验收（2026-12-11）

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 主会话 canonical 行投影、连续发消息收口与 500 行首屏/分页 E2E | 已覆盖 | `docs/reference/chatview-refactor-e2e-2026-12-11.md` |
| ChatView E2E 问题总账（刷新、队列、撤销重发、多标签页、Agent 树） | 已覆盖 | `docs/e2e/chatview-e2e-issue-ledger.md` |
| ChatView 200 组真实浏览器操作矩阵 | 已覆盖 | `docs/e2e/chatview-200-case-matrix-2026-12-16.md` |

## 执行账本 run 身份幂等（2026-12-15）

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 单一创建者 + `ledgerRunId` 显式交接、派发只绑定不重建 | 已覆盖 | `docs/architecture/runtime/ledger-write.md` |
| 仓储按 `requestId` 确定性幂等、仅新建累加 `run_count` | 已覆盖 | `docs/architecture/runtime/ledger-write.md` |
| 准入/派发失败收口与主轮轨迹保留的 MySQL + 投影回归 | 已覆盖 | `docs/reference/test-suite-map.md` |

## Composer 附件占位符协议（2026-12-18）

| 代码/功能区域 | 覆盖 | 主文档 |
|---|---|---|
| 输入框粘贴时插入稳定 `[Image #N]` / `[File #N]`、退格/Delete 整块删除、附件绑定工作区相对路径 | 已覆盖 | `docs/reference/composer-attachment-upload-contract.md` |
| 请求协议携带 `slot` / `kind` / `relativePath`，后端展开机器可读 `[asset:N ...]` | 已覆盖 | `docs/architecture/workspace-and-artifacts.md` |
| 新 run 不再注入平行 `file_context` 清单，图片不转多模态内容块 | 已覆盖 | `docs/architecture/known-drift.md` |
