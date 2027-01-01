package org.wwz.ai.domain.agent.runtime;

import lombok.Builder;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.wwz.ai.domain.agent.adapter.port.BackgroundTaskUiSettlementPort;
import org.wwz.ai.domain.agent.adapter.port.BackgroundTaskWakePort;
import org.wwz.ai.domain.agent.adapter.port.BrowserRelayPort;
import org.wwz.ai.domain.agent.adapter.port.BrowserBskConnectionPort;
import org.wwz.ai.domain.agent.adapter.port.AgentBrowserSessionPort;
import org.wwz.ai.domain.agent.adapter.port.cli.CliExecutionPort;
import org.wwz.ai.domain.agent.adapter.port.FileArtifactPort;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.adapter.port.SessionStatePort;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.adapter.port.RemoteStreamPort;
import org.wwz.ai.domain.agent.adapter.port.SubAgentSessionPort;
import org.wwz.ai.domain.agent.adapter.port.SubAgentSessionStreamPort;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.budget.RunBudgetSettings;
import org.wwz.ai.domain.agent.runtime.cancel.ActiveAgentRunRegistry;
import org.wwz.ai.domain.agent.runtime.cancel.RunCanceller;
import org.wwz.ai.domain.agent.ledger.ISubagentLedgerRepository;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPort;
import org.wwz.ai.domain.agent.runtime.planmode.PlanArtifactStore;
import org.wwz.ai.domain.agent.rag.DataAgentQueryService;
import org.wwz.ai.domain.agent.rag.port.IChatModelMetadataRepository;
import org.wwz.ai.domain.agent.rag.port.IChatModelRelationRepository;
import org.wwz.ai.domain.agent.rag.port.IChatMetricRepository;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRegistry;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRunner;
import org.wwz.ai.domain.agent.runtime.tool.codemode.CodeModeExecutorPort;
import org.wwz.ai.domain.agent.runtime.tool.mcp.port.McpToolExecutor;
import org.wwz.ai.domain.agent.runtime.tasklist.TasklistPersistencePort;
import org.wwz.ai.domain.agent.memory.SessionContextCompactionService;
import org.wwz.ai.domain.agent.memory.SessionContextChainService;
import org.wwz.ai.domain.agent.memory.ltm.BackgroundReviewService;
import org.wwz.ai.domain.agent.memory.file.MemoryIndexPort;
import org.wwz.ai.domain.agent.memory.ltm.LtmManager;
import org.wwz.ai.domain.agent.memory.ltm.MemoryFlushService;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.image.service.IImageGenerationExecutionKernel;
import org.wwz.ai.types.agent.config.CodeModeProperties;
import org.wwz.ai.types.agent.config.HostCliProperties;
import org.wwz.ai.types.agent.config.ImageGenerationProperties;
import org.wwz.ai.types.agent.config.OpenCliProperties;
import org.wwz.ai.types.agent.config.WebFetchProperties;
import org.wwz.ai.types.agent.config.WebSearchProperties;
import org.springframework.scheduling.TaskScheduler;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executor;

/**
 * Cute 运行时依赖包。
 * domain 侧只依赖这个 typed bundle，不再直接触碰 Spring 容器全局入口。
 */
@Slf4j
@Value
@Builder(toBuilder = true)
public class CuteRuntimeDependencies {

    CuteConfig cuteConfig;

    Environment environment;

    /** run 级预算装配参数；null 表示未配置，按不挂载预算处理。 */
    RunBudgetSettings runBudgetSettings;

    CuteLlmDependencies llmDependencies;

    McpToolExecutor mcpToolExecutor;

    IImageGenerationExecutionKernel imageGenerationExecutionKernel;

    RemoteHttpPort remoteHttpPort;

    RemoteStreamPort remoteStreamPort;

    FileArtifactPort fileArtifactPort;

    /** 可选：Home 文件服务（阶段3写路径/CLI桥/技能/状态） */
    HomeFileClient homeFileClient;

    /** 可选：会话状态迁库端口（阶段3，5.11） */
    SessionStatePort sessionStatePort;

    /** 可选：runtime_resources 端口（阶段3生成物登记 ready） */
    org.wwz.ai.domain.agent.adapter.port.FileRecordPort fileRecordPort;

    /** 可选：用户本机浏览器遥控 */
    BrowserRelayPort browserRelayPort;

    /** 可选：bsk 后端的浏览器在线状态（021） */
    BrowserBskConnectionPort browserBskConnectionPort;

    /** 可选：本机进程 CLI（opencli / host_cli） */
    CliExecutionPort cliExecutionPort;

    /** 可选：每用户 Agent 浏览器 session */
    AgentBrowserSessionPort agentBrowserSessionPort;

    OpenCliProperties openCliProperties;

    HostCliProperties hostCliProperties;

    CodeModeProperties codeModeProperties;

    /** WebSearch provider 配置；从 CuteConfig 拆出，只被 WebSearchTool 消费。 */
    WebSearchProperties webSearchProperties;

    /** WebFetch 配置；从 CuteConfig 拆出，只被 WebFetchTool 消费。 */
    WebFetchProperties webFetchProperties;

    /** 图片生成上游；从 CuteConfig 拆出，只被 CuteImageGenerationGateway 消费。 */
    ImageGenerationProperties imageGenerationProperties;

    /** 可选：Code Mode（GraalJS 同 JVM JS 执行器，实现在 infrastructure） */
    CodeModeExecutorPort codeModeExecutorPort;

    //预留给之后并发调用llm
    Executor llmExecutor;

    Executor taskExecutor;

    Executor toolExecutor;

    TaskScheduler heartbeatScheduler;

    /**
     * 工具批 allOf 超时秒数；null 时按默认 600 处理，≤0 表示不超时（仅测试夹具）。
     */
    Long toolBatchTimeoutSeconds;

    /** 可选：跨轮/中途上下文链压缩 */
    SessionContextCompactionService sessionContextCompactionService;

    /** 可选：上下文链增量投影（每个 step 追加一次） */
    SessionContextChainService sessionContextChainService;

    /** 上下文链增量投影开关；关闭后回退为 run 结束时一次性快照。 */
    @Builder.Default
    boolean incrementalContextChainEnabled = true;

    /** 可选：统一停止入口（用户 stop / TaskStop 共用） */
    RunCanceller runCanceller;

    /** 可选：长期记忆编排（策展 + 深度 Provider） */
    LtmManager ltmManager;

    /** 可选：长期记忆文件层 + 索引端口（spec 034 第 4 批） */
    MemoryIndexPort memoryIndexPort;

    /** 可选：进程内数据查询（run_sql 工具直连，不走 HTTP） */
    DataAgentQueryService dataAgentQueryService;

    /** 可选：问数模型目录（list_data_sources 工具直连） */
    IChatModelMetadataRepository chatModelMetadataRepository;

    /** 可选：问数模型关系（joinHints 与 run_sql JOIN 白名单） */
    IChatModelRelationRepository chatModelRelationRepository;

    /** 可选：业务指标字典（get_model_schema 指标段与 run_sql 占位符展开） */
    IChatMetricRepository chatMetricRepository;

    /** LTM flush-min-turns（0=关闭） */
    Integer ltmFlushMinTurns;

    MemoryFlushService memoryFlushService;

    BackgroundReviewService backgroundReviewService;

    /** 可选：会话 Todo / 后台任务持久化 */
    TasklistPersistencePort tasklistPersistencePort;

    /** 可选：会话级用户输入 / 后台通知统一投递队列 */
    SessionInboxPort sessionInboxPort;

    /**
     * 可选：子智能体隐藏会话身份落库端口。
     * 缺失时子 Agent 退化为不落子会话（仅日志告警），不阻断运行。
     */
    SubAgentSessionPort subAgentSessionPort;

    /**
     * 可选：子会话独立流端口（Phase 3 SSE 隔离）。
     * 仅在 {@code subagent-isolated-session} 开关为 true 时使用；缺失时回退透传父流。
     */
    SubAgentSessionStreamPort subAgentSessionStreamPort;

    /**
     * 可选：子 Agent 执行器。AgentDispatchTool / SendMessageTool 从这里取，
     * 从而无需在工具实例上持有构造依赖。
     */
    SubAgentRunner subAgentRunner;

    /** 可选：可配置子 Agent 定义表，与 {@link #subAgentRunner} 同源装配。 */
    SubAgentRegistry subAgentRegistry;

    /** 可选：活跃后台 run 登记表，SendMessage 恢复执行时按 run 取消。 */
    ActiveAgentRunRegistry activeAgentRunRegistry;

    /** 可选：plan mode 产物存储，Enter/ExitPlanModeTool 解析 .cute/plan.md 路径用。 */
    PlanArtifactStore planArtifactStore;

    /** 可选：后台子 Agent 完成后的三态判活与自动续跑（实现在 case）。 */
    BackgroundTaskWakePort backgroundTaskWakePort;

    /** 后台任务终态的父工具卡实时更新（实现在 case）。 */
    BackgroundTaskUiSettlementPort backgroundTaskUiSettlementPort;

    /** 可选：子 Agent 账本（唤醒轮次/guidance 合并/整树取消/报告）。 */
    ISubagentLedgerRepository subagentLedgerRepository;

    public ISubagentLedgerRepository getOptionalSubagentLedgerRepository() {
        return subagentLedgerRepository;
    }

    public SubAgentRunner getOptionalSubAgentRunner() {
        return subAgentRunner;
    }

    public SubAgentRegistry getOptionalSubAgentRegistry() {
        return subAgentRegistry;
    }

    public ActiveAgentRunRegistry getOptionalActiveAgentRunRegistry() {
        return activeAgentRunRegistry;
    }

    public PlanArtifactStore getOptionalPlanArtifactStore() {
        return planArtifactStore;
    }

    public SessionStatePort getOptionalSessionStatePort() {
        return sessionStatePort;
    }

    public HomeFileClient getOptionalHomeFileClient() {
        return homeFileClient;
    }

    public org.wwz.ai.domain.agent.adapter.port.FileRecordPort getOptionalFileRecordPort() {
        return fileRecordPort;
    }

    /**
     * 签发绑定 owner+homePath 的 preview 票据：数据里携带的
     * previewUrl 必须带票（img/iframe 不带 Authorization，
     * content 入口无票一律 401）。密钥与 HomeFileTransfer 同源：
     * cute.tool.shared-secret，回退 cute.events.internal-secret。
     */
    public String previewTicket(String ownerId, String homePath) {
        String secret = environment == null ? null
                : environment.getProperty("cute.tool.shared-secret");
        if (secret == null || secret.isBlank()) {
            secret = environment == null ? null
                    : environment.getProperty("cute.events.internal-secret");
        }
        Map<String, Object> claims = new java.util.LinkedHashMap<>();
        claims.put("kind", "preview");
        claims.put("ownerId", ownerId);
        claims.put("homePath", homePath);
        return org.wwz.ai.domain.agent.adapter.port.HomeTransferTicket
                .mint(claims, secret);
    }

    public BackgroundTaskWakePort getOptionalBackgroundTaskWakePort() {
        return backgroundTaskWakePort;
    }

    public BackgroundTaskUiSettlementPort getOptionalBackgroundTaskUiSettlementPort() {
        return backgroundTaskUiSettlementPort;
    }

    public SessionInboxPort getOptionalSessionInboxPort() {
        return sessionInboxPort;
    }

    public CuteConfig requireCuteConfig() {
        return Objects.requireNonNull(cuteConfig, "CuteConfig must not be null");
    }

    public Environment requireEnvironment() {
        return Objects.requireNonNull(environment, "Environment must not be null");
    }

    public CuteLlmDependencies requireLlmDependencies() {
        return Objects.requireNonNull(llmDependencies, "CuteLlmDependencies must not be null");
    }

    public McpToolExecutor getOptionalMcpToolExecutor() {
        return mcpToolExecutor;
    }

    public IImageGenerationExecutionKernel requireImageGenerationExecutionKernel() {
        return Objects.requireNonNull(imageGenerationExecutionKernel, "IImageGenerationExecutionKernel must not be null");
    }

    public RemoteHttpPort requireRemoteHttpPort() {
        return Objects.requireNonNull(remoteHttpPort, "RemoteHttpPort must not be null");
    }

    public RemoteStreamPort requireRemoteStreamPort() {
        return Objects.requireNonNull(remoteStreamPort, "RemoteStreamPort must not be null");
    }

    public FileArtifactPort requireFileArtifactPort() {
        return Objects.requireNonNull(fileArtifactPort, "FileArtifactPort must not be null");
    }

    public BrowserRelayPort getOptionalBrowserRelayPort() {
        return browserRelayPort;
    }

    public BrowserBskConnectionPort getOptionalBrowserBskConnectionPort() {
        return browserBskConnectionPort;
    }

    public CliExecutionPort getOptionalCliExecutionPort() {
        return cliExecutionPort;
    }

    public AgentBrowserSessionPort getOptionalAgentBrowserSessionPort() {
        return agentBrowserSessionPort;
    }

    public CodeModeProperties getOptionalCodeModeProperties() {
        return codeModeProperties;
    }

    /**
     * WebSearch provider 配置。从 CuteConfig 拆出后唯一入口；
     * 缺席（老装配）时由 WebSearchTool 自己回落到 CuteConfig 的兼容 getter。
     */
    public WebSearchProperties getOptionalWebSearchProperties() {
        return webSearchProperties;
    }

    public WebFetchProperties getOptionalWebFetchProperties() {
        return webFetchProperties;
    }

    public ImageGenerationProperties getOptionalImageGenerationProperties() {
        return imageGenerationProperties;
    }

    public CodeModeExecutorPort getOptionalCodeModeExecutorPort() {
        return codeModeExecutorPort;
    }

    public Executor requireLlmExecutor() {
        return Objects.requireNonNull(llmExecutor, "llmExecutor must not be null");
    }

    public Executor requireToolExecutor() {
        return Objects.requireNonNull(toolExecutor, "toolExecutor must not be null");
    }

    public Executor requireTaskExecutor() {
        return Objects.requireNonNull(taskExecutor, "taskExecutor must not be null");
    }

    public TaskScheduler requireHeartbeatScheduler() {
        return Objects.requireNonNull(heartbeatScheduler, "heartbeatScheduler must not be null");
    }

    /**
     * @return 工具批超时秒数；未配置时默认 600。
     */
    public long resolveToolBatchTimeoutSeconds() {
        if (toolBatchTimeoutSeconds == null) {
            return 600L;
        }
        return toolBatchTimeoutSeconds;
    }

    public SessionContextCompactionService getOptionalSessionContextCompactionService() {
        return sessionContextCompactionService;
    }

    public SessionContextChainService getOptionalSessionContextChainService() {
        return sessionContextChainService;
    }

    public RunCanceller getOptionalRunCanceller() {
        return runCanceller;
    }

    public LtmManager getOptionalLtmManager() {
        return ltmManager;
    }

    public MemoryIndexPort getOptionalMemoryIndexPort() {
        return memoryIndexPort;
    }

    public DataAgentQueryService getOptionalDataAgentQueryService() {
        return dataAgentQueryService;
    }

    public int resolveLtmFlushMinTurns() {
        return ltmFlushMinTurns == null ? 6 : ltmFlushMinTurns;
    }

    public MemoryFlushService getOptionalMemoryFlushService() {
        return memoryFlushService;
    }

    public BackgroundReviewService getOptionalBackgroundReviewService() {
        return backgroundReviewService;
    }

    public TasklistPersistencePort getOptionalTasklistPersistencePort() {
        return tasklistPersistencePort;
    }

    public SubAgentSessionPort getOptionalSubAgentSessionPort() {
        return subAgentSessionPort;
    }

    public SubAgentSessionStreamPort getOptionalSubAgentSessionStreamPort() {
        return subAgentSessionStreamPort;
    }

    /**
     * 子会话独立流是否开启（BREAKING，默认 false）。
     */
    public boolean isSubAgentIsolatedSessionEnabled() {
        return cuteConfig != null && cuteConfig.isSubagentIsolatedSession();
    }

    /**
     * 统一解析 LLM 配置。
     * <ol>
     *   <li>DB 管理台（{@link org.wwz.ai.domain.agent.runtime.llm.LlmModelCatalog}）— 热更新、免重启</li>
     *   <li>CuteConfig.llmSettings（yml）</li>
     *   <li>Environment llm.default.*</li>
     * </ol>
     */
    public LLMSettings resolveLlmSettings(String modelName) {
        String normalizedModelName = modelName == null ? "" : modelName.trim();

        if (llmDependencies != null && llmDependencies.getModelCatalog() != null) {
            var fromDb = llmDependencies.getModelCatalog().resolve(normalizedModelName);
            if (fromDb.isPresent()) {
                return enrichSamplingFromYml(fromDb.get(), normalizedModelName);
            }
        }

        CuteConfig config = requireCuteConfig();
        if (config.getLlmSettingsMap() != null && !normalizedModelName.isBlank()) {
            LLMSettings settings = config.getLlmSettingsMap().get(normalizedModelName);
            if (settings != null) {
                // yml 中的实例是全局共享配置；调用方会就地改写 reasoningEffort 等字段，必须返回副本。
                return copyLlmSettings(settings);
            }
        }

        LLMSettings defaultConfig = buildDefaultLlmSettings();
        if (!normalizedModelName.isBlank()) {
            defaultConfig.setModel(normalizedModelName);
        }
        return defaultConfig;
    }

    private LLMSettings copyLlmSettings(LLMSettings source) {
        return LLMSettings.builder()
                .model(source.getModel())
                .maxTokens(source.getMaxTokens())
                .temperature(source.getTemperature())
                .apiType(source.getApiType())
                .apiKey(source.getApiKey())
                .apiVersion(source.getApiVersion())
                .baseUrl(source.getBaseUrl())
                .interfaceUrl(source.getInterfaceUrl())
                .apiMode(source.getApiMode())
                .responsesPath(source.getResponsesPath())
                .functionCallType(source.getFunctionCallType())
                .maxInputTokens(source.getMaxInputTokens())
                .reasoningEffort(source.getReasoningEffort())
                .extParams(source.getExtParams() == null ? null : new HashMap<>(source.getExtParams()))
                .supportsImage(source.isSupportsImage())
                .build();
    }

    /**
     * DB 提供连接信息和模型上下文窗口；采样参数优先叠 yml 同名条目，否则用 llm.default。
     */
    private LLMSettings enrichSamplingFromYml(LLMSettings db, String modelRef) {
        LLMSettings yml = null;
        CuteConfig config = cuteConfig;
        if (config != null && config.getLlmSettingsMap() != null) {
            if (db.getModel() != null && !db.getModel().isBlank()) {
                yml = config.getLlmSettingsMap().get(db.getModel());
            }
            if (yml == null && modelRef != null && !modelRef.isBlank()) {
                yml = config.getLlmSettingsMap().get(modelRef);
            }
        }
        LLMSettings defaults = buildDefaultLlmSettings();
        LLMSettings sample = yml != null ? yml : defaults;
        String functionCallType = sample.getFunctionCallType();
        if (functionCallType == null || functionCallType.isBlank()) {
            functionCallType = defaults.getFunctionCallType();
        }
        return LLMSettings.builder()
                .model(db.getModel())
                .baseUrl(db.getBaseUrl())
                .apiKey(db.getApiKey())
                .interfaceUrl(db.getInterfaceUrl())
                .apiMode(db.getApiMode())
                .responsesPath(db.getResponsesPath())
                .maxTokens(sample.getMaxTokens() > 0 ? sample.getMaxTokens() : defaults.getMaxTokens())
                .temperature(sample.getTemperature())
                // context_window 是模型管理台的运行时真相源，不能被 yml/default 覆盖。
                .maxInputTokens(db.getMaxInputTokens() > 0
                        ? db.getMaxInputTokens()
                        : sample.getMaxInputTokens() > 0
                        ? sample.getMaxInputTokens()
                        : defaults.getMaxInputTokens())
                .functionCallType(functionCallType)
                .reasoningEffort(sample.getReasoningEffort())
                .apiType(sample.getApiType())
                .apiVersion(sample.getApiVersion())
                .extParams(sample.getExtParams() != null ? sample.getExtParams() : new HashMap<>())
                .supportsImage(db.isSupportsImage())
                .build();
    }

    private LLMSettings buildDefaultLlmSettings() {
        Environment env = requireEnvironment();
        return LLMSettings.builder()
                .model(env.getProperty("llm.default.model", "gpt-4o-0806"))
                .maxTokens(parseInt(env.getProperty("llm.default.max_tokens"), 100000))
                .temperature(parseDouble(env.getProperty("llm.default.temperature"), 0.0))
                .baseUrl(env.getProperty("llm.default.base_url", ""))
                .interfaceUrl(env.getProperty("llm.default.interface_url", "/v1/chat/completions"))
                .apiMode(env.getProperty("llm.default.api_mode", "responses"))
                .responsesPath(env.getProperty("llm.default.responses_path", "/responses"))
                .functionCallType(env.getProperty("llm.default.function_call_type", "function_call"))
                .apiKey(env.getProperty("llm.default.apikey", ""))
                .maxInputTokens(parseInt(env.getProperty("llm.default.max_input_tokens"), 100000))
                .extParams(new HashMap<>())
                .build();
    }

    private int parseInt(String value, int defaultValue) {
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException ignore) {
            log.warn("整数配置无法解析，使用默认值 {}: value='{}'", defaultValue, value);
            return defaultValue;
        }
    }

    private double parseDouble(String value, double defaultValue) {
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            return Double.parseDouble(value.trim());
        } catch (NumberFormatException ignore) {
            log.warn("浮点配置无法解析，使用默认值 {}: value='{}'", defaultValue, value);
            return defaultValue;
        }
    }
}
