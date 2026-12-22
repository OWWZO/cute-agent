package org.wwz.ai.application.agent.planmode;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.agent.dispatch.IAgentDispatchService;
import org.wwz.ai.application.agent.query.AgentQuerySubmitResult;
import org.wwz.ai.application.agent.query.GptQueryApplicationService;
import org.wwz.ai.application.agent.run.AgentRunLaunchGate;
import org.wwz.ai.application.agent.run.SessionInboxSupport;
import org.wwz.ai.application.agent.stream.AgentStreamProjection;
import org.wwz.ai.application.agent.stream.AgentTimelineFrameEnricher;
import org.wwz.ai.application.agent.stream.AgentSessionEventBus;
import org.wwz.ai.application.agent.stream.SessionEventClock;
import org.wwz.ai.application.agent.stream.SessionProjectionRegistry;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.application.agent.authorization.SessionOwnershipDeniedException;
import org.wwz.ai.application.agent.conversation.ConversationTurnIdResolver;
import org.wwz.ai.domain.agent.adapter.port.BackgroundTaskWakePort;
import org.wwz.ai.domain.agent.runtime.command.AgentExecutionCommand;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.cancel.ActiveAgentRunRegistry;
import org.wwz.ai.domain.agent.runtime.enums.AgentType;
import org.wwz.ai.domain.agent.runtime.executor.AgentExecutorSupport;
import org.wwz.ai.domain.agent.runtime.handler.AgentStreamEventHandler;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPort;
import org.wwz.ai.domain.agent.runtime.planmode.IPlanApprovalRepository;
import org.wwz.ai.domain.agent.runtime.planmode.PlanApprovalObservationSupport;
import org.wwz.ai.domain.agent.runtime.planmode.PlanApprovalRecord;
import org.wwz.ai.domain.agent.runtime.planmode.PlanApprovalResumeContext;
import org.wwz.ai.domain.agent.runtime.planmode.PlanApprovalStatuses;
import org.wwz.ai.types.agent.config.AgentExecutorNames;
import org.wwz.ai.types.agent.exception.AgentConcurrentRunException;
import org.wwz.ai.types.agent.exception.AgentExecutorBusyException;
import org.wwz.ai.types.agent.user.UserRequestContext;

import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * ExitPlanMode resume：claim 后派发 continuation Run B（空 query + tool observation）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PlanApprovalResumeApplicationService {

    private final IPlanApprovalRepository planApprovalRepository;
    private final IAgentDispatchService agentDispatchService;
    private final ConversationSessionAuthorizationService conversationSessionAuthorizationService;
    private final ActiveAgentRunRegistry activeAgentRunRegistry;
    private final AgentSessionEventBus agentSessionEventBus;
    private final AgentRunLaunchGate agentRunLaunchGate;
    private final SessionEventClock sessionEventClock;
    private final SessionProjectionRegistry sessionProjectionRegistry;
    private final SessionInboxPort sessionInboxPort;

    @Resource
    private Map<AgentType, AgentStreamEventHandler> handlerMap;

    @Resource
    @Qualifier(AgentExecutorNames.DISPATCH_EXECUTOR)
    private Executor dispatchExecutor;

    @Resource
    private BackgroundTaskWakePort backgroundTaskWakePort;

    @Resource
    private AgentTimelineFrameEnricher agentTimelineFrameEnricher;

    @Resource
    private ConversationTurnIdResolver conversationTurnIdResolver;

    public AgentQuerySubmitResult resume(String resumeRequestId) {
        if (StringUtils.isBlank(resumeRequestId)) {
            throw new IllegalArgumentException("resumeRequestId 不能为空");
        }
        String userId = UserRequestContext.currentUserId();
        if (StringUtils.isBlank(userId)) {
            throw new IllegalArgumentException("userId不能为空");
        }

        PlanApprovalRecord record = planApprovalRepository.findByResumeRequestId(resumeRequestId.trim()).orElse(null);
        if (record == null) {
            throw new IllegalArgumentException("resume 记录不存在");
        }
        if (StringUtils.isNotBlank(record.getUserId()) && !record.getUserId().equals(userId)) {
            throw new IllegalArgumentException("无权恢复该审批");
        }

        try {
            conversationSessionAuthorizationService.ensureInteractiveSessionAccessible(
                    userId, record.getSessionId());
        } catch (SessionOwnershipDeniedException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }

        if (PlanApprovalStatuses.ANSWERED.equals(record.getStatus())) {
            return accepted(record);
        }
        // 幂等：重复 resume（刷新/双击）时续跑已在飞，直接返回 accepted 让调用方挂观察，
        // 不再抛 409（与 ANSWERED 分支同一语义，见 hitl-resume-restore-plan 3.5）。
        if (PlanApprovalStatuses.RESUMING.equals(record.getStatus())) {
            return accepted(record);
        }
        if (!PlanApprovalStatuses.RESUME_PENDING.equals(record.getStatus())) {
            throw new IllegalStateException("审批状态不可 resume: " + record.getStatus());
        }

        boolean claimed = planApprovalRepository.casClaimResume(resumeRequestId.trim(), userId);
        if (!claimed) {
            // 并发重复请求输掉 CAS 竞争：对方已认领续跑，幂等返回 accepted，不抛 409。
            var latest = planApprovalRepository.findByResumeRequestId(resumeRequestId.trim()).orElse(record);
            if (PlanApprovalStatuses.RESUMING.equals(latest.getStatus())
                    || PlanApprovalStatuses.ANSWERED.equals(latest.getStatus())) {
                return accepted(latest);
            }
            throw new AgentConcurrentRunException(
                    "claim 失败或续跑已被认领", record.getResumeRequestId(), record.getSessionId());
        }

        AgentExecutionCommand agentRequest = buildContinuationRequest(record, userId);
        try {
            activeAgentRunRegistry.begin(
                    agentRequest.getRequestId(), agentRequest.getSessionId(), userId);
            SessionInboxSupport.releaseHeldUserMessages(sessionInboxPort, agentRequest.getSessionId());
        } catch (AgentConcurrentRunException e) {
            planApprovalRepository.markStatus(record.getApprovalId(), PlanApprovalStatuses.RESUME_PENDING);
            throw e;
        }

        AgentStreamProjection projectingStream = null;
        try {
            projectingStream =
                    new AgentStreamProjection(null, agentRequest, handlerMap, agentSessionEventBus,
                            sessionEventClock, agentTimelineFrameEnricher)
                            .bindRegistry(sessionProjectionRegistry);
            AgentStreamProjection deferredStream = projectingStream;
            agentRunLaunchGate.defer(agentRequest.getRequestId(), agentRequest.getSessionId(), () -> {
                try {
                    AgentExecutorSupport.execute(dispatchExecutor, "planApprovalResume", agentRequest.getRequestId(),
                            () -> dispatchContinuation(record, agentRequest, deferredStream));
                } catch (AgentExecutorBusyException e) {
                    log.warn("{} deferred plan-approval resume busy", agentRequest.getRequestId(), e);
                    cleanupFailedResume(record, agentRequest, deferredStream, e);
                } catch (RuntimeException e) {
                    log.error("{} deferred plan-approval resume failed", agentRequest.getRequestId(), e);
                    cleanupFailedResume(record, agentRequest, deferredStream, e);
                }
            });
            return accepted(record);
        } catch (RuntimeException e) {
            cleanupFailedResume(record, agentRequest, projectingStream, e);
            throw e;
        }
    }

    private void cleanupFailedResume(PlanApprovalRecord record,
                                     AgentExecutionCommand agentRequest,
                                     AgentStreamProjection projectingStream,
                                     RuntimeException error) {
        activeAgentRunRegistry.end(agentRequest.getRequestId());
        try {
            try {
                planApprovalRepository.markStatus(record.getApprovalId(), PlanApprovalStatuses.RESUME_PENDING);
            } catch (RuntimeException resetError) {
                log.error("{} plan-approval resume status reset failed approvalId={}",
                        agentRequest.getRequestId(), record.getApprovalId(), resetError);
                error.addSuppressed(resetError);
            }
            if (projectingStream != null) {
                projectingStream.completeWithError(error);
            }
        } finally {
            notifyRunSettled(agentRequest);
        }
    }

    private static AgentQuerySubmitResult accepted(PlanApprovalRecord record) {
        return AgentQuerySubmitResult.builder()
                .accepted(true)
                .sessionId(record.getSessionId())
                .requestId(record.getResumeRequestId())
                .build();
    }

    private void dispatchContinuation(PlanApprovalRecord record,
                                      AgentExecutionCommand agentRequest,
                                      AgentStreamProjection projectingStream) {
        try {
            agentDispatchService.dispatch(agentRequest, projectingStream);
            planApprovalRepository.markAnswered(record.getApprovalId());
            GptQueryApplicationService.completeProjectionUnlessBackgroundRunning(
                    agentRequest, projectingStream, activeAgentRunRegistry, sessionInboxPort);
        } catch (Exception e) {
            log.error("{} plan-approval resume failed approvalId={}",
                    agentRequest.getRequestId(), record.getApprovalId(), e);
            planApprovalRepository.markStatus(record.getApprovalId(), PlanApprovalStatuses.FAILED);
            if (projectingStream.isAborted()) {
                projectingStream.complete();
                GptQueryApplicationService.endRunUnlessBackground(agentRequest, activeAgentRunRegistry);
                return;
            }
            projectingStream.completeWithError(e);
            GptQueryApplicationService.endRunUnlessBackground(agentRequest, activeAgentRunRegistry);
        } finally {
            notifyRunSettled(agentRequest);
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
            log.warn("{} plan-approval resume settle check failed", agentRequest.getRequestId(), e);
        }
    }

    private AgentExecutionCommand buildContinuationRequest(PlanApprovalRecord record, String userId) {
        PlanApprovalResumeContext resumeContext = PlanApprovalResumeContext.fromJson(record.getResumeContextJson());
        Integer agentType = resumeContext.getAgentType();
        return AgentExecutionCommand.builder()
                .requestId(record.getResumeRequestId())
                .turnId(resolveTurnId(record.getSourceRequestId()))
                .sessionId(record.getSessionId())
                .userId(userId)
                .query("")
                .agentType(agentType)
                .model(resumeContext.getModel())
                .thinking(resumeContext.getThinking())
                .thinkingEffort(resumeContext.getThinkingEffort())
                .isStream(true)
                .resumeApprovalId(record.getApprovalId())
                .resumeContextJson(record.getResumeContextJson())
                .build();
    }

    private String resolveTurnId(String sourceRequestId) {
        return conversationTurnIdResolver == null
                ? sourceRequestId
                : conversationTurnIdResolver.resolveForSource(sourceRequestId);
    }

    public static List<Message> appendDecisionObservation(List<Message> working,
                                                          PlanApprovalRecord record) {
        List<Message> messages = working == null ? new ArrayList<>() : new ArrayList<>(working);
        if (record == null) {
            return messages;
        }
        String toolCallId = PlanApprovalObservationSupport.resolveExitPlanToolCallId(
                messages, record.getToolCallId());
        if (StringUtils.isBlank(toolCallId)) {
            return messages;
        }
        String observation = PlanApprovalObservationSupport.buildDecisionObservation(record);
        messages.removeIf(message -> message != null
                && message.getRole() == org.wwz.ai.domain.agent.runtime.enums.RoleType.TOOL
                && (toolCallId.equals(message.getToolCallId())
                || (StringUtils.isBlank(message.getToolCallId())
                && StringUtils.defaultString(message.getContent()).contains("waiting_user_input"))));
        messages.add(Message.toolMessage(observation, toolCallId, null));
        return messages;
    }
}
