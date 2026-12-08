---
title: 测试地图
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-08
verified_commit:
scope: java + ui + python eval tests
source_zread:
supersedes:
superseded_by:
---

# 测试地图

## 第十一轮审计补充

第十二轮补充：`ui/src/events/sessionEvents.test.ts` 保护前端会话 wake 事件广播与取消订阅；`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ShellAndWebSearchToolTest.java` 保护 WebSearch provider 顺序与 Grok 引用解析。

第十四轮补充：`evals/agent/tests/test_semantic_judge_contract.py` 同时作为 Judge Benchmark、轨迹质量 Judge 与评测运维契约的保护测试入口。

第十五轮补充：`Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionTruthfulnessTest.java` 保护工具失败判定；`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentStateIsolationTest.java` 与 `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceReadStateCrossTurnTest.java` 保护 Agent 级状态隔离。

第十六轮补充：`cute-tool/tests/test_workspace_mirror.py` 与 `cute-tool/tests/test_bash_sandbox.py` 保护 E2B 会话同步和沙箱生命周期；`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/llm/LlmInvocationLedgerTest.java` 保护计时与账本收口；`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ExecutionLedgerQueryServiceTest.java` 与 `ui/src/components/ChatView/useConversationStream.test.ts` 保护上下文用量聚合与前端消费。

第十七轮补充：`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/ExecutionLedgerQueryServiceBatchStatusTest.java` 保护会话树批量状态查询不产生 N+1；`ui/src/utils/chat/sessionTrace.test.ts`、`ui/src/utils/timeline/mergeTimelineItems.test.ts`、`ui/src/hooks/useSessionTimeline.pages.test.ts` 保护运行中历史、实时与预览轨迹合并；`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/LlmFailureClassifierTest.java` 与 `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/LlmUserFacingErrorTest.java` 保护 LLM 失败分类和中文提示；`cute-tool/tests/test_web_fetcher.py` 与 `cute-tool/tests/test_web_fetch_api.py` 保护 WebFetch 结构化错误码。

第十八轮补充：`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/FeaturedConversationPublicQueryApplicationServiceTest.java` 保护精选 replay 的上线状态和 session 归属；`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentBrowserSessionServiceTest.java` 保护 Kernel 浏览器会话隔离和凭证脱敏；`ui/src/lib/turnGroups.test.ts` 保护续跑、后台唤醒、回放 ID 收集与工作时长合并；`run-junit.sh` 是根 pom 字面量跳测时的 Java 单类直跑入口。

第十九轮补充：`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/canvas/CanvasPublishToolTest.java`、`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/canvas/CanvasPublishArgSalvageTest.java` 与 `ui/src/utils/chat/toolCalls.test.ts` 保护 HTML 画布发布；`ui/src/lib/openui/repairIntent.test.ts` 保护 OpenUI 意图修复执行器；`ui/src/components/GeneralInput/useComposerModelCatalog.test.ts` 保护输入框模型选择与思考能力推断。

第二十轮补充：`cute-tool/tests/test_script_runner.py` 保护 Skill 脚本隔离执行；`cute-tool/tests/test_docgen_service_security.py`、`test_docgen_template_security.py`、`test_docgen_renderer_registry.py` 与 `test_docgen_charts.py` 保护 DocGen 渲染与模板边界；`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/planmode/TaskStopScopeTest.java`、`RunControlCancellationChainTest.java` 与 `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentControlIsolationTest.java` 保护 TaskStop 取消范围；`evals/agent/tests/test_workbuddybench_docker_runner.py` 保护 Docker 验证器；`ui/src/components/GeneralInput/uploadQueue.test.ts` 保护附件上传状态机。

第二十一轮补充：`cute-tool/tests/test_sandbox_backend_config.py` 与 `cute-tool/tests/test_e2b_desktop_startup_diagnostics.py` 保护 E2B Desktop 启动诊断；`cute-tool/tests/test_mineru_client.py`、`test_pdf_parser_mineru_flow.py` 与 `test_paddle_ocr.py` 保护 MRAG 外部解析服务。

第二十二轮补充：`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/DefaultSkillRegistrySnapshotTest.java` 保护 Skill 发现快照；`Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/UnifiedDiffBuilderTest.java` 与 `ui/src/components/Dialogue/tools/toolDiff.test.ts` 保护 workspace_edit diff 生成与渲染；`Cute-agent-case/src/test/java/org/wwz/ai/application/catalog/mcp/McpPromptApplicationServiceTest.java` 与 `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/admin/McpPromptAdminControllerTest.java` 保护 MCP Prompt 目录与参数校验。PR OpenCodeReview 与共享 OkHttp 容量没有独立单测，验收入口分别是 Actions 运行日志和 Actuator 指标。

第二十三轮补充：`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/channel/ChannelTerminalPushReplyTest.java`、`Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/channel/policy/ChannelUrlPolicyTest.java` 与 `ChannelAttachmentFormatterTest.java` 保护渠道终答直推、链接策略和附件段落；`ui/src/components/ActionPanel/fileContentRender.test.ts` 与 `tableFileSize.test.ts` 保护统一文件预览分派和有界渲染；`cute-tool/tests/test_auto_analysis_report.py`、`test_analysis_fc_stream.py`、`test_analysis_fc_extract_code.py` 与 `test_analysis_ops.py` 保护 auto_analysis 协议；`ui/src/components/agentTree/agentTreeLayout.test.ts` 与 `agentTreeOutline.test.ts` 保护 Agent 树布局和摘要。

第二十四轮补充：`Cute-agent-app/src/test/java/org/wwz/ai/test/application/auth/AuthApplicationServiceTest.java` 保护 refresh token 轮换与会话撤销；`evals/agent/tests/test_experiment.py` 与 `test_ab_runner.py` 保护实验指纹和 Cell 重试；`Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/mcp/registry/McpCooldownProbeSchedulerTest.java` 与 `McpRegistryCooldownProbeTest.java` 保护 MCP 冷却探测；`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/DigitalEmployeePromptFormattingTest.java` 与 `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/AgentPromptContractStripTest.java` 保护提示词装配；`cute-tool/tests/test_e2b_session_sync_security.py` 与两个 `cute-tool/scripts/verify_e2b_session_context*.py` 保护 E2B 会话隔离。

第二十五轮补充：`Cute-agent-case/src/test/java/org/wwz/ai/application/agent/askuser/AskUserResumeApplicationServiceTest.java` 保护 MCP InputRequired 的隐藏快照、observation 替换和 fail-closed；`Cute-agent-case/src/test/java/org/wwz/ai/application/catalog/model/ModelConfigApplicationServiceTest.java` 保护连接测试与 Responses probe 持久化边界；评测 CI 没有独立单测，验收入口是三个 workflow 运行日志与上传的 `.eval-runs/` 证据。

第二十六轮补充：`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/RunBudgetFinalizationTest.java` 保护共享预算、工具硬门禁与最终答案预留；`evals/agent/tests/test_cache_efficiency_metrics.py` 保护 Trace 1.1 缓存效率口径；`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/yield/PendingYieldToolCallsTest.java` 保护 HITL 让出 tool_call 配对；`Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/browser/bsk/BskAuthSubProtocolInterceptorTest.java` 与 `BskHandshakeGatewayTest.java` 保护浏览器配对凭证链路。

第二十七轮补充：`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/HostCliPolicyTest.java` 与 `ShellAndWebSearchToolTest.java` 保护宿主 CLI 白名单、社交只读与远端 bash 边界；`evals/agent/tests/test_codex_adapter.py` 与 `test_compare_runner.py` 保护对照评测运行器；`ui/src/lib/webElementPicker/pickerScript.test.ts` 保护网页元素拾取脚本；启动装配没有独立单测，验收入口是启动日志与部署配置。

第二十八轮补充：`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/tasklist/SessionNotificationHubCleanupTest.java` 保护后台通知队列清理；`LlmModelFallbackChainTest.java`、`LlmRequestRetryTest.java`、`LlmRequestRetryCancellationTest.java` 与 `LlmFailureClassifierTest.java` 保护 LLM 三层恢复链；`test_compactbench_adapter.py`、`test_longmemeval_adapter.py` 与 `test_memoryagentbench_adapter.py` 保护连续性与记忆评测适配器。

第二十九轮补充：`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/BoundedVirtualThreadExecutorTest.java` 保护有界执行器的许可、拒绝与取消；子 Agent 定义管理没有独立单测，验收入口是管理接口与 reload 数量；`evals/agent/tests/test_trace_tools.py` 保护 badcase 草稿、审批与回放；`evals/agent/tests/test_internal_suites.py` 保护第三方评分器归一化。

第三十轮补充：`cute-tool/tests/test_ci_agent_permission_recovery.py` 保护代码解释器权限拒绝后的自修复；`cute-tool/tests/test_deepsearch_iterative_flow.py` 保护 DeepSearch 多轮 review、search、edit 与停止原因；`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/execute/ReactTurnCloseSupportTest.java` 保护成功收口顺序、失败收口、Inbox 释放与通知结算。会话内追问与 Todo 展示的验收入口是前端 session 与 task 相关测试集合。

第三十一轮补充：`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/PlanSolveStep2ReactPathTest.java`、`PlanSolveExecutionLedgerIntegrationTest.java`、`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/PlanSolvePromptOrchestrationTest.java` 与 `PrepareAgentContextAssemblyTest.java` 保护 PlanSolve 执行树；`AgentStreamAccumulatorTest.java`、`AgentStreamAccumulatorSubTaskTest.java` 与 `StreamResponseHandlerAccumulatorTest.java` 保护流聚合；`ToolBatchRunnerTest.java`、`ToolExecutionPipelineYieldBatchTest.java` 与 `ToolExecutionPipelineCancellationTest.java` 保护批次并发与让出隔离；`ToolCallEventEmitterProgressTest.java` 保护 MCP 进度事件；`BrowserRelayCommandPolicyTest.java` 保护浏览器命令白名单与超时；`SessionSearchToolTest.java`、`WorkingMemorySessionSearchServiceTest.java`、`WorkingMemorySessionSearchTermBatchTest.java` 与 `SessionSearchServiceDefaultAdapterTest.java` 保护 session_search 契约。

第三十二轮补充：`SkillThreatScannerTest.java`、`SkillInstallPolicyTest.java` 与 `SkillPathGuardTest.java` 保护 Skill 导入安全；`TokenCounterTest.java`、`ToolDefinitionCacheTest.java`、`ToolSchemaNormalizerTest.java` 与 `SpringAiResponsesOptionsMapperTest.java` 保护 token 估算与工具 schema 缓存；`StatelessToolSharingTest.java` 保护 BaseTool 并发无状态；`WorkingMemoryProjectorProviderStateTest.java` 与 `SessionWorkingMemoryProviderStateIsolationTest.java` 保护 provider state 隔离；BSK `/authorize` 验收入口是 `BskAuthSubProtocolInterceptorTest.java`、`BskHandshakeGatewayTest.java` 与 `BskSubProtocolHandshakeHandlerTest.java`。

第三十三轮补充：`test_docread_path_security.py`、`test_docread_write_operations.py`、`test_docread_csv_pdf.py` 与 `test_docread_smoke.py` 保护 docread 路径安全与读写边界；`ContextTokenTrackerTest.java`、`ContextTokenTrackerAnchorTest.java`、`ReasoningContentExtractorTest.java` 与 `LlmPromptRequestSnapshotSupportTest.java` 保护 prompt 冻结与推理拆分；`MultiModalAgentToolTest.java` 与 `CuteConfigMultiModalAgentTest.java` 保护远端流式检索；`DataQuerySqlParserTest.java`、`SqlParserUtilsTest.java`、`SqlParserUtilsSubqueryFromTest.java`、`TextEmbeddingServiceNullTextTest.java` 与 `HttpTextEmbeddingAdapterTest.java` 保护 DataQuery 基础设施边界。

第三十四轮补充：工作区浏览工具由 `AbstractWorkspacePathToolTest.java`、`WorkspaceFileAccessToolTest.java`、`WorkspaceListDepthBoundaryTest.java`、`WorkspaceReadToolRelativePathTest.java`、`WorkspacePathsTest.java` 与 `WorkspaceRootLineageTest.java` 保护；活跃 Run 与后台任务由 `ActiveAgentRunRegistryTest.java`、`RunCancellationAbortTest.java`、`AgentRunInjectDegradeTest.java` 与 `SubAgentTreeQuotaTest.java` 保护；Run Timeline 由 `RunTimelineStreamServiceTest.java` 与 `RunTimelineQueryServiceTest.java` 保护；出站 URL 由 `OutboundUrlGuardTest.java` 与 `OutboundUrlGuardPinnedFetchTest.java` 保护；SSE 生命周期由 `SseEmitterAgentSessionStreamTest.java` 保护；工具入参由 `ToolArgsSecurityTest.java` 保护；评测来源与预算由 `test_benchmark_source.py` 与 `test_budget_policy.py` 保护。

第三十五轮补充：`MemoryContextFenceTest.java`、`MemoryContextFenceSanitizeTest.java` 与 `LtmExtractionApplierTest.java` 保护长期记忆围栏与抽取；`AgentImageGenerationControllerTest.java`、`WorkspaceImageGenerationServiceTest.java`、`ImageGenerationBatchPersistenceServiceImplTest.java` 与 `utils.test.ts` 保护工作台图片生成与历史；`ToolArtifactRegistryTest.java` 与 `ToolArtifactRegistryDedupeTest.java` 保护产物去重身份；`DesktopPreviewPanel.test.tsx` 保护桌面预览 URL 安全。

第三十六轮补充：会话跟随与活投影由 `AgentStreamProjectionCompletionTest.java`、`AgentSessionStreamHubTest.java`、`SessionEventClockTest.java` 与前端 hooks 保护；工具 observation 由 `ToolObservationFormatterTest.java`、`ToolObservationBudgetTest.java`、`ToolObservationSerializerTest.java`、`ToolLlmObservationRuntimeTest.java`、`ReactTruncatedToolCallTest.java` 与 `toolOutputLimit.ts` 保护；HITL 三条链路由三组 ResumeApplicationServiceTest 和前端 services 保护；延迟启动由 `AgentRunLaunchGateTest.java` 保护；密码策略由 `AuthApplicationServiceTest.java` 保护；Inbox payload 由 `SessionInboxInjectReliabilityTest.java` 与 `SessionInboxWakeAdapterTest.java` 保护；Message 字段保真由 `MessageCopyOfTest.java` 保护。

第三十七轮补充：Timeline Item 由 `LedgerTimelineProjectionWriterTest.java`、`TimelineItemKeyTest.java`、`TimelineFactTest.java`、`TimelineItemProjectionTest.java`、`TimelineFactAssemblerTest.java` 与 `TimelineItemProjectionContractTest.java` 保护；工具账本由 `ToolLedgerRecorderBlankIdTest.java`、`ToolCallJsonTest.java` 与 `ToolTimingTrackerResolveTest.java` 保护；终答解析由 `ReactFinalAnswerResolverTest.java` 保护；QQ Bot 由 `ChannelAppIdLockTest.java`、`QqBotConnectionManagerStopLockTest.java`、`QqBotCryptoTest.java`、`ChannelUserIdTest.java`、`ChannelSessionKeyTest.java` 与 `MarkdownToPlainTextTest.java` 保护；MRAG 由 `test_mrag_eval_runner.py`、`test_mrag_eval_trace.py`、`test_mrag_eval_models.py`、`test_vector_store_delete_contract.py`、`test_mrag_rerank.py` 与 `test_mrag_retry_utils.py` 保护；回放投影器由四组 projector tests 保护。

第三十八轮补充：Code Mode 堆水位熔断与冷却由 `GraalJsCodeModeExecutorTest.java` 中的 `tripsOnHeapWatermarkAndRejectsFollowUpExecutions` 与 `reportsHeapExhaustionAsMemoryLimit` 保护；官方 benchmark evaluator 与 task-server 由 `test_deepresearch_adapter.py`、`test_tau2_nl_assertions.py` 与 `test_benchmark_bird.py` 保护；Cute-BrowserStack 主仓边界继续由 `BrowserRelayBoundaryTest.java`、`BskHandshakeGatewayTest.java` 与 `BskFrameRelayTest.java` 保护。

第三十九轮补充：子 Agent 种子前向迁移以数据库升级演练为主；Agent 预览身份由 workspace/chat 前端测试覆盖；cute-tool 沙箱错误码由对应 Python 工具测试覆盖；GenUI 3D 预览由前端预览组件测试覆盖，具体测试集合以 `docs/reference/test-suite-map.md` 各功能行和 `scripts/check-docs.ps1` 的代码锚点检查为准。

第四十轮补充：`test_benchmark_skillsbench.py` 保护 Docker verifier 的 workspace 复制、reward.txt 与官方判定；`test_benchmark_spider2.py` 保护官方子集、只读 SQL、数据库 hash 与官方 comparator；`test_marble_runner.py` 保护许可证阻断、资产校验和 timeout report；`test_rag_adapter.py` 保护 citation recall、expected facts 与预算证据。

第四十一轮补充：没有新增独立测试地图条目；Catalog 写链路、DataQuery 初始化编排、渠道装配和 LLM 异常清洗均由各自功能域现有测试与文档检查脚本共同保护。

第四十二轮补充：子 Agent 会话树产物实时同步由 `WorkspaceFileEventPrinterTest.java`、`WorkspaceFileUiEventAdapterTest.java`、`AgentSessionStreamHubTest.java` 与 `ui/src/utils/chat/workspaceFileEvents.test.ts` 保护；常驻控制流 URL 由 `ui/src/services/agentRun.test.ts` 保护。

第四十三轮补充：`ui/src/utils/markdownArtifacts.test.ts` 与 `ui/src/components/ActionPanel/MarkdownFileRenderer.test.tsx` 保护 Markdown 预览的文档相对优先、工作区路径兜底与正文裸路径不改写。

第四十四轮补充：`cute-tool/tests/test_search_router.py` 保护 Python 搜索 `fallback`/`fanout` 的异常续试、空结果续试、超时隔离、URL/正文去重与正文抓取开关；`cute-tool/tests/test_deepsearch_engine_selection.py` 保护 DeepSearch 通过 `SearchRouter.fanout` 调用 provider 的参数绑定。

第四十五轮补充：`cute-tool/tests/test_search_registry.py` 保护 Python auto 顺序与 Java WebSearch 一致、Keyless 开关和 mode 别名；`cute-tool/tests/test_web_search_providers.py` 保护 Tavily/Firecrawl/AnySearch/LangSearch/Diffbot/Brave/Exa MCP/Parallel MCP/Grok/GPT 的请求与解析；`cute-tool/tests/test_web_search_api.py` 保护 `/web_search` 的 auto/显式 mode、域名冲突、空结果与全失败响应。

第四十四轮补充：`ui/src/lib/filePreview/kinds.test.ts`、`ui/src/utils/markdownArtifacts.test.ts`、`ui/src/components/ActionPanel/MarkdownRenderer.test.tsx` 与 `ui/src/components/ActionPanel/MarkdownMedia.test.tsx` 保护 Markdown 与独立预览共用扩展名、图片语法的媒体分流、非图片降级文件卡、未知扩展名不误降级和播放失败提示；`cute-tool/tests/test_file_manage_api.py` 保护 HTML 子资源根目录精确优先、唯一后缀回退、歧义 404、精确命中不回退与路径穿越边界；`cute-tool/tests/test_file_info_suffix_query.py` 用临时 SQLite 保护 `request_id` 隔离与 `LIKE` 通配符转义。

第四十六轮补充：`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/agent/ReactEmptyCompletionTest.java` 保护空补全重试、连续空响应显式失败、无工具空终答失败和恢复调用上限；`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/EvalBenchmarkBudgetTest.java` 保护无 `answerContract` 时空终答也必须进入恢复；`cute-tool/tests/test_workspace_mirror.py` 保护 baseline 上传可见性与远端空快照失败关闭；`evals/agent/tests/test_workbuddybench_docker_runner.py` 保护 verifier 删除证明与二进制补丁生成。

第四十七轮补充：`Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionTruthfulnessTest.java` 增加 WebSearch 命中内容含 403 不误判、顶层 403 仍失败、失败摘要保留 stderr 与 `/tmp` 持久化提示；`DeepSearchToolSchemaTest.java` 保护 `reportFileName` 可选默认契约；`cute-tool/tests/test_sandbox_routes.py` 保护 `/bash` 未归类异常返回 `BASH_SANDBOX_FAILED`；`cute-tool/tests/test_bash_sandbox.py` 保护 reconcile 上传计入 `workspaceSync.uploaded`。

第四十八轮补充：`GetDataToolTest.java` 保护 `get_data` 阶段帧、跨线程 `toolCallId`、200 行预览截断与模型 observation 不含行数据；`Nl2SqlQueryServiceTest.java` 保护 `nl2sql_think` 累计思考和 `execute_sql` 回调；`ToolObservationFormatterTest.java` 保护 `get_data` 只输出紧凑 CSV 元数据；`ui/src/components/ActionPanel/dataQueryModel.test.ts` 保护运行中、成功、失败、完成态和截断映射；`ui/src/components/ChatView/streamState.test.ts` 与 `workspaceTabSentinel.test.ts` 保护 `get_data` 工作区注意力、关闭后不重复弹回，以及有 CSV 时仍打开问数任务 tab。

| 测试 | 保护对象 | 主文档 |
|---|---|---|
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/DeferredToolCatalogTest.java` | 延迟工具目录搜索与过滤 | `docs/reference/deferred-tool-discovery-contract.md` |
| `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/ToolSearchBridgeTest.java` | ToolSearch / ToolDescribe / ToolCall 桥 | `docs/reference/deferred-tool-discovery-contract.md` |
| `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/CliArtifactCaptureCoordinatorTest.java` | CLI capture root 与锁 | `docs/reference/cli-artifact-capture-contract.md` |
| `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/CliArtifactMaterializerTest.java` | CLI 文件产物物化 | `docs/reference/cli-artifact-capture-contract.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/cursor/KeysetCursorCodecTest.java` | keyset cursor 安全框架 | `docs/reference/history-pagination-cursor-contract.md` |
| `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ConversationSessionPreferencesTest.java` | 会话偏好 COALESCE 语义 | `docs/reference/session-preferences-contract.md` |
| `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/file/WorkspaceArchiveApplicationServiceTest.java` | 工作区 zip 安全边界 | `docs/reference/workspace-archive-api.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/ExecutionLedgerQueryServiceBatchStatusTest.java` | 会话树批量状态查询 | `docs/reference/session-tree-status-contract.md` |
| `ui/src/utils/chat/sessionTrace.test.ts` | 可展示轨迹判断与去重计数 | `docs/architecture/session-trace-merge-contract.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/WorkspaceFileEventPrinterTest.java` | 子 Agent 文件事件发布到根会话、透传回退标记、非文件事件隔离 | `docs/architecture/workspace-and-artifacts.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentObservationBuilderTest.java` | 创建前拒绝不暴露候选身份，真实结果携带 agentCreated/resumable | `docs/architecture/runtime/subagent-spawn.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/tool/ToolCollectionWhitelistTest.java` | 未知工具结构化失败与受限上下文白名单 | `docs/reference/tools-and-subagents.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolObservationFormatterTest.java` | 仅对真实可续跑 Agent 生成 SendMessage 提示 | `docs/reference/tools-and-subagents.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentChildSessionPersistenceTest.java` | 子会话落库失败不升级为已创建身份 | `docs/architecture/runtime/subagent-spawn.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/tasklist/SubAgentTreeQuotaTest.java` | 树配额拒绝与终态释放 | `docs/architecture/run-registry-and-background-task-lifecycle-contract.md` |
| `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/stream/WorkspaceFileUiEventAdapterTest.java` | `workspace_file` 根会话控制帧字段与空值忽略 | `docs/reference/event-catalog.md` |
| `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentSessionStreamHubTest.java` | 常驻控制流在空闲与 run 终态后保持连接 | `docs/architecture/run-timeline-stream-contract.md` |
| `Cute-agent-app/src/test/java/org/wwz/ai/test/trigger/AgentStreamContractTest.java` | Case 帧到 HTTP 响应的 wire 字段保真，含 `contentMode` 不丢失 | `docs/architecture/timeline-render-contract.md` |
| `ui/src/utils/timeline/mergeTimelineItems.test.ts` | 历史与实时 timeline 幂等合并，live 累计视图不重复拼接正文 | `docs/architecture/session-trace-merge-contract.md` |
| `ui/src/utils/timeline/timelineStore.test.ts` | `contentMode` 正文合并、committed 快照替换、重连快照不截短正文与终态防回退 | `docs/architecture/timeline-render-contract.md` |
| `cute-tool/tests/test_web_fetcher.py` | WebFetch 下载、chunked 读取、JSON、HTML Reader 回退、内容、重定向与体积错误码 | `docs/reference/webfetch-error-taxonomy.md` |
| `cute-tool/tests/test_web_fetch_api.py` | WebFetch API 结构化错误响应 | `docs/reference/webfetch-error-taxonomy.md` |
| `cute-tool/tests/test_document_url_router.py` | WebFetch PDF/Office/CSV URL 后缀、路径段、查询参数路由与 provider 类型提示 | `docs/reference/webfetch-cache-and-circuit-breaker.md` |
| `cute-tool/tests/test_document_providers.py` | Exa/Tavily/Diffbot/Firecrawl/Jina 文档 provider 响应解析与未配置错误 | `docs/reference/webfetch-error-taxonomy.md` |
| `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/FeaturedConversationPublicQueryApplicationServiceTest.java` | 精选会话 replay 越权边界 | `docs/reference/featured-conversation-publication-contract.md` |
| `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentBrowserSessionServiceTest.java` | Kernel 浏览器会话隔离与凭证脱敏 | `docs/reference/agent-browser-session-contract.md` |
| `ui/src/lib/turnGroups.test.ts` | Turn 分组、续跑合并、空结论不覆盖上一轮终答与 pending replay | `docs/architecture/turn-grouping-and-navigation-contract.md` |
| `ui/src/utils/chat/agentPreviewIdentity.test.ts` | 来源会话优先、快照兜底、禁止跨候选拼身份 | `docs/reference/agent-preview-identity-snapshot-contract.md` |
| `ui/src/utils/chat/agentPreviewState.test.ts` | 子 Agent 预览五态与派发被拒判定 | `docs/reference/agent-preview-identity-snapshot-contract.md` |
| `ui/src/utils/chat/subAgentLifecycle.test.ts` | `subagent_end` 终态锁与迟到 progress 丢弃 | `docs/architecture/session-preview-contract.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipelineSubAgentIdentityTest.java` | Agent observation → 终态 outcome 身份提升 | `docs/reference/database-schema.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionTruthfulnessTest.java` | WebSearch 顶层失败边界、失败摘要与 `/tmp` 提示 | `docs/architecture/tool-execution-truthfulness-contract.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/workspace/SessionFileContextFormatterTest.java`、`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/agent/BaseAgentTurnFileContextTest.java`、`LlmRequestAssemblerFileContextTest.java`、`FileContextProjectionTest.java`、`Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceSessionFileMaterializerTest.java` | 上传附件逐文件物化状态、模型可见清单格式与注入顺序、`file_context` working memory 分类 | `docs/architecture/workspace-and-artifacts.md`、`docs/architecture/runtime/README.md` |
| `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/common/DeepSearchToolSchemaTest.java` | `deep_search.reportFileName` 可选默认契约 | `docs/architecture/deep-research.md` |
| `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/canvas/CanvasPublishToolTest.java` | Canvas 发布 URL、结构化输出与路径边界 | `docs/reference/canvas-publish-contract.md` |
| `ui/src/lib/openui/repairIntent.test.ts` | OpenUI SEARCH/REPLACE 块执行约束 | `docs/reference/openui-intent-repair-contract.md` |
| `ui/src/components/openui/openUiDisplay.test.ts` | OpenUI 流式渐进渲染、最终安全帧保留与修复后切换 | `docs/architecture/openui-protocol.md`、`docs/reference/openui-intent-repair-contract.md` |
| `ui/src/components/openui/OpenUiMarkdown.test.tsx` | OpenUI 流式半截程序不退回准备界面，最终坏程序才显示占位 | `docs/architecture/openui-protocol.md` |
| `ui/src/components/GeneralInput/useComposerModelCatalog.test.ts` | Composer 模型选择回退与思考能力推断 | `docs/reference/composer-model-selection-contract.md` |
| `cute-tool/tests/test_script_runner.py` | Skill 脚本隔离执行与产物上传 | `docs/reference/skill-script-runtime-contract.md` |
| `cute-tool/tests/test_docgen_template_security.py` | DocGen 模板与远程资源安全 | `docs/reference/docgen-rendering-and-template-contract.md` |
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
  - `ui/src/components/ChatView/streamState.test.ts`
  - `evals/agent/tests/test_gate.py`
- 当前测试规模只作为方向性索引，不作为精确基线；测试文件会随工作区变化。需要精确数量时按当前工作区重新统计。
- 保护测试约定见 `docs/reference/testing-contract.md`。

## Java 测试地图

| 功能域 | 测试目录/代表测试 | 保护重点 |
|---|---|---|
| 主 Agent / ReAct | `test/domain/`、`ReactTruncatedToolCallTest.java` | 循环、截断、工具调用 |
| Ledger / Replay | `ExecutionLedgerQueryServiceTest.java`、`ReplayProjectorTest.java`、`AbstractToolInvocationProjectorMissingLinkTest.java`、`AgentExecutionRecorderSubAgentIdentityTest.java` | 事件完整性、账本一致性、子 Agent 身份回放与派发身份绑定 |
| 时间线 | `TimelineItemMapperIntegrationTest.java`、`ConversationTraceTest.java` | 投影稳定、字段一致 |
| 工作记忆 | `WorkingMemoryCompactorTest.java`、`SessionContextCompactionOutcomeTest.java` | 压缩、工具对保护 |
| 子 Agent | `test/domain/subagent/`、`test/application/agent/run/` | session、inbox、树配额、后台唤醒 |
| 工具系统 | `AgentToolCollectionFactoryTest.java`、`ToolObservation*Test.java` | 工具可见性、输出预算 |
| MCP | `infrastructure/mcp/`、`test/domain/mcp/` | 注册、冷却、progress、能力快照 |
| Code Mode | `GraalJsCodeModeExecutorTest.java`、`CodeModeWorkspaceCapabilityTest.java` | workspace 边界、请求校验 |
| 数据查询/RAG | `test/domain/dataagent/`、`domain/rag/`、`infrastructure/dataquery/`、`GetDataToolTest.java` | SQL guard、NL2SQL、Qdrant、ES、JDBC、get_data 阶段流与预览 |
| 浏览器/BSK | `trigger/http/browser/bsk/`、`BrowserRelayBoundaryTest.java` | handshake、queue、relay、ownership |
| 认证安全 | `AuthenticationFilterTest.java`、`OutboundUrlGuardTest.java` | token、owner、SSRF |
| Task Review | `TaskReviewApplicationServiceTest.java`、`TaskReviewTraceSanitizerTest.java` | 导出、脱敏、报告 |

## 前端测试地图

| 功能域 | 代表测试 | 保护重点 |
|---|---|---|
| 路由 | `router/routes.test.ts` | 路由与懒加载 |
| 流式状态 | `components/ChatView/streamState.test.ts` | loading、工作区、HITL、注意力 |
| 聊天投影 | `utils/chat.test.ts` | 工具卡、子 Agent、deep search、replan、跨实时/回放的助手正文身份去重 |
| 历史回放 | `utils/conversationHistory.test.ts` | summary、replay、RUNNING 保护、`runKind` 保留 |
| 会话时间线 | `hooks/useSessionTimeline.pages.test.ts`、`sessionTimelineCache.test.ts` | 分页、缓存、replay pending、RUNNING 不抢跑、终态补回放 |
| 子会话投影 | `utils/chat/sessionTimelineChat.test.ts`、`utils/chat/sessionTrace.test.ts` | 父链剥离、子项递归计数、Agent 身份卡 |
| 服务层 | `services/agentRun.test.ts`、`agentConversation.test.ts` | 提交、stream URL、鉴权刷新 |
| Task Review | `components/TaskReview/*.test.tsx` | 报告渲染 |
| 工作区页面 | `WorkspaceMRag`、`WorkspaceImageGeneration` 测试 | 页面状态与工具调用 |
| 工作区产物解析 | `components/ActionView/workspaceFiles.test.ts` | 路径映射、目录命中不刷新、未命中先等权威刷新 |
| 文件事件实时合并 | `utils/chat/workspaceFileEvents.test.ts` | 根会话总线帧解析、workspaceOnly、按路径幂等 upsert |
| 问数工作区 | `components/ActionPanel/dataQueryModel.test.ts`、`components/ChatView/workspaceTabSentinel.test.ts` | 阶段条、图表预览、失败/截断、CSV 产物仍走任务 tab |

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
- `ui/src/pages/Home/homeState.test.ts` 保护空草稿识别与最近会话过滤。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/rag/capability/DataAgentCapabilityRegistryTest.java` 保护 AVAILABLE / DEGRADED / DISABLED 状态迁移、失败分类与退避上界。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/rag/capability/DataAgentCapabilityRecoveryServiceTest.java` 保护瞬时失败重试、永久失败关闭、恢复与重复上报抑制。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/dataagent/DataAgentCapabilityHealthIndicatorTest.java` 保护 Actuator 能力状态输出。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/application/auth/AuthValidationTest.java` 保护注册/登录 Bean Validation 边界。

第五十五轮补充（上传附件模型可见清单）：

- `SessionFileContextFormatterTest.java` 保护清单头部、READY / 失败行、XML 转义、文件名截断与 20 文件上限。
- `BaseAgentTurnFileContextTest.java` 与 `LlmRequestAssemblerFileContextTest.java` 保护清单位于用户 query 之前且按 USER 消息出站。
- `FileContextProjectionTest.java`、`BackgroundTaskNotificationTest.java` 与 `MessageCopyOfTest.java` 保护 `file_context` / `background_notification` 分类和字段保真。
- `WorkspaceSessionFileMaterializerTest.java` 保护逐文件成功、无 URL、下载失败、空内容、超限、非法路径、重复路径、写入失败与工作区不可用状态。

第五十六轮补充（多 Agent 停止与取消展示）：

- `ui/src/components/Dialogue/tools/toolTaskAdapter.test.ts` 保护 `cancelled` /
  `canceled` / `stopped` / `aborted` / `suspended` 投影为 `suspended`，
  `timeout` / `lost` 才是 `error`。
- `ui/src/utils/chat/timelineFrameProjection.test.ts` 保护 canonical
  `itemStatus=CANCELLED` 的 `tool_result` 收口为取消终态，工具行显示“已停止”。
- `ui/src/components/ChatView/useConversationStream.test.ts` 保护停止后账本回放
  水合主卡、Agent 卡、名册与子 Agent 详情，不再由流传输层猜 `SUCCESS`。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/cancel/RunCancellerTest.java`、
  `DefaultRunSettlementServiceTest.java`、
  `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/run/AgentRunStopApplicationServiceTest.java`
  与 `Cute-agent-app/src/test/java/org/wwz/ai/config/RunSettlementWatchdogTest.java`
  保护根停止级联、树级结算、失败兜底与看门狗补结算。

- 单测：`docs/guides/how-to/run-a-single-test.md`
- 文档检查：`scripts/check-docs.ps1`、`scripts/check-docs-extended.ps1`
- 评测启动：`scripts/start-eval.ps1`

## 修改检查清单

- 新增功能域是否有保护测试？
- 新增测试是否属于已有地图？
- 是否把禁用测试误当保护网？
- 是否同步更新 `testing-contract.md` 中列出的不变量？
