package org.wwz.ai.domain.agent.runtime.subagent;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.runtime.budget.RunBudget;
import org.wwz.ai.domain.agent.adapter.port.SubAgentSessionIdentity;
import org.wwz.ai.domain.agent.adapter.port.SubAgentSessionPort;
import org.wwz.ai.domain.agent.adapter.port.SubAgentSessionStreamPort;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerRunSupport;
import org.wwz.ai.domain.agent.memory.SessionWorkingMemoryService;
import org.wwz.ai.domain.agent.memory.WorkingMemoryScopes;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.agent.ReactImplAgent;
import org.wwz.ai.domain.agent.runtime.agent.ReactFinalAnswerResolver;
import org.wwz.ai.domain.agent.runtime.artifact.TaskSummaryArtifactProtocol;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactBinding;
import org.wwz.ai.domain.agent.runtime.cancel.ActiveAgentRunRegistry;
import org.wwz.ai.domain.agent.runtime.cancel.CancelReason;
import org.wwz.ai.domain.agent.runtime.cancel.RunCancellation;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.dto.TaskSummaryResult;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall;
import org.wwz.ai.domain.agent.runtime.enums.AgentState;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPort;
import org.wwz.ai.domain.agent.runtime.printer.Printer;
import org.wwz.ai.domain.agent.runtime.prompt.AgentExecutionRole;
import org.wwz.ai.domain.agent.runtime.prompt.PromptAssembler;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTaskRegistry;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionAgentMailboxHub;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionBackgroundTaskHub;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionNotificationHub;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.common.AgentOutputFormatter;
import org.wwz.ai.domain.agent.runtime.tool.common.cuteui.CuteUiCatalogLoadStateStore;
import org.wwz.ai.domain.agent.runtime.tool.state.SkillViewLoadStateStore;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadStateStore;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 子 Agent 执行引擎。
 * 阻塞跑完嵌套 ReactImplAgent（LLM 侧流式），只把结论文本回传主 Agent。
 * 结束后将 Memory 投影到子会话自己的 working_memory（scope={@code main}），支持再次唤醒。
 */
@Slf4j
@Component
public class SubAgentRunner {

    /** 长 thinking / 工具静默时向前端发心跳，避免 UI 假死感（对标 onQueryProgress）。 */
    private static final long PROGRESS_HEARTBEAT_SECONDS = 30L;

    /** 定时调度器保留单平台线程；它只投递心跳，不承载阻塞 I/O。 */
    private static final ScheduledExecutorService PROGRESS_SCHEDULER =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread thread = new Thread(r, "subagent-progress");
                thread.setDaemon(true);
                return thread;
            });

    private final SubAgentRegistry registry;
    private final SubAgentConcurrencyGate concurrencyGate;
    private SessionWorkingMemoryService sessionWorkingMemoryService;
    private WorkspaceReadStateStore workspaceReadStateStore;
    private CuteUiCatalogLoadStateStore cuteUiCatalogLoadStateStore;
    private SkillViewLoadStateStore skillViewLoadStateStore;

    public SubAgentRunner(SubAgentRegistry registry) {
        this(registry, SubAgentConcurrencyGate.defaults());
    }

    @Autowired
    public SubAgentRunner(SubAgentRegistry registry, SubAgentConcurrencyGate concurrencyGate) {
        this.registry = registry;
        this.concurrencyGate = concurrencyGate == null
                ? SubAgentConcurrencyGate.defaults()
                : concurrencyGate;
    }

    @Autowired(required = false)
    public void setSessionWorkingMemoryService(SessionWorkingMemoryService sessionWorkingMemoryService) {
        this.sessionWorkingMemoryService = sessionWorkingMemoryService;
    }


    @Autowired(required = false)
    public void setWorkspaceReadStateStore(WorkspaceReadStateStore workspaceReadStateStore) {
        this.workspaceReadStateStore = workspaceReadStateStore;
    }

    @Autowired(required = false)
    public void setCuteUiCatalogLoadStateStore(CuteUiCatalogLoadStateStore cuteUiCatalogLoadStateStore) {
        this.cuteUiCatalogLoadStateStore = cuteUiCatalogLoadStateStore;
    }

    @Autowired(required = false)
    public void setSkillViewLoadStateStore(SkillViewLoadStateStore skillViewLoadStateStore) {
        this.skillViewLoadStateStore = skillViewLoadStateStore;
    }

    /**
     * 子 Agent 是否已有可唤醒的工作记忆。
     * <p>记忆按 {@code (childSessionId, main)} 存——子会话与主会话同构，
     * 不再挂在父 sessionId 的 {@code sub:{agentId}} 作用域下。</p>
     */
    public boolean hasPersistedMemory(String childSessionId) {
        if (sessionWorkingMemoryService == null || StringUtils.isBlank(childSessionId)) {
            return false;
        }
        String agentId = extractAgentIdFromChildSessionId(childSessionId);
        List<Message> prior = sessionWorkingMemoryService.loadReadyMessages(
                childSessionId,
                WorkingMemoryScopes.MAIN,
                null);
        return prior != null && !prior.isEmpty();
    }

    /**
     * 统一派发入口：按 run_in_background 在同步 run 与后台 start 之间分叉。
     * <p>与 ZCode 的 launch 对齐：前台返回 completed，后台等到子会话 ready 后返回 async_launched。</p>
     */
    public ToolResultPayload launch(AgentContext parentContext,
                                    String description,
                                    String prompt,
                                    String subagentType,
                                    boolean runInBackground,
                                    String explicitParentToolUseId,
                                    String parentToolName) {
        if (runInBackground) {
            return start(parentContext, description, prompt, subagentType, null,
                    explicitParentToolUseId, parentToolName);
        }
        SubAgentResult result = run(parentContext, description, prompt, subagentType,
                null, null, null, explicitParentToolUseId);
        return toToolResult(result);
    }

    /**
     * 后台 start：注册后台任务并在子会话就绪后返回 ACK；终态由任务表、Inbox 和事件承载。
     */
    public ToolResultPayload start(AgentContext parentContext,
                                   String description,
                                   String prompt,
                                   String subagentType,
                                   String resumeAgentId,
                                   String explicitParentToolUseId,
                                   String parentToolName) {
        return BackgroundSubAgentExecutor.submit(
                parentContext,
                this,
                parentContext == null ? null : parentContext.activeAgentRunRegistry(),
                description,
                prompt,
                subagentType,
                resumeAgentId,
                explicitParentToolUseId,
                parentToolName);
    }

    private static ToolResultPayload toToolResult(SubAgentResult result) {
        if (result == null || !result.isCompleted()) {
            String error = StringUtils.defaultIfBlank(
                    result == null ? null : result.getErrorMsg(), "Agent 执行失败");
            String errorCode = result == null ? null : result.getErrorCode();
            return ToolResultPayload.builder()
                    .toolResult(error)
                    .llmData(AgentOutputFormatter.failedData("failed", errorCode, error))
                    .childSessionId(result == null ? null : result.getChildSessionId())
                    .childRequestId(result == null ? null : result.getChildRequestId())
                    .failed(Boolean.TRUE)
                    .errorMsg(error)
                    .build();
        }
        return ToolResultPayload.builder()
                .llmData(AgentOutputFormatter.completedData(result))
                .childSessionId(result.getChildSessionId())
                .childRequestId(result.getChildRequestId())
                .failed(Boolean.FALSE)
                .build();
    }

    /** {@code sub_{agentId}} → {@code agentId}；非该前缀时原样返回。 */
    private static String extractAgentIdFromChildSessionId(String childSessionId) {
        String prefix = SubAgentContextFactory.CHILD_SESSION_ID_PREFIX;
        return childSessionId.startsWith(prefix)
                ? childSessionId.substring(prefix.length())
                : childSessionId;
    }

    public SubAgentResult run(AgentContext parentContext,
                              String description,
                              String prompt,
                              String subagentType) {
        return run(parentContext, description, prompt, subagentType, null, null, null);
    }

    /**
     * @param resumeAgentId 非空时从子会话的 working_memory hydrate 并续跑同一 agentId
     */
    public SubAgentResult run(AgentContext parentContext,
                              String description,
                              String prompt,
                              String subagentType,
                              String resumeAgentId) {
        return run(parentContext, description, prompt, subagentType, resumeAgentId, null, null);
    }

    public SubAgentResult run(AgentContext parentContext,
                              String description,
                              String prompt,
                              String subagentType,
                              String resumeAgentId,
                              RunCancellation cancellationOverride) {
        return run(parentContext, description, prompt, subagentType, resumeAgentId, cancellationOverride, null);
    }

    /**
     * @param resumeAgentId         非空时续跑
     * @param cancellationOverride  非空时覆盖子上下文取消令牌（后台 Agent 用任务级令牌）
     * @param preferredAgentId      后台预分配 agentId（非 resume 时优先使用，便于 SendMessage 寻址）
     */
    public SubAgentResult run(AgentContext parentContext,
                              String description,
                              String prompt,
                              String subagentType,
                              String resumeAgentId,
                              RunCancellation cancellationOverride,
                              String preferredAgentId) {
        return run(parentContext, description, prompt, subagentType, resumeAgentId,
                cancellationOverride, preferredAgentId, null);
    }

    /**
     * @param explicitParentToolUseId 调用方在父线程捕获的 Agent 工具 toolCallId。
     *                                异步派发必须显式传入，不能依赖后台线程的 ThreadLocal。
     */
    public SubAgentResult run(AgentContext parentContext,
                              String description,
                              String prompt,
                              String subagentType,
                              String resumeAgentId,
                              RunCancellation cancellationOverride,
                              String preferredAgentId,
                              String explicitParentToolUseId) {
        return run(parentContext, description, prompt, subagentType, resumeAgentId,
                cancellationOverride, preferredAgentId, explicitParentToolUseId, null);
    }

    public SubAgentResult run(AgentContext parentContext,
                              String description,
                              String prompt,
                              String subagentType,
                              String resumeAgentId,
                              RunCancellation cancellationOverride,
                              String preferredAgentId,
                              String explicitParentToolUseId,
                              String logicalRunId) {
        return run(parentContext, description, prompt, subagentType, resumeAgentId,
                cancellationOverride, preferredAgentId, explicitParentToolUseId, logicalRunId, null);
    }

    /**
     * 后台任务传入已经分配的 childRequestId，保证任务表、子上下文、账本和结算事件使用同一身份。
     */
    public SubAgentResult run(AgentContext parentContext,
                              String description,
                              String prompt,
                              String subagentType,
                              String resumeAgentId,
                              RunCancellation cancellationOverride,
                              String preferredAgentId,
                              String explicitParentToolUseId,
                              String logicalRunId,
                              String childRequestIdOverride) {
        return run(parentContext, description, prompt, subagentType, resumeAgentId,
                cancellationOverride, preferredAgentId, explicitParentToolUseId,
                logicalRunId, childRequestIdOverride, null);
    }

    /**
     * 后台 start 路径传入就绪闸门：会话落库、身份绑定并广播 subagent_start 后才放行 ACK。
     */
    public SubAgentResult run(AgentContext parentContext,
                              String description,
                              String prompt,
                              String subagentType,
                              String resumeAgentId,
                              RunCancellation cancellationOverride,
                              String preferredAgentId,
                              String explicitParentToolUseId,
                              String logicalRunId,
                              String childRequestIdOverride,
                              SubAgentReadyGate readyGate) {
        try {
            SubAgentResult result = runCore(parentContext, description, prompt, subagentType,
                    resumeAgentId, cancellationOverride, preferredAgentId,
                    explicitParentToolUseId, logicalRunId, childRequestIdOverride, readyGate);
            if (readyGate != null) {
                readyGate.rejectIfUnresolved(result);
            }
            return result;
        } catch (RuntimeException | Error e) {
            if (readyGate != null) {
                readyGate.fail(e);
            }
            throw e;
        }
    }

    private SubAgentResult runCore(AgentContext parentContext,
                                   String description,
                                   String prompt,
                                   String subagentType,
                                   String resumeAgentId,
                                   RunCancellation cancellationOverride,
                                   String preferredAgentId,
                                   String explicitParentToolUseId,
                                   String logicalRunId,
                                   String childRequestIdOverride,
                                   SubAgentReadyGate readyGate) {
        long start = System.currentTimeMillis();
        boolean resume = StringUtils.isNotBlank(resumeAgentId);
        String agentId;
        if (resume) {
            agentId = resumeAgentId.trim();
        } else if (StringUtils.isNotBlank(preferredAgentId)) {
            agentId = preferredAgentId.trim();
        } else {
            agentId = SubAgentContextFactory.newAgentId();
        }
        String effectiveType = subagentType;
        SubAgentDefinition definition = registry.resolveOrDefault(effectiveType);
        boolean background = cancellationOverride != null;
        SubAgentLifecycle lifecycle = SubAgentLifecycle.create(
                agentId,
                SubAgentContextFactory.newChildSessionId(agentId),
                definition.getAgentType(),
                description,
                prompt,
                start,
                background ? agentId : null);
        // 确定性子会话 ID：续跑复用同一个，首跑由 agentId 派生（见 SubAgentContextFactory#newChildSessionId）
        String childSessionId = lifecycle.childSessionId();

        if (parentContext == null) {
            return failedBeforeAgentCreated(definition, description, prompt, start,
                    "parent AgentContext 为空", "INVALID_PARENT_CONTEXT", false);
        }
        int childDepth = SubAgentContextFactory.childDelegationDepth(parentContext);
        if (childDepth > SubAgentTreeLimits.MAX_DELEGATION_DEPTH) {
            return failedBeforeAgentCreated(definition, description, prompt, start,
                    "子 Agent 深度上限为 " + SubAgentTreeLimits.MAX_DELEGATION_DEPTH,
                    SubAgentResult.ERROR_MAX_DEPTH, false);
        }
        if (StringUtils.isBlank(prompt)) {
            return failedBeforeAgentCreated(definition, description, prompt, start,
                    "prompt 不能为空", SubAgentResult.ERROR_INVALID_PROMPT, false);
        }
        if (parentContext.isRunCancelled()) {
            return failedBeforeAgentCreated(definition, description, prompt, start,
                    "父 run 已停止，取消子 Agent 启动", SubAgentResult.ERROR_PARENT_CANCELLED, false);
        }
        if (cancellationOverride != null && cancellationOverride.isCancelled()) {
            return failedBeforeAgentCreated(definition, description, prompt, start,
                    "子 Agent 在就绪前已被停止", "CANCELLED_BEFORE_READY", false);
        }
        if (parentContext.getToolCollection() == null
                && parentContext.getSubAgentToolCollection() == null) {
            return failedBeforeAgentCreated(definition, description, prompt, start,
                    "父 Agent 工具池为空", SubAgentResult.ERROR_PARENT_TOOLS_MISSING, false);
        }

        if (resume && sessionWorkingMemoryService == null) {
            return failedExistingAgent(agentId, childSessionId, definition, description, prompt, start,
                    "无法唤醒子 Agent：SessionWorkingMemoryService 未注入", "MEMORY_SERVICE_MISSING",
                    false, false, null, null);
        }

        String rootSessionId = SubAgentContextFactory.rootSessionId(parentContext);
        RunBudget runBudget = parentContext.getRunBudget();
        int reservedTokens = runBudget == null ? 0 : runBudget.getSpawnReservationTokens();
        if (runBudget != null && !runBudget.tryReserveTokens(reservedTokens)) {
            return failedBeforeAgentCreated(definition, description, prompt, start,
                    "本 run 的 token 预算不足以再派发子 Agent，请基于已有结果收尾",
                    "TREE_BUDGET_EXHAUSTED", false);
        }
        try {
            if (!background) {
                RuntimeBackgroundTaskRegistry.TreeQuotaDecision quota =
                        parentContext.requireBackgroundTasks().reserveTreeAgent(
                                rootSessionId,
                                SubAgentContextFactory.currentAgentId(parentContext),
                                agentId);
                if (!quota.allowed()) {
                    return failedBeforeAgentCreated(definition, description, prompt, start,
                            quota.reason(), "TREE_QUOTA_EXCEEDED", true);
                }
            }
            SubAgentResult gated;
            if (SubAgentExecutionScope.isInline()) {
                // task 池已拒绝并 CallerRuns：当前线程没有 gate permit，也不能再抢第二把。
                gated = runUnlocked(parentContext, description, prompt, definition, agentId, childSessionId,
                        start, resume, cancellationOverride, explicitParentToolUseId, logicalRunId,
                        childRequestIdOverride, readyGate);
            } else {
                gated = concurrencyGate.runWithPermit(() ->
                        runUnlocked(parentContext, description, prompt, definition, agentId, childSessionId,
                                start, resume, cancellationOverride, explicitParentToolUseId, logicalRunId,
                                childRequestIdOverride, readyGate));
            }
            if (gated == null) {
                parentContext.requireBackgroundTasks().rollbackTreeAgent(
                        rootSessionId,
                        SubAgentContextFactory.currentAgentId(parentContext), agentId);
                return failedBeforeAgentCreated(definition, description, prompt, start,
                        "子 Agent 并发已达上限(" + concurrencyGate.getMaxConcurrent()
                                + ")，等待 " + concurrencyGate.getAcquireTimeoutSeconds() + "s 仍无空闲许可",
                        SubAgentResult.ERROR_CONCURRENCY_LIMIT, true);
            }
            return gated;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            parentContext.requireBackgroundTasks().rollbackTreeAgent(
                    rootSessionId,
                    SubAgentContextFactory.currentAgentId(parentContext), agentId);
            return failedBeforeAgentCreated(definition, description, prompt, start,
                    "子 Agent 等待并发许可被中断", SubAgentResult.ERROR_INTERRUPTED, true);
        } finally {
            if (runBudget != null) {
                runBudget.releaseReservation(reservedTokens);
            }
            if (!background) {
                parentContext.requireBackgroundTasks().releaseTreeAgent(rootSessionId, agentId);
            }
        }
    }

    private SubAgentResult runUnlocked(AgentContext parentContext,
                                       String description,
                                       String prompt,
                                       SubAgentDefinition definition,
                                       String agentId,
                                       String childSessionId,
                                       long start,
                                       boolean resume,
                                       RunCancellation cancellationOverride,
                                       String explicitParentToolUseId,
                                       String logicalRunId,
                                       String childRequestIdOverride,
                                       SubAgentReadyGate readyGate) {
        ToolCollection parentToolCollection = parentContext.getSubAgentToolCollection() != null
                ? parentContext.getSubAgentToolCollection()
                : parentContext.getToolCollection();
        ToolCollection childTools = SubAgentToolFilter.filter(
                parentToolCollection,
                definition,
                SubAgentContextFactory.childDelegationDepth(parentContext));
        String parentToolUseId = StringUtils.isNotBlank(explicitParentToolUseId)
                ? explicitParentToolUseId.trim()
                : resolveParentToolUseId(parentContext);
        if (StringUtils.isBlank(parentToolUseId)) {
            log.warn("{} subagent spawn without parentToolUseId type={} id={} — nested tools will not attach to Agent card",
                    parentContext.getRequestId(), definition.getAgentType(), agentId);
        }
        String sessionKey = StringUtils.defaultIfBlank(parentContext.getSessionId(), parentContext.getRequestId());
        // 原子占位必须早于所有 child 启动副作用：并发 resume/spawn 同一 agentId 时只有一个能进入。
        // 占位失败说明另一个实例仍持有该 agentId：本实例不启动子 Agent，
        // 但仍要落一条 FAILED 的 child run 并回传原因（否则调用方看到的是「什么都没发生」）。
        boolean claimed = SessionAgentMailboxHub.tryMarkActive(sessionKey, agentId);
        String rejectionReason = claimed ? null : "子 Agent 正在启动或收尾，请稍后重试 send_message";
        try {
            return runClaimed(parentContext, description, prompt, definition, agentId, childSessionId,
                    start, resume, cancellationOverride, parentToolUseId, childTools, logicalRunId, sessionKey,
                    rejectionReason, childRequestIdOverride, readyGate);
        } finally {
            // 只有本次真正占位成功才允许释放：否则会清掉另一个运行实例的邮箱。
            if (claimed) {
                SessionAgentMailboxHub.markActive(sessionKey, agentId, false);
            }
        }
    }

    private SubAgentResult runClaimed(AgentContext parentContext,
                                      String description,
                                      String prompt,
                                      SubAgentDefinition definition,
                                      String agentId,
                                      String childSessionId,
                                      long start,
                                      boolean resume,
                                      RunCancellation cancellationOverride,
                                      String parentToolUseId,
                                      ToolCollection childTools,
                                      String logicalRunId,
                                      String sessionKey,
                                      String rejectionReason,
                                      String childRequestIdOverride,
                                      SubAgentReadyGate readyGate) {
        // 先落库后运行：子会话身份行必须在 child run 启动前写入（对齐 ZCode「持久化早于 Spawned 广播」）。
        // 落库失败即中止，避免无主运行与不可查询的孤儿会话；端口缺失时降级放行（仅告警）。
        if (!ensureChildSessionPersisted(parentContext, childSessionId, description, definition)) {
            if (!resume) {
                parentContext.requireBackgroundTasks().rollbackTreeAgent(
                        SubAgentContextFactory.rootSessionId(parentContext),
                        SubAgentContextFactory.currentAgentId(parentContext), agentId);
            }
            return failedBeforeAgentCreated(definition, description, prompt, start,
                    "子会话身份落库失败，已中止子 Agent 启动",
                    SubAgentResult.ERROR_CHILD_SESSION_PERSIST_FAILED, true);
        }
        if ((cancellationOverride != null && cancellationOverride.isCancelled())
                || parentContext.isRunCancelled()) {
            return failedBeforeAgentCreated(definition, description, prompt, start,
                    "子 Agent 在就绪前已被停止", "CANCELLED_BEFORE_READY", false);
        }

        // Phase 3 SSE 隔离：开关开启且端口可用时，子事件写子会话自己的投影流，
        // 父流只留 subagent_start / subagent_end 两条自包含帧。
        // 隔离失败（端口返回 null）时回退旧的 SubAgentPrinter 透传父流行为，保证不破线。
        String childRequestId = StringUtils.defaultIfBlank(
                childRequestIdOverride, SubAgentContextFactory.newChildRequestId(agentId));
        // 派发边必须在 child run 启动前落成账本事实：运行期间 toolResult 仍为空，
        // 回放投影只能靠这两列还原身份，否则刷新/重连后父卡会落到「历史身份缺失」。
        bindParentChildIdentity(parentContext, parentToolUseId, childSessionId, childRequestId);
        Printer isolatedChildPrinter = openIsolatedChildStream(
                parentContext, childSessionId, childRequestId, prompt);
        Printer delegateChildPrinter = isolatedChildPrinter != null
                ? isolatedChildPrinter
                : SubAgentContextFactory.wrapParentPrinter(
                        parentContext.getPrinter(),
                        parentToolUseId,
                        agentId,
                        definition.getAgentType(),
                        description);
        Printer childEventPrinter = isolatedChildPrinter == null
                ? WorkspaceOnlyPrinter.wrap(
                        delegateChildPrinter,
                        resolveRootSessionId(parentContext),
                        childSessionId,
                        childRequestId,
                        parentToolUseId,
                        agentId,
                        definition.getAgentType())
                : delegateChildPrinter;

        final AgentContext childContext;
        try {
            childContext = SubAgentContextFactory.create(
                    parentContext, prompt, description, childTools, agentId, definition.getAgentType(),
                    parentToolUseId, childEventPrinter,
                    childRequestId);
            childContext.setTreeIdentity(
                    childContext.getRootSessionId(),
                    childContext.getDelegationDepth(),
                    childContext.getParentAgentId(),
                    logicalRunId);
            childContext.setToolScopeApplied(Boolean.TRUE);
            if (cancellationOverride != null) {
                childContext.control().bindCancellation(cancellationOverride);
            }
            // 子 Agent 不经过 PrepareAgentContextAssembly / ReactTurnCloseSupport，
            // 跨轮状态必须在这里显式恢复，否则它永远读不到自己上一轮读过什么。
            hydrateAgentState(childContext);
            // 子 Agent 记账落独立 run：LLM / tool / artifact 挂到 childSessionId 的 run，
            // 父 run 的 llm_call_count / tool_call_count 不再包含子代理调用。
            // recorder 共享同一无状态实例，run 身份由 AgentRunState 隔离。
            ExecutionLedgerRunSupport.initializeSubAgentRun(
                    childContext.getExecutionRecorder(),
                    childContext,
                    ExecutionLedgerConstants.ENTRY_AGENT_SUBAGENT,
                    prompt);
            // ActiveRun 是取消/并发判活的事实来源，不能依赖 SSE 隔离开关。
            registerChildRun(parentContext, childContext, childSessionId, childRequestId);
        } catch (RuntimeException e) {
            // startup 广播前失败时子流已在注册表中，必须立即注销，避免留下无法查询的孤儿投影。
            if (isolatedChildPrinter != null) {
                closeIsolatedChildStream(parentContext, childSessionId, isolatedChildPrinter);
            }
            throw e;
        }
        // 隔离流只决定子事件写到哪里；父卡的阶段身份必须无条件发出。
        // 否则端口缺失 / 前端晚连时，父卡在终态帧到达前完全没有身份。
        emitParentSubAgentFrame(parentContext, "subagent_start", childSessionId, childRequestId,
                parentToolUseId, agentId, definition.getAgentType(), description, "running", null);
        if (readyGate != null) {
            readyGate.markReady();
        }
        ReactImplAgent agent = null;
        // 子 run 终态收口：resume 早退、异常与正常路径都要收敛到同一个 finally，
        // 避免漏写导致 run 永挂 RUNNING、子会话投影流泄漏。
        java.util.concurrent.atomic.AtomicInteger childRunStatus =
                new java.util.concurrent.atomic.AtomicInteger(ExecutionLedgerConstants.STATUS_FAILED);
        java.util.concurrent.atomic.AtomicReference<String> childRunSummary =
                new java.util.concurrent.atomic.AtomicReference<>("");
        AtomicBoolean waitingForBackground = new AtomicBoolean(false);
        // 只有真正跑过子 Agent 才允许落状态，避免 rejection/启动失败路径用空快照删掉上一轮文件。
        boolean agentRan = false;
        try {
            childContext.bindPendingInjectQueue(SessionAgentMailboxHub.queue(sessionKey, agentId));

            // 占位失败：另一个实例仍在跑同一 agentId，本次不启动子 Agent，
            // 但必须走这里的 finally 把已落库的 child run 收成 FAILED。
            if (rejectionReason != null) {
                childRunSummary.set(rejectionReason);
                if (resume) {
                    // 唤醒轮尚未执行就被并发拒绝：逻辑任务仍应保持可重试，
                    // 不能按终态失败通知父 Agent 并把待办指令丢掉。
                    childRunStatus.set(ExecutionLedgerConstants.STATUS_SUCCESS);
                    childRunSummary.set(rejectionReason);
                    return waiting(agentId, childSessionId, definition, description, prompt, start,
                            rejectionReason, childRequestId, "AGENT_BUSY", false);
                }
                return failedExistingAgent(agentId, childSessionId, definition, description, prompt, start,
                        rejectionReason, "AGENT_BUSY", true, false, false, childRequestId);
            }

            // 记忆键统一为 (childSessionId, main)：子会话与主会话同构，用户从会话树点进来
            // 续聊时读到的是同一份记忆（见 D11/D15）。
            childContext.setMemoryScope(WorkingMemoryScopes.MAIN);

            // resume：每次运行需要唯一 requestId，否则 working_memory persist 幂等跳过
            if (resume) {
                if (isSubAgentStillRunning(parentContext, agentId, logicalRunId)) {
                    return failed(agentId, childSessionId, definition, description, prompt, start,
                            "目标 agentId 仍有另一条运行中的任务，请等待其结束或先用 task_stop 停止后再唤醒",
                            null, false, childRequestId);
                }
                // 与首跑统一短 requestId；父 requestId 仅用于日志
                // 隔离流路径下 requestId 已在建流时定死，不能重新分配，否则投影与 ledger run 对不上；
                // 仅旧透传路径仍按原逻辑换新 requestId，保证 working_memory persist 不被幂等跳过。
                String resumeRequestId = memoryTurnRequestId(childContext);
                List<Message> prior = sessionWorkingMemoryService.loadReadyMessages(
                        childContext.getSessionId(), WorkingMemoryScopes.MAIN, resumeRequestId);
                if (prior == null || prior.isEmpty()) {
                    childRunStatus.set(ExecutionLedgerConstants.STATUS_SUCCESS);
                    childRunSummary.set("等待子 Agent 工作记忆就绪");
                    return waiting(agentId, childSessionId, definition, description, prompt, start,
                            "无法唤醒子 Agent：未找到 agentId=" + agentId + " 的工作记忆（可能已过期或从未成功结束）",
                            childRequestId, "MEMORY_NOT_FOUND", false);
                }
                childContext.setWorkingMemoryMessages(new ArrayList<>(prior));
                log.info("{} resume subagent type={} id={} priorMsgs={} childRequestId={} parentRequestId={}",
                        parentContext.getRequestId(), definition.getAgentType(), agentId, prior.size(),
                        resumeRequestId, parentContext.getRequestId());
            } else {
                childContext.setWorkingMemoryMessages(null);
                log.info("{} spawn subagent type={} id={} childRequestId={} parentRequestId={}",
                        parentContext.getRequestId(), definition.getAgentType(), agentId,
                        childContext.getRequestId(), parentContext.getRequestId());
            }

            // 工具全部无状态：context 由 execute(input, context) 传入，实例可跨子 Agent 共享，
            // 只需把 collection 自身绑到子 context（MCP 执行器等由它转发）。
            childTools.setAgentContext(childContext);

            SessionAgentMailboxHub.markActive(sessionKey, agentId, true);
            childContext.setResolvedSystemPrompt(PromptAssembler.assembleForContext(
                    childContext,
                    AgentExecutionRole.WORKER,
                    definition.getAgentType(),
                    definition.getSystemPrompt(),
                    null).systemPrompt());
            agent = new ReactImplAgent(childContext);
            agent.setName("subagent:" + definition.getAgentType());
            agent.setDescription(StringUtils.defaultIfBlank(description, definition.getAgentType()));
            // 子 agent 与主 agent 复用同一套行模型：正文 delta 同样走 agent_stream，
            // 由隔离子会话流（openIsolatedChildStream）承载、子会话面板用同一条 combineData
            // 链路消费；透传回退路径由 SubAgentPrinter 打嵌套标签、前端挂嵌套时间线。
            // 返回值回给协调者是消费语义，不改变展示语义。
            if (definition.getMaxSteps() != null && definition.getMaxSteps() > 0) {
                agent.setMaxSteps(definition.getMaxSteps());
            }

            log.info("{} {} streaming subagent type={} id={} desc={}",
                    parentContext.getRequestId(),
                    resume ? "resume" : "spawn",
                    definition.getAgentType(), agentId, description);
            AtomicBoolean finished = new AtomicBoolean(false);
            ScheduledFuture<?> heartbeat = PROGRESS_SCHEDULER.scheduleAtFixedRate(
                    () -> emitSubAgentProgress(childContext, agentId, definition.getAgentType(), description, start, finished),
                    PROGRESS_HEARTBEAT_SECONDS,
                    PROGRESS_HEARTBEAT_SECONDS,
                    TimeUnit.SECONDS);
            try {
                agentRan = true;
                String runResult = agent.run(prompt);
                finished.set(true);
                if (childContext.isRunCancelled()) {
                    // 取消后即使模型正常返回，也不能把本轮记成 COMPLETED/SUCCESS；
                    // 否则 finally 会把账本改写成 STOPPED，而返回给父 Agent 的结果仍是成功。
                    int toolUseCount = countToolUses(agent);
                    boolean memoryPersisted = persistSubWorkingMemory(childContext, parentContext, agent, definition);
                    String content = emitSubAgentFinalReply(
                            childContext,
                            agent,
                            ExecutionLedgerConstants.STOPPED_USER_FACING_SUMMARY
                    );
                    childRunStatus.set(ExecutionLedgerConstants.STATUS_STOPPED);
                    childRunSummary.set(content);
                    return stopped(agentId, childSessionId, definition, description, prompt, start,
                            content, toolUseCount, memoryPersisted, childRequestId,
                            resolveCancelReason(childContext.getRunCancelReason()),
                            totalTokensOf(childContext));
                }
                boolean thinkFailed = isThinkFailed(agent, runResult);
                int toolUseCount = countToolUses(agent);
                // 成功/think 失败都落库，便于主 Agent resume
                boolean memoryPersisted = persistSubWorkingMemory(childContext, parentContext, agent, definition);
                markConsumedNotifications(childContext, memoryPersisted);
                String content;
                if (thinkFailed) {
                    String reason = StringUtils.defaultIfBlank(
                            agent.getThinkFailureReason(), extractThinkFailedReason(runResult));
                    content = buildResumeHintContent(
                            "Terminated: LLM think failed: " + reason, agentId, memoryPersisted);
                    content = emitSubAgentFinalReply(childContext, agent, content);
                    return SubAgentResult.builder()
                            .status(SubAgentResult.STATUS_FAILED)
                            .agentCreated(true)
                            .resumable(memoryPersisted)
                            .retryable(memoryPersisted)
                            .errorCode("LLM_THINK_FAILED")
                            .agentId(agentId)
                            .childSessionId(childSessionId)
                            .childRequestId(childRequestId)
                            .agentType(definition.getAgentType())
                            .description(description)
                            .prompt(prompt)
                            .content(content)
                            .totalToolUseCount(toolUseCount)
                            .totalDurationMs(System.currentTimeMillis() - start)
                            .totalTokens(totalTokensOf(childContext))
                            .errorMsg("LLM think failed: " + reason
                                    + "；请用 send_message(to=\"" + agentId + "\", message=…) 续跑"
                                    + (memoryPersisted ? "" : "（注意：工作记忆未落库，resume 可能失败）"))
                            .memoryPersisted(memoryPersisted)
                            .build();
                }
                content = ReactFinalAnswerResolver.resolve(agent, runResult);
                if (hasOutstandingOwnedWork(childContext, agentId)) {
                    if (logicalRunId != null) {
                        // 候选答复只进入子会话历史；逻辑任务仍保持 running，父 Agent 看不到它。
                        content = emitSubAgentFinalReply(childContext, agent, content);
                        childContext.requireBackgroundTasks().markWaiting(logicalRunId);
                        waitingForBackground.set(true);
                        childRunStatus.set(ExecutionLedgerConstants.STATUS_SUCCESS);
                        childRunSummary.set(content);
                        return SubAgentResult.builder()
                                .status(SubAgentResult.STATUS_WAITING)
                                .agentCreated(true)
                                .resumable(true)
                                .agentId(agentId)
                                .childSessionId(childSessionId)
                                .childRequestId(childRequestId)
                                .agentType(definition.getAgentType())
                                .description(description)
                                .prompt(prompt)
                                .content(content)
                                .totalToolUseCount(toolUseCount)
                                .totalDurationMs(System.currentTimeMillis() - start)
                                .totalTokens(totalTokensOf(childContext))
                                .memoryPersisted(memoryPersisted)
                                .build();
                    }
                    ForegroundDrainResult drained = drainForegroundUntilQuiet(
                            childContext, parentContext, agent, definition, agentId);
                    memoryPersisted = drained.memoryPersisted();
                    content = drained.content();
                    toolUseCount = drained.toolUseCount();
                    if (!drained.quiet()) {
                        childRunStatus.set(ExecutionLedgerConstants.STATUS_FAILED);
                        childRunSummary.set(content);
                        return failed(agentId, childSessionId, definition, description, prompt, start,
                                "子 Agent 的后台工作未在收尾轮上限内完成",
                                content, memoryPersisted, childRequestId,
                                totalTokensOf(childContext));
                    }
                }
                content = emitSubAgentFinalReply(childContext, agent, content);
                childRunStatus.set(ExecutionLedgerConstants.STATUS_SUCCESS);
                childRunSummary.set(content);
                return SubAgentResult.builder()
                        .status(SubAgentResult.STATUS_COMPLETED)
                        .agentCreated(true)
                        .resumable(memoryPersisted)
                        .agentId(agentId)
                        .childSessionId(childSessionId)
                        .childRequestId(childRequestId)
                        .agentType(definition.getAgentType())
                        .description(description)
                        .prompt(prompt)
                        .content(content)
                        .totalToolUseCount(toolUseCount)
                        .totalDurationMs(System.currentTimeMillis() - start)
                        .totalTokens(totalTokensOf(childContext))
                        .memoryPersisted(memoryPersisted)
                        .build();
            } finally {
                finished.set(true);
                heartbeat.cancel(false);
            }
        } catch (Exception e) {
            if (childContext != null && childContext.isRunCancelled()) {
                int toolUseCount = agent == null ? 0 : countToolUses(agent);
                boolean memoryPersisted = persistSubWorkingMemory(childContext, parentContext, agent, definition);
                String content = emitSubAgentFinalReply(
                        childContext,
                        agent,
                        ExecutionLedgerConstants.STOPPED_USER_FACING_SUMMARY
                );
                childRunStatus.set(ExecutionLedgerConstants.STATUS_STOPPED);
                childRunSummary.set(content);
                return stopped(agentId, childSessionId, definition, description, prompt, start,
                        content, toolUseCount, memoryPersisted, childRequestId,
                        resolveCancelReason(childContext.getRunCancelReason()),
                        totalTokensOf(childContext));
            }
            log.error("{} streaming subagent failed type={} id={}",
                    parentContext.getRequestId(), definition.getAgentType(), agentId, e);
            boolean memoryPersisted = persistSubWorkingMemory(childContext, parentContext, agent, definition);
            String err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            String content = buildResumeHintContent(
                    "Terminated: subagent failed: " + err, agentId, memoryPersisted);
            content = emitSubAgentFinalReply(childContext, agent, content);
            childRunStatus.set(ExecutionLedgerConstants.STATUS_FAILED);
            childRunSummary.set(err);
            return failed(agentId, childSessionId, definition, description, prompt, start,
                    err, content, memoryPersisted, childRequestId,
                    totalTokensOf(childContext));
        } finally {
            ActiveAgentRunRegistry activeRunRegistry = parentContext.activeAgentRunRegistry();
            if (activeRunRegistry != null) {
                activeRunRegistry.end(childRequestId);
            }
            // 子 run 终态收口（含取消：/stop 走异常或正常路径都已覆盖）
            try {
                String errorCode = null;
                String errorMsg = null;
                if (childContext.isRunCancelled()) {
                    childRunStatus.set(ExecutionLedgerConstants.STATUS_STOPPED);
                    CancelReason reason = resolveCancelReason(childContext.getRunCancelReason());
                    errorCode = reason.errorCode();
                    errorMsg = reason.message();
                }
                ExecutionLedgerRunSupport.finishRun(
                        childContext,
                        childRunStatus.get(),
                        childRunSummary.get(),
                        errorCode,
                        errorMsg);
            } catch (Exception ledgerError) {
                // 子 run 记账失败不得影响子 Agent 结果回传
                log.warn("{} subagent run finish failed id={}: {}",
                        parentContext.getRequestId(), agentId, ledgerError.getMessage());
            }
            if (agentRan) {
                persistAgentState(childContext);
            }
            // Phase 3：父流补一条自包含的 subagent_end；隔离流存在时再关闭投影流。
            if (!waitingForBackground.get()) {
                emitParentSubAgentFrame(parentContext, "subagent_end", childSessionId, childRequestId,
                        parentToolUseId, agentId, definition.getAgentType(), description,
                        childContext.isRunCancelled() ? "stopped" : resolveEndStatus(childRunStatus.get()),
                        resolveEndSummary(childRunStatus, childRunSummary));
                if (isolatedChildPrinter != null) {
                    closeIsolatedChildStream(parentContext, childSessionId, isolatedChildPrinter);
                }
            }
            // mailbox 占位由 runUnlocked 的外层 finally 统一释放（异常路径也覆盖）。
        }
    }

    private ForegroundDrainResult drainForegroundUntilQuiet(AgentContext childContext,
                                                            AgentContext parentContext,
                                                            ReactImplAgent agent,
                                                            SubAgentDefinition definition,
                                                            String agentId) {
        String content = "";
        int toolUseCount = countToolUses(agent);
        boolean memoryPersisted = persistSubWorkingMemory(childContext, parentContext, agent, definition);
        for (int closingTurn = 0; closingTurn < SubAgentTreeLimits.MAX_CLOSING_TURNS; closingTurn++) {
            if (childContext.isRunCancelled() || parentContext.isRunCancelled()) {
                return new ForegroundDrainResult(content, toolUseCount, memoryPersisted, true);
            }
            awaitOwnedBackgroundTasks(childContext, agentId);
            if (!hasOutstandingOwnedWork(childContext, agentId)) {
                return new ForegroundDrainResult(content, toolUseCount, memoryPersisted, true);
            }

            // 同一前台逻辑任务继续下一轮：先把本轮完整记忆作为下一轮前缀，
            // 再把后台通知在 BaseAgent 首步 drain 进上下文。
            childContext.setWorkingMemoryMessages(new ArrayList<>(agent.getMemory().getMessages()));
            String turnResult = agent.run("");
            toolUseCount = countToolUses(agent);
            memoryPersisted = persistSubWorkingMemory(childContext, parentContext, agent, definition);
            markConsumedNotifications(childContext, memoryPersisted);
            content = ReactFinalAnswerResolver.resolve(agent, turnResult);
        }
        return new ForegroundDrainResult(content, toolUseCount, memoryPersisted,
                !hasOutstandingOwnedWork(childContext, agentId));
    }

    private void awaitOwnedBackgroundTasks(AgentContext childContext, String agentId) {
        RuntimeBackgroundTaskRegistry registry = childContext.requireBackgroundTasks();
        for (RuntimeBackgroundTask task : registry.listRunningOwnedBy(agentId)) {
            registry.awaitUntilTerminal(task.getId(),
                    () -> childContext.isRunCancelled());
        }
    }

    private static boolean hasOutstandingOwnedWork(AgentContext childContext, String agentId) {
        RuntimeBackgroundTaskRegistry registry = childContext.requireBackgroundTasks();
        if (!registry.listRunningOwnedBy(agentId).isEmpty()) {
            return true;
        }
        if (registry.hasUnconsumedOwnedBy(agentId)) {
            return true;
        }
        String sessionKey = SessionBackgroundTaskHub.keyFor(
                childContext.getSessionId(), childContext.getRequestId());
        if (SessionNotificationHub.hasPending(sessionKey)) {
            return true;
        }
        var inbox = childContext.sessionInboxPort();
        return inbox != null
                && (inbox.hasDeliverableKind(childContext.getSessionId(),
                        org.wwz.ai.domain.agent.runtime.inbox.SessionInboxItem.KIND_BACKGROUND_NOTIFICATION)
                || inbox.hasDeliverableKind(childContext.getSessionId(),
                        org.wwz.ai.domain.agent.runtime.inbox.SessionInboxItem.KIND_USER_MESSAGE));
    }

    private static void markConsumedNotifications(AgentContext childContext, boolean memoryPersisted) {
        if (!memoryPersisted) {
            return;
        }
        childContext.requireBackgroundTasks().markNotified(
                childContext.control().drainConsumedBackgroundNotifications());
    }

    private static Integer totalTokensOf(AgentContext context) {
        return context == null || context.getAgentRunState() == null
                ? null
                : context.getAgentRunState().getTotalTokens();
    }

    private record ForegroundDrainResult(String content,
                                         int toolUseCount,
                                         boolean memoryPersisted,
                                         boolean quiet) {
    }

    private static String resolveEndStatus(int runStatus) {
        return runStatus == ExecutionLedgerConstants.STATUS_SUCCESS ? "completed" : "failed";
    }

    private static void registerChildRun(AgentContext parentContext,
                                         AgentContext childContext,
                                         String childSessionId,
                                         String childRequestId) {
        ActiveAgentRunRegistry registry = parentContext.activeAgentRunRegistry();
        if (registry == null || childContext == null) {
            return;
        }
        registry.begin(childRequestId, childSessionId, parentContext.getUserId());
        registry.bindContext(childRequestId, childContext);
    }

    private static String resolveEndSummary(java.util.concurrent.atomic.AtomicInteger runStatus,
                                            java.util.concurrent.atomic.AtomicReference<String> runSummary) {
        if (runStatus.get() == ExecutionLedgerConstants.STATUS_SUCCESS) {
            return runSummary.get();
        }
        return runSummary.get();
    }

    /**
     * 子 Agent 的取消原因映射：task_stop 是父 Agent 点的；user_stop 只可能从父链透传下来
     * （子 Agent 没有自己的用户停止入口），因此记为 PARENT_CANCELLED。
     */
    private static CancelReason resolveCancelReason(String cancellationReason) {
        if (RunCancellation.REASON_TASK_STOP.equals(cancellationReason)) {
            return CancelReason.TASK_STOP;
        }
        return CancelReason.PARENT_CANCELLED;
    }

    /**
     * 文件事件统一挂根会话：嵌套子 Agent 的父 sessionId 是 {@code sub_*}，
     * 不能作为文件列表的观察作用域。
     */
    private static String resolveRootSessionId(AgentContext parentContext) {
        if (parentContext == null) {
            return null;
        }
        return StringUtils.defaultIfBlank(
                SubAgentContextFactory.rootSessionId(parentContext),
                parentContext.fileScopeId());
    }

    /**
     * 打开子会话独立投影流（Phase 3）。
     * <p>
     * 只有开关开启、端口可用且拿到 Printer 时才算隔离成功；否则返回 null，
     * 调用方回退到旧的 SubAgentPrinter 透传父流行为。
     */
    private static Printer openIsolatedChildStream(AgentContext parentContext,
                                                   String childSessionId,
                                                   String childRequestId,
                                                   String prompt) {
        CuteRuntimeDependencies dependencies = parentContext == null
                ? null
                : parentContext.getRuntimeDependencies();
        if (dependencies == null || !dependencies.isSubAgentIsolatedSessionEnabled()) {
            return null;
        }
        SubAgentSessionStreamPort port = dependencies.getOptionalSubAgentSessionStreamPort();
        if (port == null) {
            log.warn("{} subagent isolated session port absent, fallback to parent passthrough childSessionId={}",
                    parentContext.getRequestId(), childSessionId);
            return null;
        }
        try {
            Printer printer = port.openChildSessionStream(
                    childSessionId,
                    parentContext.getUserId(),
                    childRequestId,
                    prompt,
                    parentContext.getAgentType());
            if (printer == null) {
                log.warn("{} open child session stream returned null, fallback childSessionId={}",
                        parentContext.getRequestId(), childSessionId);
            }
            return printer;
        } catch (Exception e) {
            log.error("{} open child session stream failed childSessionId={}, fallback",
                    parentContext.getRequestId(), childSessionId, e);
            return null;
        }
    }

    /**
     * 关闭子会话投影流。仅隔离路径调用；异常不影响主流程。
     */
    private static void closeIsolatedChildStream(AgentContext parentContext,
                                                 String childSessionId,
                                                 Printer isolatedChildPrinter) {
        if (isolatedChildPrinter == null) {
            return;
        }
        CuteRuntimeDependencies dependencies = parentContext == null
                ? null
                : parentContext.getRuntimeDependencies();
        SubAgentSessionStreamPort port = dependencies == null
                ? null
                : dependencies.getOptionalSubAgentSessionStreamPort();
        if (port == null) {
            return;
        }
        try {
            port.closeChildSessionStream(childSessionId, isolatedChildPrinter);
        } catch (Exception e) {
            log.warn("{} close child session stream failed childSessionId={}: {}",
                    parentContext == null ? "-" : parentContext.getRequestId(),
                    childSessionId, e.getMessage());
        }
    }

    /**
     * 父流子代理摘要帧（{@code subagent_start} / {@code subagent_end}）。
     * 无论隔离流是否可用都下发，复用既有 messageType 通道，不造新协议；
     * 帧内容自包含，不依赖子会话流。
     */
    private static void emitParentSubAgentFrame(AgentContext parentContext,
                                                String messageType,
                                                String childSessionId,
                                                String childRequestId,
                                                String parentToolUseId,
                                                String agentId,
                                                String agentType,
                                                String description,
                                                String status,
                                                String summary) {
        Printer parentPrinter = parentContext == null ? null : parentContext.getPrinter();
        if (parentPrinter == null) {
            return;
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("delegationId", agentId);
            payload.put("childSessionId", childSessionId);
            payload.put("childRequestId", childRequestId);
            payload.put("parentToolCallId", parentToolUseId);
            payload.put("subAgentId", agentId);
            payload.put("subagentType", agentType);
            payload.put("description", description);
            payload.put("status", status);
            if (summary != null) {
                payload.put("summary", summary);
            }
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put(SubAgentPrinter.KEY_PARENT_TOOL_USE_ID, parentToolUseId);
            extra.put(SubAgentPrinter.KEY_SUB_AGENT_ID, agentId);
            extra.put(SubAgentPrinter.KEY_SUB_AGENT_TYPE, agentType);
            extra.put("childSessionId", childSessionId);
            extra.put("childRequestId", childRequestId);
            parentPrinter.send(null, messageType, payload, extra, null, true);
        } catch (Exception e) {
            log.debug("{} emit {} skipped id={}: {}",
                    parentContext.getRequestId(), messageType, agentId, e.getMessage());
        }
    }

    /**
     * 把「父卡 → 子会话」的派发边写成账本事实。
     * <p>必须在 child run 启动前调用：子 Agent 运行期间父卡的 {@code toolResult} 仍为空，
     * 回放只能靠结构化身份列还原卡片，否则刷新/重连后就是「历史身份缺失」。
     * fail-open：身份只服务展示，任何失败都不能阻断子 Agent 启动。</p>
     */
    private static void bindParentChildIdentity(AgentContext parentContext,
                                                String parentToolUseId,
                                                String childSessionId,
                                                String childRequestId) {
        if (parentContext == null
                || StringUtils.isBlank(parentToolUseId)
                || StringUtils.isBlank(childSessionId)) {
            return;
        }
        Long parentRunId = parentContext.getAgentRunState() == null
                ? null
                : parentContext.getAgentRunState().getRunId();
        if (parentRunId == null) {
            log.warn("{} subagent child identity skipped: parent runId absent toolCallId={} childSessionId={}",
                    parentContext.getRequestId(), parentToolUseId, childSessionId);
            return;
        }
        try {
            parentContext.getExecutionRecorder().bindSubAgentChildIdentity(
                    parentRunId, parentToolUseId, childSessionId, childRequestId);
        } catch (Exception e) {
            log.warn("{} subagent child identity bind failed toolCallId={} childSessionId={}: {}",
                    parentContext.getRequestId(), parentToolUseId, childSessionId, e.getMessage());
        }
    }

    /**
     * 确保子会话身份行已落库（幂等）。端口缺失时降级放行并告警，不阻断子 Agent。
     *
     * @return true 表示可以继续启动 child run
     */
    private static boolean ensureChildSessionPersisted(AgentContext parentContext,
                                                       String childSessionId,
                                                       String description,
                                                       SubAgentDefinition definition) {
        SubAgentSessionPort port = parentContext == null || parentContext.getRuntimeDependencies() == null
                ? null
                : parentContext.getRuntimeDependencies().getOptionalSubAgentSessionPort();
        if (port == null) {
            log.warn("{} subagent child session port absent, skip persist childSessionId={}",
                    parentContext == null ? "-" : parentContext.getRequestId(), childSessionId);
            return true;
        }
        String title = StringUtils.defaultIfBlank(description,
                definition == null ? null : definition.getAgentType());
        try {
            port.ensureChildSession(SubAgentSessionIdentity.builder()
                    .childSessionId(childSessionId)
                    .parentSessionId(parentContext.getSessionId())
                    .userId(parentContext.getUserId())
                    .title(title)
                    .subAgentType(definition == null ? null : definition.getAgentType())
                    .build());
            return true;
        } catch (Exception e) {
            log.error("{} subagent child session persist failed childSessionId={} parentSessionId={}",
                    parentContext.getRequestId(), childSessionId, parentContext.getSessionId(), e);
            return false;
        }
    }

    private void hydrateAgentState(AgentContext childContext) {
        if (childContext == null) {
            return;
        }
        try {
            if (workspaceReadStateStore != null) {
                workspaceReadStateStore.hydrate(childContext);
            }
        } catch (Exception e) {
            log.warn("{} subagent hydrate workspace read-state failed: {}",
                    childContext.getRequestId(), e.getMessage());
        }
        try {
            if (cuteUiCatalogLoadStateStore != null) {
                cuteUiCatalogLoadStateStore.hydrate(childContext);
            }
        } catch (Exception e) {
            log.warn("{} subagent hydrate OpenUI catalog load-state failed: {}",
                    childContext.getRequestId(), e.getMessage());
        }
        try {
            if (skillViewLoadStateStore != null) {
                skillViewLoadStateStore.hydrate(childContext);
            }
        } catch (Exception e) {
            log.warn("{} subagent hydrate skill-view load-state failed: {}",
                    childContext.getRequestId(), e.getMessage());
        }
    }

    private void persistAgentState(AgentContext childContext) {
        if (childContext == null) {
            return;
        }
        try {
            // 空快照必须交给 store：它会删除上一轮遗留的 sidecar，
            // 在这里提前 return 等于让旧文件活到下一次 hydrate。
            if (workspaceReadStateStore != null) {
                workspaceReadStateStore.persist(childContext);
            }
        } catch (Exception e) {
            log.warn("{} subagent persist workspace read-state failed: {}",
                    childContext.getRequestId(), e.getMessage());
        }
        try {
            if (cuteUiCatalogLoadStateStore != null) {
                cuteUiCatalogLoadStateStore.persist(
                        childContext, childContext.getLoadedCuteUiCatalogVersion());
            }
        } catch (Exception e) {
            log.warn("{} subagent persist OpenUI catalog load-state failed: {}",
                    childContext.getRequestId(), e.getMessage());
        }
        try {
            if (skillViewLoadStateStore != null) {
                skillViewLoadStateStore.persist(childContext);
            }
        } catch (Exception e) {
            log.warn("{} subagent persist skill-view load-state failed: {}",
                    childContext.getRequestId(), e.getMessage());
        }
    }

    /**
     * 子 Agent 工作记忆落库。
     * <p>
     * 作用域键是 <b>childSessionId</b>，scope 为 {@code main}：
     * {@link #hasPersistedMemory} / resume 分支都按同一子会话寻址。
     * 子会话自己的 ledger run 与 working_memory 行使用相同会话键。
     *
     * @return true 若成功写入至少一条投影
     */
    private boolean persistSubWorkingMemory(AgentContext childContext,
                                            AgentContext parentContext,
                                            ReactImplAgent agent,
                                            SubAgentDefinition definition) {
        if (sessionWorkingMemoryService == null || childContext == null || agent == null) {
            log.warn("{} skip persist sub WM: service/agent missing scope={}",
                    childContext == null ? "-" : childContext.getRequestId(),
                    childContext == null ? "-" : childContext.resolveMemoryScope());
            return false;
        }
        // 记忆键统一为 (childSessionId, main)：子会话是独立会话，不该把记忆写进父会话名下。
        // 模式 1（父派发）与模式 2（用户直聊）读写同一份记忆，这正是「同一个会话两种驱动方式」。
        String workingMemorySessionId = childContext.getSessionId();
        try {
            List<Message> delta = agent.exportWorkingMemoryDelta();
            List<Message> all = agent.getMemory() == null ? null : agent.getMemory().getMessages();
            if (all == null || all.isEmpty()) {
                log.info("{} skip persist sub WM empty memory scope={} agentId={}",
                        childContext.getRequestId(), childContext.resolveMemoryScope(),
                        childContext.getSubAgentId());
                return false;
            }
            if (delta == null || delta.isEmpty()) {
                // 每个 step 已在边界增量落库（compact 也会自行替换投影），
                // 结束时不再整轮重写，避免把增量 turn 反复作废。
                childContext.setWorkingMemoryMessages(new ArrayList<>(all));
                settleConsumedInboxItems(childContext);
                log.info("{} sub working memory already persisted scope={} msgs={} requestId={}",
                        childContext.getRequestId(), childContext.resolveMemoryScope(), all.size(),
                        memoryTurnRequestId(childContext));
                return true;
            }
            Long runId = childContext.getAgentRunState() == null
                    ? null
                    : childContext.getAgentRunState().getRunId();
            String memoryRequestId = memoryTurnRequestId(childContext);
            String entry = "sub_" + StringUtils.defaultIfBlank(
                    definition == null ? null : definition.getAgentType(), "agent");
            String scope = childContext.resolveMemoryScope();
            boolean persisted = sessionWorkingMemoryService.appendTurnMessages(
                    workingMemorySessionId,
                    scope,
                    memoryRequestId,
                    runId,
                    entry,
                    delta);
            if (!persisted) {
                releaseInboxClaims(childContext);
                return false;
            }
            log.info("{} persisted sub working memory scope={} msgs={} requestId={} persistOk=true",
                    childContext.getRequestId(), scope, delta.size(), memoryRequestId);
            // 推进已落库前缀：同一 run 内多次调用（收尾轮）只追加新增消息，不重复写。
            childContext.setWorkingMemoryMessages(new ArrayList<>(all));
            settleConsumedInboxItems(childContext);
            return true;
        } catch (Exception e) {
            releaseInboxClaims(childContext);
            log.warn("{} persist sub working memory failed persistOk=false: {}",
                    childContext.getRequestId(), e.getMessage());
            return false;
        }
    }

    private static void settleConsumedInboxItems(AgentContext childContext) {
        SessionInboxPort inbox = childContext == null ? null : childContext.sessionInboxPort();
        if (inbox == null) {
            return;
        }
        Set<Long> consumedIds = childContext.control().drainConsumedInboxItemIds();
        if (consumedIds.isEmpty()) {
            return;
        }
        try {
            int acked = inbox.ackDelivered(
                    childContext.getSessionId(), consumedIds, childContext.getRequestId());
            if (acked < consumedIds.size()) {
                log.warn("{} subagent inbox ack incomplete expected={} acked={}",
                        childContext.getRequestId(), consumedIds.size(), acked);
                releaseInboxClaims(childContext);
            }
        } catch (Exception e) {
            log.warn("{} subagent inbox ack failed expected={}",
                    childContext.getRequestId(), consumedIds.size(), e);
            releaseInboxClaims(childContext);
        }
    }

    /**
     * 工作记忆轮次键必须是「逻辑 run 唯一」而不是稳定的 childRequestId：
     * 后者用于流/账本身份，多次 wake 复用同一值时 persistTurn 会把后续轮次当重复幂等跳过。
     */
    private static String memoryTurnRequestId(AgentContext childContext) {
        Long runId = childContext.getAgentRunState() == null
                ? null
                : childContext.getAgentRunState().getRunId();
        return runId == null
                ? childContext.getRequestId()
                : childContext.getRequestId() + ":run:" + runId;
    }

    private static void releaseInboxClaims(AgentContext childContext) {
        SessionInboxPort inbox = childContext == null ? null : childContext.sessionInboxPort();
        if (inbox == null) {
            return;
        }
        try {
            inbox.releaseClaimsForRetry(
                    childContext.getSessionId(),
                    childContext.getRequestId(),
                    null,
                    "SUBAGENT_INBOX_DELIVERY_FAILED",
                    "子 Agent Inbox 消息未成功投递");
        } catch (Exception e) {
            log.warn("{} subagent inbox claim release failed", childContext.getRequestId(), e);
        }
    }

    /**
     * 是否仍有同 agentId 的后台任务在跑。
     * <p>mailbox 占位由调用方 {@code tryMarkActive} 原子取得，这里不能再查 active——
     * 那会把当前这次运行自己误判成「仍在运行」。</p>
     */
    private static boolean isSubAgentStillRunning(AgentContext parent,
                                                  String agentId,
                                                  String excludeTaskId) {
        if (StringUtils.isBlank(agentId)) {
            return false;
        }
        RuntimeBackgroundTaskRegistry registry = parent == null ? null : parent.sessionControl().getBackgroundTasks();
        if (registry == null) {
            return false;
        }
        for (RuntimeBackgroundTask task : registry.listRunning()) {
            if (task == null
                    || !agentId.equals(StringUtils.trimToEmpty(task.getAgentId()))) {
                continue;
            }
            if (excludeTaskId != null && excludeTaskId.equals(task.getId())) {
                continue;
            }
            return true;
        }
        return false;
    }

    private static boolean isThinkFailed(ReactImplAgent agent, String runResult) {
        if (agent != null && agent.getState() == AgentState.ERROR) {
            return true;
        }
        return StringUtils.isNotBlank(runResult) && runResult.startsWith("Terminated: LLM think failed");
    }

    private static String extractThinkFailedReason(String runResult) {
        if (StringUtils.isBlank(runResult)) {
            return "unknown";
        }
        String prefix = "Terminated: LLM think failed:";
        if (runResult.startsWith(prefix)) {
            return runResult.substring(prefix.length()).trim();
        }
        return runResult.trim();
    }

    private static String buildResumeHintContent(String head, String agentId, boolean memoryPersisted) {
        StringBuilder sb = new StringBuilder();
        if (StringUtils.isNotBlank(head)) {
            sb.append(head.trim());
        }
        if (!memoryPersisted) {
            sb.append("\n\n工作记忆未成功落库，当前无法通过 send_message 续跑；请重新调用 agent。");
            return sb.toString();
        }
        sb.append("\n\n请使用 send_message(to=\"")
                .append(StringUtils.defaultString(agentId))
                .append("\", message=…) 唤醒该子 Agent 继续任务");
        sb.append("（工作记忆已保存）。");
        return sb.toString();
    }

    /**
     * 子 Agent 与主 Agent 共用终答收口协议，但不结束父 run。
     * 子上下文共享 artifact registry，因此只挑出当前子 Agent 实际调用过的工具产物。
     */
    private static String emitSubAgentFinalReply(
            AgentContext childContext,
            ReactImplAgent agent,
            String content
    ) {
        String fallback = StringUtils.defaultString(content);
        if (childContext == null
                || childContext.getPrinter() == null
                || StringUtils.isBlank(childContext.getParentToolUseId())) {
            return fallback;
        }
        try {
            List<ToolArtifactBinding> visibleArtifacts = collectSubAgentVisibleArtifacts(childContext, agent);
            TaskSummaryResult result = TaskSummaryArtifactProtocol.resolveForDelivery(
                    fallback,
                    visibleArtifacts
            );
            String summary = StringUtils.defaultString(result.getTaskSummary());
            childContext.getPrinter().send(
                    "result",
                    TaskSummaryArtifactProtocol.toEventPayload(result, visibleArtifacts)
            );
            return summary;
        } catch (Exception e) {
            log.debug("subagent final reply skipped id={}: {}", childContext.getSubAgentId(), e.getMessage());
            return fallback;
        }
    }

    private static List<ToolArtifactBinding> collectSubAgentVisibleArtifacts(
            AgentContext childContext,
            ReactImplAgent agent
    ) {
        if (childContext == null || agent == null || agent.getMemory() == null
                || agent.getMemory().getMessages() == null) {
            return List.of();
        }

        Set<String> toolCallIds = new LinkedHashSet<>();
        for (Message message : agent.getMemory().getMessages()) {
            if (message == null || message.getToolCalls() == null) {
                continue;
            }
            for (ToolCall toolCall : message.getToolCalls()) {
                if (toolCall != null && StringUtils.isNotBlank(toolCall.getId())) {
                    toolCallIds.add(toolCall.getId());
                }
            }
        }
        if (toolCallIds.isEmpty()) {
            return List.of();
        }

        Set<ToolArtifactBinding> bindings = new LinkedHashSet<>();
        for (String toolCallId : toolCallIds) {
            for (ToolArtifactBinding binding : childContext.getArtifactBindingsByToolCallId(toolCallId)) {
                if (binding != null && !binding.isInternalFile() && binding.getFile() != null) {
                    bindings.add(binding);
                }
            }
        }
        return new ArrayList<>(bindings);
    }

    private static void emitSubAgentProgress(AgentContext childContext,
                                             String agentId,
                                             String agentType,
                                             String description,
                                             long startMs,
                                             AtomicBoolean finished) {
        if (finished.get() || childContext == null || childContext.getPrinter() == null) {
            return;
        }
        if (childContext.isRunCancelled()) {
            return;
        }
        try {
            java.util.Map<String, Object> payload = new java.util.LinkedHashMap<>();
            // 与前端 agentRuntime 契约对齐：kind=heartbeat|text|line
            payload.put("kind", "heartbeat");
            payload.put("phase", "working");
            payload.put("agentId", agentId);
            payload.put("agentType", agentType);
            payload.put("description", description);
            payload.put("elapsedMs", System.currentTimeMillis() - startMs);
            payload.put("status", "running");
            // parentToolUseId / subAgent* 由 SubAgentPrinter 自动注入
            childContext.getPrinter().send("subagent_progress", payload);
        } catch (Exception e) {
            log.debug("subagent progress heartbeat skipped id={}: {}", agentId, e.getMessage());
        }
    }

    private static String resolveParentToolUseId(AgentContext parent) {
        if (parent == null || parent.getCurrentToolArtifactSource() == null) {
            return null;
        }
        return StringUtils.trimToNull(parent.getCurrentToolArtifactSource().getToolCallId());
    }

    /**
     * 父 run 在子 Agent 启动前已经取消时，不能再启动子 Agent，但必须留下
     * 一条可查询的 STOPPED 子 run，避免调用方只看到一个没有账本的失败结果。
     */
    private void recordCancelledBeforeStart(AgentContext parentContext,
                                            String description,
                                            String prompt,
                                            SubAgentDefinition definition,
                                            String agentId,
                                            String childSessionId,
                                            RunCancellation cancellationOverride) {
        try {
            ToolCollection parentTools = parentContext.getSubAgentToolCollection() != null
                    ? parentContext.getSubAgentToolCollection()
                    : parentContext.getToolCollection();
            ToolCollection childTools = SubAgentToolFilter.filter(
                    parentTools,
                    definition,
                    SubAgentContextFactory.childDelegationDepth(parentContext));
            AgentContext childContext = SubAgentContextFactory.create(
                    parentContext, prompt, description, childTools, agentId,
                    definition.getAgentType(), resolveParentToolUseId(parentContext), null, null);
            if (cancellationOverride != null) {
                childContext.control().bindCancellation(cancellationOverride);
            }
            ExecutionLedgerRunSupport.initializeSubAgentRun(
                    childContext.getExecutionRecorder(),
                    childContext,
                    ExecutionLedgerConstants.ENTRY_AGENT_SUBAGENT,
                    prompt
            );
            ExecutionLedgerRunSupport.finishRun(
                    childContext,
                    ExecutionLedgerConstants.STATUS_STOPPED,
                    null,
                    "USER_CANCELLED",
                    "父 run 已停止，取消子 Agent 启动"
            );
        } catch (RuntimeException e) {
            log.warn("{} persist cancelled subagent run failed id={} childSessionId={}",
                    parentContext == null ? null : parentContext.getRequestId(),
                    agentId,
                    childSessionId,
                    e);
        }
    }

    private static int countToolUses(ReactImplAgent agent) {
        if (agent.getMemory() == null || agent.getMemory().getMessages() == null) {
            return 0;
        }
        int count = 0;
        for (Message message : agent.getMemory().getMessages()) {
            if (message != null && message.getRole() == RoleType.TOOL) {
                count++;
            }
        }
        return count;
    }

    private static SubAgentResult failed(String agentId,
                                         String childSessionId,
                                         SubAgentDefinition definition,
                                         String description,
                                         String prompt,
                                         long start,
                                         String errorMsg) {
        return failed(agentId, childSessionId, definition, description, prompt, start,
                errorMsg, "", null, null);
    }

    private static SubAgentResult failed(String agentId,
                                         String childSessionId,
                                         SubAgentDefinition definition,
                                         String description,
                                         String prompt,
                                         long start,
                                         String errorMsg,
                                         String content,
                                         Boolean memoryPersisted,
                                         String childRequestId) {
        return failed(agentId, childSessionId, definition, description, prompt, start,
                errorMsg, content, memoryPersisted, childRequestId, null);
    }

    private static SubAgentResult failed(String agentId,
                                         String childSessionId,
                                         SubAgentDefinition definition,
                                         String description,
                                         String prompt,
                                         long start,
                                         String errorMsg,
                                         String content,
                                         Boolean memoryPersisted,
                                         String childRequestId,
                                         Integer totalTokens) {
        return SubAgentResult.builder()
                .status(SubAgentResult.STATUS_FAILED)
                .agentCreated(StringUtils.isNotBlank(agentId))
                .resumable(Boolean.TRUE.equals(memoryPersisted))
                .agentId(agentId)
                .childSessionId(childSessionId)
                .childRequestId(childRequestId)
                .agentType(definition == null ? null : definition.getAgentType())
                .description(description)
                .prompt(prompt)
                .content(StringUtils.defaultString(content))
                .totalToolUseCount(0)
                .totalDurationMs(System.currentTimeMillis() - start)
                .totalTokens(totalTokens)
                .errorMsg(errorMsg)
                .memoryPersisted(memoryPersisted)
                .build();
    }

    private static SubAgentResult stopped(String agentId,
                                          String childSessionId,
                                          SubAgentDefinition definition,
                                          String description,
                                          String prompt,
                                          long start,
                                          String content,
                                          int toolUseCount,
                                          Boolean memoryPersisted,
                                          String childRequestId,
                                          CancelReason reason,
                                          Integer totalTokens) {
        CancelReason resolvedReason = reason == null ? CancelReason.PARENT_CANCELLED : reason;
        return SubAgentResult.builder()
                .status(SubAgentResult.STATUS_STOPPED)
                .agentCreated(StringUtils.isNotBlank(agentId))
                .resumable(Boolean.TRUE.equals(memoryPersisted))
                .retryable(false)
                .errorCode(resolvedReason.errorCode())
                .agentId(agentId)
                .childSessionId(childSessionId)
                .childRequestId(childRequestId)
                .agentType(definition == null ? null : definition.getAgentType())
                .description(description)
                .prompt(prompt)
                .content(StringUtils.defaultString(content))
                .totalToolUseCount(toolUseCount)
                .totalDurationMs(System.currentTimeMillis() - start)
                .totalTokens(totalTokens)
                .errorMsg(resolvedReason.message())
                .memoryPersisted(memoryPersisted)
                .build();
    }

    private static SubAgentResult failedExistingAgent(String agentId,
                                                      String childSessionId,
                                                      SubAgentDefinition definition,
                                                      String description,
                                                      String prompt,
                                                      long start,
                                                      String errorMsg,
                                                      String errorCode,
                                                      boolean retryable,
                                                      boolean resumable,
                                                      Boolean memoryPersisted,
                                                      String childRequestId) {
        return SubAgentResult.builder()
                .status(SubAgentResult.STATUS_FAILED)
                .agentCreated(StringUtils.isNotBlank(agentId))
                .resumable(resumable)
                .retryable(retryable)
                .errorCode(errorCode)
                .agentId(agentId)
                .childSessionId(childSessionId)
                .childRequestId(childRequestId)
                .agentType(definition == null ? null : definition.getAgentType())
                .description(description)
                .prompt(prompt)
                .content("")
                .totalToolUseCount(0)
                .totalDurationMs(System.currentTimeMillis() - start)
                .errorMsg(errorMsg)
                .memoryPersisted(memoryPersisted)
                .build();
    }

    private static SubAgentResult failedBeforeAgentCreated(SubAgentDefinition definition,
                                                           String description,
                                                           String prompt,
                                                           long start,
                                                           String errorMsg,
                                                           String errorCode,
                                                           boolean retryable) {
        return SubAgentResult.builder()
                .status(SubAgentResult.STATUS_FAILED)
                .agentCreated(false)
                .resumable(false)
                .retryable(retryable)
                .errorCode(errorCode)
                .agentType(definition == null ? null : definition.getAgentType())
                .description(description)
                .prompt(prompt)
                .content("")
                .totalToolUseCount(0)
                .totalDurationMs(System.currentTimeMillis() - start)
                .errorMsg(errorMsg)
                .build();
    }

    private static SubAgentResult waiting(String agentId,
                                          String childSessionId,
                                          SubAgentDefinition definition,
                                          String description,
                                          String prompt,
                                          long start,
                                          String reason,
                                          String childRequestId,
                                          String errorCode,
                                          boolean resumable) {
        return SubAgentResult.builder()
                .status(SubAgentResult.STATUS_WAITING)
                .agentCreated(StringUtils.isNotBlank(agentId))
                .resumable(resumable && StringUtils.isNotBlank(agentId))
                .errorCode(errorCode)
                .agentId(agentId)
                .childSessionId(childSessionId)
                .childRequestId(childRequestId)
                .agentType(definition == null ? null : definition.getAgentType())
                .description(description)
                .prompt(prompt)
                .content("")
                .totalToolUseCount(0)
                .totalDurationMs(System.currentTimeMillis() - start)
                .errorMsg(reason)
                .memoryPersisted(false)
                .build();
    }
}
