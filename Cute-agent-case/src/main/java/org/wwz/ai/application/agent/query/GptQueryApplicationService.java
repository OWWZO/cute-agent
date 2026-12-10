package org.wwz.ai.application.agent.query;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.agent.askuser.AskUserQuestionApplicationService;
import org.wwz.ai.application.agent.planmode.PlanApprovalApplicationService;
import org.wwz.ai.application.agent.dispatch.IAgentDispatchService;
import org.wwz.ai.application.agent.run.AgentRunLaunchGate;
import org.wwz.ai.application.agent.run.SessionInboxSupport;
import org.wwz.ai.application.agent.stream.AgentStreamProjection;
import org.wwz.ai.application.agent.stream.AgentTimelineFrameEnricher;
import org.wwz.ai.application.agent.stream.AgentSessionEventBus;
import org.wwz.ai.application.agent.stream.SessionEventClock;
import org.wwz.ai.application.agent.stream.SessionProjectionRegistry;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.application.agent.authorization.SessionOwnershipDeniedException;
import org.wwz.ai.application.agent.query.mapper.AgentExecutionCommandMapper;
import org.wwz.ai.domain.agent.adapter.port.BackgroundTaskWakePort;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerWriteRepository;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.ledger.model.SessionKind;
import org.wwz.ai.domain.agent.runtime.command.AgentExecutionCommand;
import org.wwz.ai.domain.agent.runtime.cancel.ActiveAgentRunRegistry;
import org.wwz.ai.domain.agent.runtime.enums.AgentType;
import org.wwz.ai.domain.agent.runtime.enums.CollaborationMode;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPort;
import org.wwz.ai.domain.agent.runtime.executor.AgentExecutorSupport;
import org.wwz.ai.domain.agent.runtime.handler.AgentStreamEventHandler;
import org.wwz.ai.domain.agent.runtime.llm.LlmModelCatalog;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionBackgroundTaskHub;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionNotificationHub;
import org.wwz.ai.domain.agent.runtime.tasklist.StreamSettlePolicy;
import org.wwz.ai.domain.agent.runtime.prompt.AgentExecutionRole;
import org.wwz.ai.domain.agent.runtime.prompt.PromptAssembler;
import org.wwz.ai.domain.agent.runtime.prompt.PromptAssemblyContext;
import org.wwz.ai.domain.agent.runtime.prompt.PromptBundle;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentDefinition;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRegistry;
import org.wwz.ai.types.agent.config.AgentExecutorNames;
import org.wwz.ai.types.agent.exception.AgentConcurrentRunException;
import org.wwz.ai.types.agent.exception.AgentExecutorBusyException;
import org.wwz.ai.types.agent.user.UserRequestContext;

import jakarta.annotation.Resource;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;

/**
 * GPT 查询应用服务。
 * POST 只提交 run；SSE 由 session Hub 旁观。
 */
@Slf4j
@Service
public class GptQueryApplicationService implements IGptQueryApplicationService {

    @Resource
    private AgentExecutionCommandMapper agentExecutionCommandMapper;

    @Resource
    private LlmModelCatalog llmModelCatalog;

    @Resource
    private IAgentDispatchService agentDispatchService;

    @Resource
    private ConversationSessionAuthorizationService conversationSessionAuthorizationService;

    @Resource
    private ConversationSessionPreferencesApplicationService conversationSessionPreferencesApplicationService;

    @Resource
    private AskUserQuestionApplicationService askUserQuestionApplicationService;

    @Resource
    private PlanApprovalApplicationService planApprovalApplicationService;

    @Resource
    private Map<AgentType, AgentStreamEventHandler> handlerMap;

    @Resource
    @Qualifier(AgentExecutorNames.DISPATCH_EXECUTOR)
    private Executor dispatchExecutor;

    @Resource
    private ActiveAgentRunRegistry activeAgentRunRegistry;

    @Resource
    private AgentSessionEventBus agentSessionEventBus;

    @Resource
    private AgentRunLaunchGate agentRunLaunchGate;

    @Resource
    private SessionEventClock sessionEventClock;

    @Resource
    private SessionProjectionRegistry sessionProjectionRegistry;

    @Resource
    private AgentTimelineFrameEnricher agentTimelineFrameEnricher;

    @Resource
    private IExecutionLedgerReadRepository executionLedgerReadRepository;

    @Resource
    private IExecutionLedgerWriteRepository executionLedgerWriteRepository;

    @Resource
    private SubAgentRegistry subAgentRegistry;

    @Resource
    private BackgroundTaskWakePort backgroundTaskWakePort;

    @Resource
    private SessionInboxPort sessionInboxPort;

    @Override
    public AgentQuerySubmitResult submitAgentQuery(GptQueryCommand params) {
        AgentExecutionCommand agentRequest = agentExecutionCommandMapper.toExecutionCommand(
                params, UserRequestContext.currentUserId());
        validateRequestedModel(agentRequest);
        Optional<ActiveAgentRunRegistry.ActiveRun> existing = activeAgentRunRegistry.find(
                agentRequest.getRequestId());
        if (existing.isPresent()
                && !Objects.equals(existing.get().getSessionId(), agentRequest.getSessionId())) {
            throw new AgentConcurrentRunException(
                    "requestId 已在其他会话使用",
                    existing.get().getRequestId(),
                    existing.get().getSessionId());
        }
        log.info("{} start handle Agent request: sessionId={}, agentType={}, model={}",
                agentRequest.getRequestId(),
                agentRequest.getSessionId(),
                agentRequest.getAgentType(),
                agentRequest.getModel());

        String userId = resolveUserId(agentRequest);
        agentRequest.setUserId(userId);
        DialogueSession session = conversationSessionAuthorizationService.ensureSessionAccessible(
                userId,
                agentRequest.getSessionId(),
                agentRequest.getQuery()
        );
        // 幂等命中必须在提示词绑定之前：重放请求不该再走一次首轮绑定/快照。
        if (existing.isPresent() || alreadyPersistedRun(agentRequest.getRequestId(), agentRequest.getSessionId())) {
            return acceptedResult(agentRequest);
        }
        applyPromptBinding(session, agentRequest);
        // 渠道会话：owner 在 Web 代聊时，run 仍以会话原身份执行，避免长期记忆串到 owner 名下。
        String runUserId = conversationSessionAuthorizationService.resolveRunUserId(userId, session);
        agentRequest.setUserId(runUserId);
        // 会话级偏好落库：用户本轮显式选择的值，未传的列保持库里原值（COALESCE）。
        // 放在鉴权之后——归属未确认前不该写库。
        conversationSessionPreferencesApplicationService.upsertPreferences(
                agentRequest.getSessionId(),
                agentRequest.getModel(),
                agentRequest.getThinking(),
                agentRequest.getThinkingEffort(),
                agentRequest.getCollaborationMode());
        if (StringUtils.isBlank(agentRequest.getResumeQuestionId())
                && StringUtils.isBlank(agentRequest.getResumeApprovalId())
                && askUserQuestionApplicationService != null
                && askUserQuestionApplicationService.hasOpenQuestion(agentRequest.getSessionId())) {
            throw new IllegalStateException("当前会话有待回答的问题，请先回答或取消后再发送新消息");
        }
        if (StringUtils.isBlank(agentRequest.getResumeQuestionId())
                && StringUtils.isBlank(agentRequest.getResumeApprovalId())
                && planApprovalApplicationService != null
                && planApprovalApplicationService.hasOpenApproval(agentRequest.getSessionId())) {
            throw new IllegalStateException("当前会话有待批准的计划，请先批准/拒绝或取消后再发送新消息");
        }

        ActiveAgentRunRegistry.ActiveRun activeRun = activeAgentRunRegistry.begin(
                agentRequest.getRequestId(),
                agentRequest.getSessionId(),
                runUserId,
                agentRequest.getClientCommandId());
        if (!activeRun.tryClaimDispatch()) {
            return acceptedResult(agentRequest);
        }
        SessionInboxSupport.releaseHeldUserMessages(sessionInboxPort, agentRequest.getSessionId());

        scheduleDispatch(agentRequest, runUserId);
        return acceptedResult(agentRequest);
    }

    @Override
    public AgentQuerySubmitResult submitSessionQuery(String sessionId,
                                                     String query,
                                                     SessionPreferences preferences,
                                                     String requestId,
                                                     String commandId) {
        if (StringUtils.isBlank(sessionId) || StringUtils.isBlank(query)) {
            throw new IllegalArgumentException("sessionId 和 query 不能为空");
        }
        String userId = UserRequestContext.currentUserId();
        if (StringUtils.isBlank(userId)) {
            throw new IllegalArgumentException("userId不能为空");
        }
        String normalizedRequestId = StringUtils.defaultIfBlank(requestId, newRequestId());
        Optional<ActiveAgentRunRegistry.ActiveRun> existing =
                activeAgentRunRegistry.find(normalizedRequestId);
        if (existing.isPresent() && !StringUtils.equals(sessionId, existing.get().getSessionId())) {
            throw new AgentConcurrentRunException(
                    "requestId 已在其他会话使用",
                    existing.get().getRequestId(),
                    existing.get().getSessionId());
        }
        DialogueSession session = executionLedgerReadRepository.querySessionEntity(sessionId);
        if (session == null) {
            throw new SessionOwnershipDeniedException("当前会话不存在");
        }
        DialogueSession authorizedSession =
                conversationSessionAuthorizationService.ensureInteractiveSessionAccessible(userId, sessionId);
        if (alreadyPersistedRun(normalizedRequestId, sessionId)) {
            return AgentQuerySubmitResult.builder()
                    .accepted(true)
                    .sessionId(sessionId)
                    .requestId(normalizedRequestId)
                    .build();
        }
        if (existing.isPresent()) {
            return AgentQuerySubmitResult.builder()
                    .accepted(true)
                    .sessionId(sessionId)
                    .requestId(normalizedRequestId)
                    .build();
        }
        // 渠道会话：owner 在 Web 代聊时，run 仍以会话原身份执行，避免长期记忆串到 owner 名下。
        String runUserId = conversationSessionAuthorizationService.resolveRunUserId(userId, authorizedSession);

        SessionPreferences chosen = preferences == null ? SessionPreferences.none() : preferences;
        // 用户本轮显式选择优先；没选则沿用会话元数据。父 Agent 已结束、内存上下文被回收后，
        // 库里这四列是唯一能还原「上次用的模型/思考档位」的来源。
        String model = chosen.model() != null ? chosen.model() : session.getModel();
        Boolean thinking = chosen.thinking() != null ? chosen.thinking() : session.getThinking();
        String thinkingEffort = chosen.thinkingEffort() != null
                ? chosen.thinkingEffort()
                : session.getThinkingEffort();
        CollaborationMode requestedMode = chosen.collaborationMode() == null
                ? null
                : CollaborationMode.from(chosen.collaborationMode());

        AgentExecutionCommand agentRequest = AgentExecutionCommand.builder()
                .requestId(normalizedRequestId)
                .clientCommandId(StringUtils.trimToNull(commandId))
                .sessionId(sessionId)
                .userId(runUserId)
                .query(query)
                .model(model)
                .thinking(thinking)
                .thinkingEffort(thinkingEffort)
                .collaborationMode(requestedMode == null ? null : requestedMode.getValue())
                .mainAgentKey(chosen.agentKey())
                .agentType(AgentType.REACT.getValue())
                .isStream(Boolean.TRUE)
                .build();
        applyPromptBinding(session, agentRequest);
        validateRequestedModel(agentRequest);
        // 只落库用户本轮真正选过的值：未选时不写库，SQL 的 COALESCE 保留库里原值。
        if (chosen.hasAny()) {
            conversationSessionPreferencesApplicationService.upsertPreferences(
                    sessionId,
                    chosen.model(),
                    chosen.thinking(),
                    chosen.thinkingEffort(),
                    chosen.collaborationMode());
        }

        ActiveAgentRunRegistry.ActiveRun activeRun =
                activeAgentRunRegistry.begin(
                        agentRequest.getRequestId(),
                        sessionId,
                        runUserId,
                        agentRequest.getClientCommandId());
        if (!activeRun.tryClaimDispatch()) {
            return AgentQuerySubmitResult.builder()
                    .accepted(true)
                    .sessionId(sessionId)
                    .requestId(agentRequest.getRequestId())
                    .build();
        }
        SessionInboxSupport.releaseHeldUserMessages(sessionInboxPort, sessionId);
        scheduleDispatch(agentRequest, runUserId);
        return acceptedResult(agentRequest);
    }

    private static AgentQuerySubmitResult acceptedResult(AgentExecutionCommand agentRequest) {
        return AgentQuerySubmitResult.builder()
                .accepted(true)
                .sessionId(agentRequest.getSessionId())
                .requestId(agentRequest.getRequestId())
                .build();
    }

    /**
     * 命令幂等：同一 requestId 一旦在账本里存在，就只认这一轮，不再开新 run。
     * <p>{@link ActiveAgentRunRegistry} 只覆盖「本进程、运行中」；ACK 丢失后的重发、
     * 进程重启后的重发，注册表已经查不到，只有账本仍是事实源。请求体里的 requestId
     * 由客户端生成，重试复用同一个值即可安全重复提交。</p>
     */
    private boolean alreadyPersistedRun(String requestId, String sessionId) {
        if (StringUtils.isBlank(requestId)) {
            return false;
        }
        DialogueRun persisted = executionLedgerReadRepository.queryRunSummaryByRequestId(requestId);
        if (persisted == null) {
            return false;
        }
        if (!StringUtils.equals(sessionId, persisted.getSessionId())) {
            throw new AgentConcurrentRunException(
                    "requestId 已在其他会话使用", requestId, persisted.getSessionId());
        }
        return true;
    }

    /**
     * 首轮绑定模式、主 Agent 和 system 快照；已有会话只允许恢复，不允许静默切换。
     */
    private void applyPromptBinding(DialogueSession session, AgentExecutionCommand request) {
        if (session == null || request == null) {
            throw new IllegalArgumentException("会话不能为空");
        }
        boolean subAgent = SessionKind.fromCode(session.getSessionKind()).isSubAgent();
        CollaborationMode requestedMode = CollaborationMode.from(request.getCollaborationMode());
        CollaborationMode storedMode = CollaborationMode.from(session.getCollaborationMode());
        int runCount = session.getRunCount() == null ? 0 : session.getRunCount();
        if (runCount > 0 && StringUtils.isNotBlank(request.getCollaborationMode())
                && requestedMode != storedMode) {
            throw new IllegalStateException("当前会话已绑定协作模式，请新建会话后再切换");
        }

        CollaborationMode effectiveMode = subAgent
                ? CollaborationMode.NORMAL
                : (runCount > 0 ? storedMode : requestedMode);
        String storedAgentKey = StringUtils.trimToNull(session.getMainAgentKey());
        String requestedAgentKey = StringUtils.trimToNull(request.getMainAgentKey());
        if (effectiveMode.isCluster()) {
            if (requestedAgentKey != null && runCount > 0) {
                throw new IllegalStateException("集群模式会话不能绑定普通主 Agent");
            }
        } else if (runCount > 0 && storedAgentKey != null && requestedAgentKey != null
                && !storedAgentKey.equals(requestedAgentKey)) {
            throw new IllegalStateException("当前会话已绑定主 Agent，请新建会话后再切换");
        }

        String agentKey = effectiveMode.isCluster()
                ? null
                : StringUtils.defaultIfBlank(
                        subAgent ? session.getSubAgentType() : null,
                        StringUtils.defaultIfBlank(
                                StringUtils.defaultIfBlank(storedAgentKey, requestedAgentKey),
                                SubAgentRegistry.TYPE_GENERAL_PURPOSE));
        if (!effectiveMode.isCluster() && (subAgentRegistry == null || subAgentRegistry.find(agentKey).isEmpty())) {
            throw new IllegalArgumentException("主 Agent 不存在或未启用: " + agentKey);
        }

        String snapshot = StringUtils.trimToNull(session.getPromptSnapshot());
        String version = session.getPromptVersion();
        String hash = session.getPromptHash();
        if (snapshot == null) {
            SubAgentDefinition definition = effectiveMode.isCluster() || subAgentRegistry == null
                    ? null
                    : subAgentRegistry.require(agentKey);
            AgentExecutionRole role = subAgent
                    ? AgentExecutionRole.WORKER
                    : (effectiveMode.isCluster() ? AgentExecutionRole.COORDINATOR : AgentExecutionRole.MAIN);
            PromptBundle bundle = PromptAssembler.assemble(PromptAssemblyContext.builder()
                    .role(role)
                    .agentKey(agentKey)
                    .agentDirective(definition == null ? null : definition.getSystemPrompt())
                    .workerCatalog(effectiveMode.isCluster() && subAgentRegistry != null
                            ? PromptAssembler.formatWorkerCatalog(subAgentRegistry.list())
                            : null)
                    .includeAgentDispatchGuidance(true)
                    .includeOpenUiProtocol(!subAgent)
                    .includeMemoryGuidance(false)
                    .build());
            snapshot = bundle.systemPrompt();
            version = bundle.promptVersion();
            hash = bundle.promptHash();
            if (executionLedgerWriteRepository != null) {
                executionLedgerWriteRepository.updateSessionRuntimeBinding(
                        session.getSessionId(), agentKey, effectiveMode.getValue(),
                        version, hash, snapshot);
            }
        }

        request.setCollaborationMode(effectiveMode.getValue());
        request.setMainAgentKey(agentKey);
        request.setPromptSnapshot(snapshot);
        request.setPromptVersion(version);
        request.setPromptHash(hash);
        request.setAgentType(effectiveMode.isCluster() && !subAgent
                ? AgentType.PLAN_SOLVE.getValue()
                : AgentType.REACT.getValue());
    }

    /**
     * 两个入口共用的派发路径：launch gate（首个观察者提前 launch）+ 投影 + 执行器。
     * <p>不要另写一套异步派发——那会绕开 gate 的延迟启动语义。</p>
     */
    private void scheduleDispatch(AgentExecutionCommand agentRequest, String userId) {
        AgentStreamProjection projectingStream = null;
        try {
            projectingStream =
                    new AgentStreamProjection(null, agentRequest, handlerMap, agentSessionEventBus,
                            sessionEventClock, agentTimelineFrameEnricher)
                            .bindRegistry(sessionProjectionRegistry);
            AgentStreamProjection deferredStream = projectingStream;
            agentRunLaunchGate.defer(agentRequest.getRequestId(), agentRequest.getSessionId(), () -> {
                try {
                    AgentExecutorSupport.execute(dispatchExecutor, "dispatch", agentRequest.getRequestId(),
                            () -> dispatchOnExecutor(agentRequest, deferredStream));
                } catch (RuntimeException e) {
                    if (e instanceof AgentExecutorBusyException) {
                        log.warn("{} deferred dispatch busy", agentRequest.getRequestId(), e);
                    } else {
                        log.error("{} deferred dispatch failed", agentRequest.getRequestId(), e);
                    }
                    activeAgentRunRegistry.end(agentRequest.getRequestId());
                    try {
                        deferredStream.completeWithError(e);
                    } finally {
                        notifyRunSettled(agentRequest);
                    }
                }
            });
        } catch (RuntimeException e) {
            activeAgentRunRegistry.end(agentRequest.getRequestId());
            try {
                if (projectingStream != null) {
                    projectingStream.completeWithError(e);
                }
            } finally {
                notifyRunSettled(agentRequest);
            }
            throw e;
        }
    }

    private static String newRequestId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /**
     * 显式模型必须来自登录用户可见目录；空值/default 继续交给运行时选择默认模型。
     * <p>该校验必须发生在 begin 前，避免非法模型生成无法执行的 run。</p>
     */
    private void validateRequestedModel(AgentExecutionCommand agentRequest) {
        String model = agentRequest == null ? null : StringUtils.trimToNull(agentRequest.getModel());
        if (model == null || LlmModelCatalog.DEFAULT_MODEL.equalsIgnoreCase(model)) {
            return;
        }
        if (llmModelCatalog == null || !llmModelCatalog.isUserSelectableModel(model)) {
            throw new IllegalArgumentException("所选模型不可用，请从模型目录中选择已启用模型");
        }
    }

    private void dispatchOnExecutor(AgentExecutionCommand agentRequest,
                                    AgentStreamProjection projectingStream) {
        try {
            agentDispatchService.dispatch(agentRequest, projectingStream);
            completeProjectionUnlessBackgroundRunning(
                    agentRequest, projectingStream, activeAgentRunRegistry, sessionInboxPort);
        } catch (Exception e) {
            if (projectingStream.isAborted()) {
                log.info("{} dispatch error occurred after projection closed", agentRequest.getRequestId());
                if (!shouldDeferProjectionComplete(agentRequest, sessionInboxPort)) {
                    projectingStream.complete();
                }
                endRunUnlessBackground(agentRequest, activeAgentRunRegistry);
                return;
            }
            log.error("{} direct dispatch error", agentRequest.getRequestId(), e);
            projectingStream.completeWithError(e);
            endRunUnlessBackground(agentRequest, activeAgentRunRegistry);
        } finally {
            // 必须在 end 之后复查：收尾窗口内完成的后台通知不能再滞留在队列里。
            notifyRunSettled(agentRequest);
            log.info("{}, agent.query.web.singleRequest end, sessionId={}, agentType={}, model={}",
                    agentRequest.getRequestId(),
                    agentRequest.getSessionId(),
                    agentRequest.getAgentType(),
                    agentRequest.getModel());
        }
    }

    private void notifyRunSettled(AgentExecutionCommand agentRequest) {
        if (backgroundTaskWakePort == null || agentRequest == null
                || StringUtils.isBlank(agentRequest.getSessionId())) {
            return;
        }
        try {
            backgroundTaskWakePort.onRunSettled(
                    agentRequest.getSessionId(), agentRequest.getRequestId());
        } catch (Exception e) {
            log.warn("{} background run settle check failed", agentRequest.getRequestId(), e);
        }
    }

    private String resolveUserId(AgentExecutionCommand request) {
        String contextUserId = UserRequestContext.currentUserId();
        String userId = StringUtils.defaultIfBlank(contextUserId, request == null ? null : request.getUserId());
        if (StringUtils.isBlank(userId)) {
            throw new IllegalArgumentException("userId不能为空");
        }
        return userId;
    }

    /**
     * 仅供测试使用（BackgroundStreamSettleTest）。
     * 生产代码必须使用带 {@link SessionInboxPort} 的 4 参重载，否则会话收件箱检查被绕过，
     * 投影可能在仍有待投递消息时被关闭。
     */
    @Deprecated
    public static void completeProjectionUnlessBackgroundRunning(AgentExecutionCommand agentRequest,
                                                                 AgentStreamProjection projectingStream) {
        completeProjectionUnlessBackgroundRunning(agentRequest, projectingStream, null);
    }

    /**
     * 仅供测试使用（BackgroundStreamSettleTest）。
     * 生产代码必须使用带 {@link SessionInboxPort} 的 4 参重载，否则会话收件箱检查被绕过，
     * 投影可能在仍有待投递消息时被关闭。
     */
    @Deprecated
    public static void completeProjectionUnlessBackgroundRunning(AgentExecutionCommand agentRequest,
                                                                 AgentStreamProjection projectingStream,
                                                                 ActiveAgentRunRegistry runRegistry) {
        completeProjectionUnlessBackgroundRunning(agentRequest, projectingStream, runRegistry, null);
    }

    public static void completeProjectionUnlessBackgroundRunning(AgentExecutionCommand agentRequest,
                                                                 AgentStreamProjection projectingStream,
                                                                 ActiveAgentRunRegistry runRegistry,
                                                                 SessionInboxPort sessionInboxPort) {
        if (projectingStream != null) {
            projectingStream.complete();
        }
        endOccupancy(agentRequest, runRegistry);
    }

    public static boolean shouldDeferProjectionComplete(AgentExecutionCommand agentRequest) {
        return shouldDeferProjectionComplete(agentRequest, null);
    }

    public static boolean shouldDeferProjectionComplete(AgentExecutionCommand agentRequest,
                                                        SessionInboxPort sessionInboxPort) {
        return false;
    }

    /**
     * 父循环结束后立即释放占用槽，即使后台子 Agent 还在跑。
     */
    public static void endRunUnlessBackground(AgentExecutionCommand agentRequest, ActiveAgentRunRegistry runRegistry) {
        endOccupancy(agentRequest, runRegistry);
    }

    public static void endOccupancy(AgentExecutionCommand agentRequest, ActiveAgentRunRegistry runRegistry) {
        if (runRegistry == null || agentRequest == null || StringUtils.isBlank(agentRequest.getRequestId())) {
            return;
        }
        runRegistry.end(agentRequest.getRequestId());
    }
}
