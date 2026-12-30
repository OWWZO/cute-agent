package org.wwz.ai.domain.agent.service.execute.support;

import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.cancel.ActiveAgentRunRegistry;
import org.wwz.ai.domain.agent.runtime.cancel.SessionControl;
import org.wwz.ai.domain.agent.runtime.capability.SessionCapabilityService;
import org.wwz.ai.domain.agent.runtime.budget.RunBudget;
import org.wwz.ai.domain.agent.runtime.budget.RunBudgetSettings;
import org.wwz.ai.domain.agent.runtime.command.AgentExecutionCommand;
import org.wwz.ai.domain.agent.runtime.command.AgentExecutionFile;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.planmode.IPlanApprovalRepository;
import org.wwz.ai.domain.agent.runtime.planmode.PlanArtifactStore;
import org.wwz.ai.domain.agent.runtime.printer.Printer;
import org.wwz.ai.domain.agent.runtime.subagent.BackgroundSubAgentExecutor;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentResult;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentDefinition;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRegistry;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTaskRegistry;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionBackgroundTaskHub;
import org.wwz.ai.domain.agent.runtime.tasklist.TasklistPersistencePort;
import org.wwz.ai.domain.agent.runtime.tool.factory.AgentToolCollectionFactory;
import org.wwz.ai.domain.agent.runtime.tool.common.cuteui.CuteUiCatalogLoadStateStore;
import org.wwz.ai.domain.agent.runtime.tool.state.SkillViewLoadStateStore;
import org.wwz.ai.domain.agent.runtime.tool.workspace.AssetPlaceholderExpander;
import org.wwz.ai.domain.agent.runtime.tool.workspace.MaterializedSessionFile;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceSessionFileMaterializer;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadStateStore;
import org.wwz.ai.domain.agent.runtime.util.DateUtil;
import org.wwz.ai.domain.agent.runtime.enums.AgentType;
import org.wwz.ai.domain.agent.runtime.prompt.AgentExecutionRole;
import org.wwz.ai.domain.agent.runtime.prompt.AgentPrompt;
import org.wwz.ai.domain.agent.runtime.prompt.PromptAssembler;
import org.wwz.ai.domain.agent.ledger.AgentExecutionRecorder;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerRunSupport;
import org.wwz.ai.domain.agent.memory.ltm.LtmRuntimeBootstrap;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * React / PlanSolve 共用的 AgentContext 装配体。
 * <p>
 * 两条链路各有自己的 PrepareAgentContextNode（wrench 策略树要求节点绑定各自的
 * DynamicContext 泛型），但「从请求翻译出运行时上下文」这一段是逐字相同的：
 * 字段映射、附件物化、workspace read-state hydrate、resume plan mode 恢复、
 * ledger run 初始化、活动 run 绑定。差异只剩三处，全部由参数显式传入：
 * 入口标识、工具集合构造入口、以及 PlanSolve 额外的主/子工具池分流。
 */
@Slf4j
@Component
public class PrepareAgentContextAssembly {

    @Resource
    private AgentExecutionRecorder agentExecutionRecorder;

    @Resource
    private SessionCapabilityService sessionCapabilityService;

    @Resource
    private AgentToolCollectionFactory agentToolCollectionFactory;

    @Resource
    private WorkspaceService workspaceService;

    @Resource
    private WorkspaceSessionFileMaterializer workspaceSessionFileMaterializer;

    @Resource
    private WorkspaceReadStateStore workspaceReadStateStore;

    @Resource
    private CuteUiCatalogLoadStateStore cuteUiCatalogLoadStateStore;

    @Resource
    private SkillViewLoadStateStore skillViewLoadStateStore;

    @Resource
    private CuteRuntimeDependencies cuteRuntimeDependencies;

    @Resource
    private ActiveAgentRunRegistry activeAgentRunRegistry;

    @Resource
    private IPlanApprovalRepository planApprovalRepository;

    @Resource
    private PlanArtifactStore planArtifactStore;

    @Resource
    private TasklistPersistencePort tasklistPersistencePort;

    @Resource
    private IExecutionLedgerReadRepository executionLedgerReadRepository;

    /**
     * 工具池形态。与「用哪个工厂入口」是两个关注点，故不用一个布尔同时表达。
     */
    public enum ToolScope {
        /** 单池：主代理直接用它。 */
        SINGLE,
        /** 主池按白名单过滤，全量池留给派生子 Agent 时筛选。 */
        PLAN_SOLVE_MAIN_AND_SUB
    }

    /**
     * 装配结果：AgentContext 加上 resume 结论（PlanSolve 据此判定是否自动进入 plan mode）。
     */
    public record Assembled(AgentContext context, boolean resumedApprovedPlan) {
    }

    /**
     * 两条链路的差异点：入口标识与工具池构造方式。
     *
     * @param entryAgent  ledger run 的 entryAgent（ENTRY_AGENT_REACT / ENTRY_AGENT_PLAN_SOLVE）
     * @param toolScope   工具池形态：React 单池，PlanSolve 分流主/子池
     */
    public Assembled assemble(AgentExecutionCommand request,
                              Printer printer,
                              String entryAgent,
                              ToolScope toolScope) {
        var disabled = sessionCapabilityService.loadDisabled(request.getSessionId());
        AgentContext agentContext = AgentContext.builder()
                .requestId(request.getRequestId())
                .sessionId(request.getSessionId())
                .rootSessionId(request.getSessionId())
                .userId(request.getUserId())
                .triggerSource(StringUtils.defaultIfBlank(
                        request.getTriggerSource(), ExecutionLedgerConstants.TRIGGER_SOURCE_USER))
                .claimedInboxItems(request.getClaimedInboxItems())
                .printer(printer)
                .query(request.getQuery())
                .task("")
                .model(request.getModel())
                .thinking(request.getThinking())
                .thinkingEffort(request.getThinkingEffort())
                .disabledSkillNames(disabled.skills())
                .disabledMcpIds(disabled.mcps())
                .dateInfo(DateUtil.CurrentDateInfo())
                .workspaceRoot(resolveWorkspaceRoot(request))
                .cwd(resolveSessionCwd(request.getSessionId()))
                .supportsImage(resolveSupportsImage(request.getModel()))
                .basePrompt(request.getBasePrompt())
                .workingMemoryMessages(request.getWorkingMemoryMessages())
                .agentType(request.getAgentType())
                .isStream(Objects.nonNull(request.getIsStream()) ? request.getIsStream() : false)
                .executionRecorder(agentExecutionRecorder)
                .runtimeDependencies(cuteRuntimeDependencies)
                .build();

        attachRunBudget(agentContext);
        hydrateActiveSubAgentTask(agentContext);
        materializeSessionFiles(agentContext, request.getSessionFiles());
        hydrateSessionState(agentContext);
        boolean resumedApprovedPlan = restoreResumePlanMode(agentContext, request);
        LtmRuntimeBootstrap.bootstrap(agentContext, request);

        // 运行账本记录本轮执行事实；working memory 只在本轮结束后作为下一轮 prompt 投影，
        // 因此这里初始化 run 但不把历史消息重新写入旧 message/transcript 主账本。
        // 先初始化 run，再装配工具，保证后续工具调用从一开始就能关联到同一个 ledger run。
        ExecutionLedgerRunSupport.initializeRun(
                agentExecutionRecorder,
                agentContext,
                request,
                entryAgent
        );
        bindTools(agentContext, request, toolScope);
        bindResolvedSystemPrompt(agentContext, request);
        bindActiveRunIfPresent(agentContext);
        return new Assembled(agentContext, resumedApprovedPlan);
    }

    private boolean resolveSupportsImage(String modelRef) {
        if (cuteRuntimeDependencies == null) {
            return false;
        }
        try {
            var settings = cuteRuntimeDependencies.resolveLlmSettings(modelRef);
            return settings != null && settings.isSupportsImage();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 挂载 run 级预算。
     *
     * <p>这里必须早于 {@code bindTools} 与 {@code hydrateActiveSubAgentTask}：
     * 工具执行前要看预算门禁，直聊子会话绑定逻辑也可能立刻开始收尾轮。</p>
     *
     * <p>预算实例只在这里创建一次；子 Agent 由
     * {@code SubAgentContextFactory} 直接继承父实例，不再各自创建。</p>
     */
    private void attachRunBudget(AgentContext agentContext) {
        if (agentContext == null || cuteRuntimeDependencies == null) {
            return;
        }
        RunBudgetSettings settings = cuteRuntimeDependencies.getRunBudgetSettings();
        RunBudget budget = settings == null ? null : settings.toRunBudget();
        if (budget != null) {
            agentContext.setRunBudget(budget);
        }
    }

    /**
     * 在 Agent 构造前一次性确定 system 提示词。
     *
     * <p>工具的可用性在这里已经确定，因此可以选择正确的角色、能力块和输出协议。
     * 后续 Agent 构造只做规范化与冻结，不再先写默认提示词再覆盖。</p>
     */
    private void bindResolvedSystemPrompt(AgentContext context, AgentExecutionCommand request) {
        if (context == null || request == null) {
            return;
        }
        String snapshot = StringUtils.trimToNull(request.getPromptSnapshot());
        if (snapshot != null) {
            context.setResolvedSystemPrompt(AgentPrompt.ensureUserFacingReplyContract(snapshot));
            return;
        }

        SubAgentRegistry registry = context.getRuntimeDependencies() == null
                ? null
                : context.getRuntimeDependencies().getOptionalSubAgentRegistry();
        if (context.isSubAgent()) {
            String agentKey = StringUtils.defaultIfBlank(
                    context.getSubAgentType(), SubAgentRegistry.TYPE_GENERAL_PURPOSE);
            SubAgentDefinition definition = registry == null
                    ? null
                    : registry.find(agentKey).orElse(null);
            context.setResolvedSystemPrompt(PromptAssembler.assembleForContext(
                    context,
                    AgentExecutionRole.WORKER,
                    agentKey,
                    definition == null ? null : definition.getSystemPrompt(),
                    null).systemPrompt());
            return;
        }

        if (AgentType.PLAN_SOLVE.getValue().equals(request.getAgentType())) {
            String workerCatalog = registry == null
                    ? null
                    : PromptAssembler.formatWorkerCatalog(registry.list());
            context.setResolvedSystemPrompt(PromptAssembler.assembleForContext(
                    context,
                    AgentExecutionRole.COORDINATOR,
                    null,
                    null,
                    workerCatalog).systemPrompt());
            return;
        }

        String agentKey = StringUtils.defaultIfBlank(
                request.getMainAgentKey(), SubAgentRegistry.TYPE_GENERAL_PURPOSE);
        SubAgentDefinition definition = registry == null
                ? null
                : registry.find(agentKey).orElse(null);
        context.setResolvedSystemPrompt(PromptAssembler.assembleForContext(
                context,
                AgentExecutionRole.MAIN,
                agentKey,
                definition == null ? null : definition.getSystemPrompt(),
                null).systemPrompt());
    }

    /**
     * 直聊子会话时，如果有活跃逻辑任务，必须沿用原树身份和父回传目标；
     * 没有活跃任务则保持 rootSessionId=自身会话，作为新的本地树根。
     */
    private void hydrateActiveSubAgentTask(AgentContext context) {
        if (context == null || tasklistPersistencePort == null
                || StringUtils.isBlank(context.getSessionId())) {
            return;
        }
        Optional<RuntimeBackgroundTask> activeTask;
        try {
            activeTask = tasklistPersistencePort
                    .findActiveBackgroundTaskByChildSessionId(context.getSessionId());
        } catch (Exception e) {
            // 查询失败不能阻断直聊；无活跃任务时本来就走本地普通 run。
            log.warn("hydrate active subagent task failed sessionId={}", context.getSessionId(), e);
            return;
        }
        // 绑定/收尾轮校验失败不能吞掉，否则失败任务会永远留在 WAITING。
        activeTask.ifPresent(task -> bindActiveSubAgentTask(context, task));
    }

    private void bindActiveSubAgentTask(AgentContext context, RuntimeBackgroundTask task) {
        if (task == null || StringUtils.isBlank(task.getAgentId())) {
            return;
        }
        RuntimeBackgroundTaskRegistry registry = SessionBackgroundTaskHub.getOrCreate(
                StringUtils.defaultIfBlank(task.getRootSessionId(), task.getParentSessionId()),
                tasklistPersistencePort);
        // WAITING 被用户直聊或自动唤醒时，都算同一个逻辑任务的收尾轮。
        // 已达到上限则先给父 Agent 一个失败终态，避免留下永远 WAITING 的孤儿。
        if (!registry.tryBeginClosingTurn(task.getId())) {
            failClosingTurnExhausted(task);
            throw new IllegalStateException("后台收尾轮数已达上限，子 Agent 已终止");
        }
        context.setSubAgentIdentity(
                task.getAgentId(),
                task.getAgentType(),
                context.getSessionId(),
                task.getParentToolUseId());
        context.setTreeIdentity(
                StringUtils.defaultIfBlank(task.getRootSessionId(), context.getSessionId()),
                task.getDelegationDepth() == null ? 0 : task.getDelegationDepth(),
                task.getParentAgentId(),
                task.getId());
        context.setSessionControl(new SessionControl().withBackgroundTasks(registry));
        context.setToolScopeApplied(Boolean.FALSE);
    }

    private void failClosingTurnExhausted(RuntimeBackgroundTask task) {
        SubAgentResult result = SubAgentResult.builder()
                .status(SubAgentResult.STATUS_FAILED)
                .agentCreated(true)
                .resumable(false)
                .retryable(false)
                .errorCode("CLOSING_TURN_LIMIT")
                .agentId(task.getAgentId())
                .agentType(task.getAgentType())
                .childSessionId(task.getChildSessionId())
                .description(task.getDescription())
                .prompt(task.getPrompt())
                .errorMsg("后台收尾轮数已达上限，子 Agent 已终止")
                .build();
        BackgroundSubAgentExecutor.failPersistedTask(
                task,
                result,
                cuteRuntimeDependencies,
                agentExecutionRecorder,
                executionLedgerReadRepository);
    }

    /**
     * 恢复续跑快照里的 plan mode 状态，并应用 ExitPlanMode 审批结论。
     *
     * @return 是否恢复到一个「已批准」的计划（PlanSolve 据此不再自动进入 plan mode）
     */
    private boolean restoreResumePlanMode(AgentContext agentContext, AgentExecutionCommand request) {
        if (agentContext == null || request == null || StringUtils.isBlank(request.getResumeContextJson())) {
            return false;
        }
        org.wwz.ai.domain.agent.runtime.askuser.UserQuestionResumeContext
                .fromJson(request.getResumeContextJson())
                .applyPlanModeTo(agentContext);
        return applyPlanApprovalDecision(agentContext, request);
    }

    private void bindTools(AgentContext agentContext, AgentExecutionCommand request, ToolScope toolScope) {
        ToolCollection toolCollection = toolScope == ToolScope.PLAN_SOLVE_MAIN_AND_SUB
                ? agentToolCollectionFactory.buildForPlanSolve(agentContext, request)
                : agentToolCollectionFactory.buildForReact(agentContext, request);
        if (toolScope != ToolScope.PLAN_SOLVE_MAIN_AND_SUB) {
            agentContext.setToolCollection(toolCollection);
            return;
        }
        // 主代理只看白名单工具；完整工具池留给派生子 Agent 时筛选。
        agentContext.setSubAgentToolCollection(toolCollection);
        agentContext.setToolCollection(agentToolCollectionFactory.filterForPlanSolveMain(toolCollection));
    }

    private boolean applyPlanApprovalDecision(AgentContext agentContext, AgentExecutionCommand request) {
        if (agentContext == null || request == null
                || StringUtils.isBlank(request.getResumeApprovalId())
                || planApprovalRepository == null) {
            return false;
        }
        var record = planApprovalRepository.findByApprovalId(request.getResumeApprovalId()).orElse(null);
        if (record == null || record.getDecision() == null) {
            return false;
        }
        var state = agentContext.requirePlanModeState();
        var decision = record.getDecision();
        if (decision.isApproved()) {
            String finalPlan = StringUtils.isNotBlank(decision.getEditedPlanContent())
                    ? decision.getEditedPlanContent()
                    : record.getPlanContent();
            String planFilePath = record.getPlanFilePath();
            if (planArtifactStore != null && StringUtils.isNotBlank(finalPlan)) {
                planFilePath = planArtifactStore.writePlan(agentContext.getSessionId(), finalPlan)
                        .orElse(planFilePath);
            }
            state.setPlan(finalPlan, planFilePath);
            state.exitPlanMode();
            return true;
        } else {
            state.clearPendingApproval();
            return false;
        }
    }

    private void bindActiveRunIfPresent(AgentContext agentContext) {
        if (activeAgentRunRegistry == null || agentContext == null) {
            return;
        }
        activeAgentRunRegistry.bindContext(agentContext.getRequestId(), agentContext);
    }

    /** 装配一条查询捞全部 session_state kind，再分发给三个状态 store（5.11）。 */
    private void hydrateSessionState(AgentContext agentContext) {
        if (agentContext == null) {
            return;
        }
        try {
            java.util.Map<String, String> all = java.util.Map.of();
            var port = agentContext.sessionStatePort();
            if (port != null && StringUtils.isNotBlank(agentContext.getSessionId())) {
                all = port.loadAll(agentContext.getSessionId());
            }
            if (workspaceReadStateStore != null) {
                workspaceReadStateStore.hydrate(agentContext,
                        all.get(org.wwz.ai.domain.agent.adapter.port.SessionStatePort.KIND_WORKSPACE_READ));
            }
            if (cuteUiCatalogLoadStateStore != null) {
                cuteUiCatalogLoadStateStore.hydrate(agentContext,
                        all.get(org.wwz.ai.domain.agent.adapter.port.SessionStatePort.KIND_CUTEUI_CATALOG));
            }
            if (skillViewLoadStateStore != null) {
                skillViewLoadStateStore.hydrate(agentContext,
                        all.get(org.wwz.ai.domain.agent.adapter.port.SessionStatePort.KIND_SKILL_VIEW));
            }
        } catch (Exception e) {
            log.warn("hydrate session-state failed, requestId={}", agentContext.getRequestId(), e);
        }
    }

    private void materializeSessionFiles(AgentContext agentContext, List<AgentExecutionFile> sessionFiles) {
        if (workspaceSessionFileMaterializer == null || sessionFiles == null || sessionFiles.isEmpty()) {
            agentContext.setModelQuery(AssetPlaceholderExpander.expand(
                    agentContext.getQuery(), List.of()));
            return;
        }
        List<MaterializedSessionFile> materialized =
                workspaceSessionFileMaterializer.materialize(agentContext, sessionFiles);
        applyMaterializedFacts(sessionFiles, materialized);
        agentContext.setModelQuery(AssetPlaceholderExpander.expand(
                agentContext.getQuery(), materialized));
    }

    /**
     * 最终物化路径可能因批内冲突加上稳定后缀，账本与模型 token 必须以该路径为准。
     */
    private void applyMaterializedFacts(List<AgentExecutionFile> sessionFiles,
                                        List<MaterializedSessionFile> materialized) {
        if (sessionFiles == null || materialized == null || materialized.isEmpty()) {
            return;
        }
        java.util.Map<Integer, MaterializedSessionFile> bySlot = new java.util.HashMap<>();
        for (MaterializedSessionFile file : materialized) {
            if (file != null && file.slot() != null) {
                bySlot.putIfAbsent(file.slot(), file);
            }
        }
        for (AgentExecutionFile sessionFile : sessionFiles) {
            if (sessionFile == null || sessionFile.getSlot() == null) {
                continue;
            }
            MaterializedSessionFile finalFile = bySlot.get(sessionFile.getSlot());
            if (finalFile == null
                    || finalFile.status() != MaterializedSessionFile.Status.READY
                    || StringUtils.isBlank(finalFile.relativePath())) {
                continue;
            }
            sessionFile.setRelativePath(finalFile.relativePath());
            if (finalFile.fileSize() != null) {
                sessionFile.setFileSize(finalFile.fileSize().intValue());
            }
            if (StringUtils.isBlank(sessionFile.getMimeType())
                    && StringUtils.isNotBlank(finalFile.mimeType())) {
                sessionFile.setMimeType(finalFile.mimeType());
            }
        }
    }

    /**
     * workspaceRoot 只填逻辑标识 {@code home:<owner>}（阶段6）；
     * 显式传入的逻辑标识原样保留，物理路径/旧会话根不再接受，
     * 按 session/userId 重新派生，查不到 owner 返回 null 优雅降级。
     */
    private String resolveWorkspaceRoot(
            AgentExecutionCommand request) {
        String explicit = StringUtils.trimToEmpty(request.getWorkspaceRoot());
        if (explicit.startsWith("home:")) {
            return explicit;
        }
        if (workspaceService == null || !workspaceService.isEnabled()) {
            return null;
        }
        try {
            return workspaceService.resolveSessionHomeLogicalId(
                    request.getSessionId(), request.getUserId());
        } catch (Exception e) {
            log.warn("resolve workspace root failed, sessionId={}", request.getSessionId(), e);
            return null;
        }
    }

    private String resolveSessionCwd(String sessionId) {
        if (workspaceService == null || !workspaceService.isEnabled()) {
            return org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePaths.DEFAULT_CWD;
        }
        try {
            return workspaceService.resolveSessionCwd(sessionId);
        } catch (Exception e) {
            log.warn("resolve session cwd failed, sessionId={}", sessionId, e);
            return org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePaths.DEFAULT_CWD;
        }
    }
}
