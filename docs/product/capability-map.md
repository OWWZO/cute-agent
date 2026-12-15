---
title: 产品能力地图
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-07
verified_commit: 86e17304
scope: ui + trigger + case + domain + infrastructure + cute-tool
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 产品能力地图

> 本文由 zread 快照辅助整理，用于建立“用户能做什么”与“代码从哪里进去”的对应关系；细节以链接到的正式文档和一手代码为准。

## 它解决什么问题

`docs/product/PRODUCT.md` 描述产品定位，`docs/product/DESIGN.md` 描述界面语言，但它们不回答“某个用户可见能力对应哪些代码入口”。本文补齐这层映射，让新人、开发者和 Agent 都能先从能力进入项目，而不是从类列表进入项目。

## 用户可见能力

| 能力 | 用户看到的结果 | 主入口或代码区域 | 验证入口 |
|---|---|---|---|
| 多轮对话与任务执行 | 在会话里提出任务，看到思考、工具过程、结论 | `ui/src/components/ChatView/` → `AiAgentController` → `GptQueryApplicationService` → `BaseAgent` | `docs/architecture/request-flow.md`、`scripts/start-all.ps1` |
| 流式过程观察 | 正文、工具卡、HITL 卡片逐步出现 | `AgentSessionStreamController`、`AgentConversationProjectionController`、`SessionProjectionService` | `docs/architecture/runtime/README.md` |
| 会话历史与回放 | 刷新后恢复历史时间线和产物 | `ConversationHistoryReplayService`、`useConversationProjection` | `docs/architecture/timeline-render-contract.md` |
| 工作记忆续跑 | 下一轮沿用有效上下文，避免从零开始 | `WorkingMemoryHydration`、`WorkingMemoryProjector` | `docs/architecture/data-model.md` |
| 长期记忆 | 保存稳定偏好和项目事实，不作为对话日志 | `domain/agent/memory/ltm`、`infrastructure/memory` | `docs/architecture/ltm-curated-memory-and-forks.md` |
| 多 Agent 协作 | 主 Agent 派生子会话；前台等待完成、后台就绪后返回 ACK，完成通知与后台任务结算独立唤醒父会话；模型可 `SendMessage` 指导/续跑、`TaskStop` 停止、`AgentList` 按需查询 | `AgentDispatchTool`、`SubAgentRunner`、`BackgroundSubAgentExecutor`、`SessionInboxPort` | `docs/architecture/runtime/subagent-spawn.md`、`docs/reference/tool-catalog.md` |
| HITL 人机协作 | 询问用户、审批计划、申请桌面控制后续跑 | `AgentAskUserController`、HITL 让出异常、续跑 API | `docs/guides/runbooks/hitl-resume-failed.md` |
| MCP 与外部工具 | 发现、延迟加载、调用外部工具 | `McpToolExecutor`、`ToolSearch`、`ToolDescribe`、`ToolCall` | `docs/reference/deferred-tool-discovery-contract.md` |
| Skill Runtime | 检索技能说明并在沙箱中执行技能脚本 | `DefaultSkill*`、`skills_search`、`skill_view` | `docs/reference/e2b-skill-sync-contract.md` |
| 浏览器遥控 | 通过 bsk / OpenCLI 操作用户本机浏览器 | `browser` 工具、relay 网关、浏览器扩展、技能契约 | `docs/architecture/browser-relay.md` |
| DeepSearch | 拆解问题、检索证据、分章总结成报告 | `POST /deepsearch`、`cute_tool/tool/deepsearch.py` | `docs/architecture/deep-research.md` |
| 多模态 RAG | 文档入库、混合检索、生成与会话持久化 | `cute_tool/tool/mrag/` | `docs/reference/mrag-workspace-contract.md` |
| 取数 / Table RAG | 目录、表结构召回、Agent 手写 SQL、受控执行；主对话展示阶段条、SQL、图表和 CSV | `table_rag.py`、`ListDataSourcesTool.java`、`RunSqlTool.java`、`DataQueryPanel.tsx` | `docs/architecture/dataquery-and-get-data-landing.md`、`docs/architecture/timeline-render-contract.md` |
| 代码沙箱与 E2B | 本地或云端执行代码，同步工作区和技能；绑定丢失时人工恢复 | `sandbox_routes.py`、`UserSandboxManager` | `docs/reference/e2b-user-sandbox-lifecycle-contract.md`、`docs/guides/runbooks/e2b-sandbox-binding-recovery.md` |
| 文档与产物交付 | 通过代码/Skill 脚本生成 PPT、Excel、文档、3D 等可预览产物 | CodeExecutionTool + Skill Runtime + 文件服务 | `docs/architecture/workspace-and-artifacts.md` |
| Agent 评测 | 用 case、trace、评分器和 gate 判断效果 | `evals/agent` | `docs/architecture/evaluation-and-task-review.md` |
| 精选会话公网发布 | 发布 ONLINE 精选并提供受控 replay | `FeaturedConversationPublicQueryApplicationService.java` | `docs/reference/featured-conversation-publication-contract.md` |
| Agent Browser 云端会话 | 按用户创建、复用、重置 Kernel 浏览器并打开 live view | `AgentBrowserSessionAdapter.java`、`AgentBrowserController.java` | `docs/reference/agent-browser-session-contract.md` |
| 会话 Todo | 整表替换会话任务清单并跨 run 持久化 | `TodoWriteTool.java`、`SessionTaskListStore.java` | `docs/reference/session-todo-contract.md` |
| 会话树状态批量显示 | 子 Agent 树节点显示最新 run 状态与中断原因 | `ExecutionLedgerQueryService` → `SubAgentsPanel` / `SubAgentDirectoryPanel` | `docs/reference/session-tree-status-contract.md` |
| 运行中历史合并 | 运行中会话刷新后恢复并合并历史、实时和预览轨迹 | `sessionBootstrap.ts` → `useConversationProjection.ts` → `SessionTimelinePreview.tsx` | `docs/architecture/session-trace-merge-contract.md` |
| WebFetch 结构化失败 | 抓取失败按 HTTP、下载、内容、重定向、体积分类 | `cute-tool/cute_tool/tool/web_fetcher.py` | `docs/reference/webfetch-error-taxonomy.md` |
| HTML 动态页面 Reader 回退 | 普通 WebFetch 与 DeepSearch 共用：HTML 直连优先，下载失败（403/404/5xx/超时等）或正文提取为空时按搜索优先级回退 Exa → Tavily → Firecrawl → AnySearch → Diffbot → Tavily keyless → Exa MCP → Parallel MCP，再兜底 Jina Reader；200 空壳/登录页由工具描述引导浏览器复核 | `cute-tool/cute_tool/tool/web_fetcher.py`、`WebFetchTool.java` | `docs/reference/webfetch-cache-and-circuit-breaker.md` |
| PDF/Office/CSV 文档路由 | 普通 WebFetch 与 DeepSearch 共用；URL 提示命中时按搜索优先级回退：PDF 为 Exa → Tavily → Firecrawl → AnySearch → Diffbot → Tavily keyless → Exa MCP → Parallel MCP → Jina；Office 为 Exa → Firecrawl → Exa MCP → Jina；CSV 为 Exa → Tavily → Firecrawl → AnySearch → Tavily keyless → Exa MCP → Parallel MCP → Jina；全部失败提示 Bash 下载后阅读 | `cute-tool/cute_tool/tool/document_fetch/` | `docs/reference/webfetch-cache-and-circuit-breaker.md` |

## 能力到文档的阅读路径

### 高价值专题的代码落点

| 专题 | 当前正式落点 | 证据状态 | 说明 |
|---|---|---|---|
| 长期记忆 | `docs/reference/tools-and-subagents.md`、`docs/architecture/data-model.md` | 部分核 | 只作为能力边界，不把 zread 叙述当事实源 |
| 多智能体 | `docs/architecture/runtime/subagent-spawn.md`、`docs/rfcs/0002-child-session-replay-boundary.md` | 已核关键类路径 | 独立会话 / run、Session Inbox、UI 与账本结算边界 |
| Skill Runtime | `docs/reference/tools-and-subagents.md` | 部分核 | 程序性记忆入口，需按当前代码再核工具清单 |
| 浏览器遥控 | `docs/reference/tools-and-subagents.md` | 部分核 | 保留为工具生态线索，不在本轮展开协议细节 |
| FastAPI 工具服务 | `docs/reference/tools-and-subagents.md`、`docs/reference/config-reference.md` | 部分核 | `cute-tool/cute_tool/api/` 与 `.env_template` 是入口 |
| DeepSearch | `docs/reference/tools-and-subagents.md` | 部分核 | 入口在 `cute_tool/tool/deepsearch.py`，细节未逐行核 |
| 多模态 RAG | `docs/reference/tools-and-subagents.md` | 部分核 | 入口在 `cute_tool/tool/mrag/`，细节未逐行核 |
| NL2SQL / Table RAG | `docs/reference/tools-and-subagents.md` | 部分核 | 入口在 `table_rag.py` 与 Java 执行闭环 |
| E2B 沙箱 | `docs/reference/tools-and-subagents.md` | 部分核 | 入口在 `sandbox_routes.py`、`UserSandboxManager` |
| 文档生成 | `docs/reference/tools-and-subagents.md` | 部分核 | 入口在 CodeExecutionTool / Skill Runtime 与文件产物链路 |
| 前端工作台 | `docs/architecture/request-flow.md`、`docs/architecture/timeline-render-contract.md` | 已核前端关键路径 | 流式渲染与时间线身份规则已吸收 |
| 文件预览与回放 | `docs/architecture/timeline-render-contract.md`、`docs/guides/runbooks/replay-missing-events.md` | 部分核 | 排障边界已吸收，组件细节仍需专题化 |
| 评测框架 | `docs/reference/testing-contract.md` | 部分核 | `evals/agent` 作为能力索引，非测试契约真相源 |
| 配置安全 | `docs/reference/config-reference.md`、`docs/reference/protocol-contracts.md` | 部分核 | 不提交密钥；协议默认值以代码 + `specs/031` 为准 |

本轮没有把 zread 专题原文直接升级为正式专题文档。原因是这些专题里相当一部分只完成“部分核”，
按 `docs/DOCUMENTATION.md` 的证据规则，不能写成当前事实。

1. 先读 `docs/README.md`，确定自己要找的是教程、指南、参考、解释还是决策。
2. 想理解“请求怎么进来、事件怎么回去”，读 `docs/architecture/request-flow.md`。
3. 想理解“模块边界在哪里”，读 `docs/architecture/module-map.md`。
4. 想理解“事实存在哪里”，读 `docs/architecture/data-model.md`。
5. 想动手跑，读 `docs/guides/tutorials/quick-start.md` 和 `docs/guides/how-to/local-setup.md`。
6. 想查配置、协议、测试约束，读 `docs/reference/`。

## 核心术语

| 术语 | 含义 |
|---|---|
| Agent Runtime | Java 后端中负责会话、编排、账本、HITL 和工具调度的运行时 |
| Tool Runtime | `cute-tool` 中负责 DeepSearch、RAG、沙箱、文档生成等重型工具的 Python 运行时 |
| Execution Ledger | 以 Session / Run 为骨架的执行事实图，不只是一个日志表 |
| Working Memory | 下一轮 prompt 的上下文投影，不是历史回放本体 |
| Timeline Item | 前端时间线的稳定事实单元，以 `itemId` 为身份 |
| SSE Event | 观察流上的传输帧；`eventSeq` 是回放与去重游标 |
| HITL | Agent 让出控制权，等用户决策后以 continuation run 恢复 |
| Session Inbox | 后台任务跨 run、跨重启回传结果的事实源 |

## 证据与边界

- 主链路事实以 `docs/architecture/README.md`、`docs/architecture/runtime/README.md` 的代码实证为准。
- 产品定位以 `docs/product/PRODUCT.md` 为准，界面规范以 `docs/product/DESIGN.md` 为准。
- zread 页面只作为能力线索，不替代代码核对。
- 代码基线：`86e17304`；本轮已核对 `pom.xml` 模块声明、关键类路径和 `docs/architecture/README.md` 的实证结论。
