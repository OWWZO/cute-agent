package org.wwz.ai.application.agent.desktopcontrol;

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
import org.wwz.ai.domain.agent.runtime.askuser.UserQuestionResumeContext;
import org.wwz.ai.domain.agent.runtime.cancel.ActiveAgentRunRegistry;
import org.wwz.ai.domain.agent.runtime.desktopcontrol.DesktopControlObservationSupport;
import org.wwz.ai.domain.agent.runtime.desktopcontrol.DesktopControlRecord;
import org.wwz.ai.domain.agent.runtime.desktopcontrol.DesktopControlStatuses;
import org.wwz.ai.domain.agent.runtime.desktopcontrol.IDesktopControlRepository;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.enums.AgentType;
import org.wwz.ai.domain.agent.runtime.executor.AgentExecutorSupport;
import org.wwz.ai.domain.agent.runtime.handler.AgentStreamEventHandler;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPort;
import org.wwz.ai.types.agent.config.AgentExecutorNames;
import org.wwz.ai.types.agent.exception.AgentConcurrentRunException;
import org.wwz.ai.types.agent.exception.AgentExecutorBusyException;
import org.wwz.ai.types.agent.user.UserRequestContext;

import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

@Slf4j
@Service
@RequiredArgsConstructor
public class DesktopControlResumeApplicationService {

    private final IDesktopControlRepository desktopControlRepository;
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

        DesktopControlRecord record = desktopControlRepository.findByResumeRequestId(resumeRequestId.trim()).orElse(null);
        if (record == null) {
            throw new IllegalArgumentException("resume 记录不存在");
        }
        if (StringUtils.isNotBlank(record.getUserId()) && !record.getUserId().equals(userId)) {
            throw new IllegalArgumentException("无权恢复该桌面控制");
        }

        try {
            conversationSessionAuthorizationService.ensureInteractiveSessionAccessible(
                    userId, record.getSessionId());
        } catch (SessionOwnershipDeniedException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }

        if (DesktopControlStatuses.COMPLETED.equals(record.getStatus())) {
            return accepted(record);
        }
        // 幂等：重复 resume（刷新/双击）时续跑已在飞，直接返回 accepted 让调用方挂观察，
        // 不再抛 409（与 COMPLETED 分支同一语义，见 hitl-resume-restore-plan 3.5）。
        if (DesktopControlStatuses.RESUMING.equals(record.getStatus())) {
            return accepted(record);
        }
        if (!DesktopControlStatuses.RESUME_PENDING.equals(record.getStatus())) {
            throw new IllegalStateException("桌面控制状态不可 resume: " + record.getStatus());
        }

        boolean claimed = desktopControlRepository.casClaimResume(resumeRequestId.trim(), userId);
        if (!claimed) {
            // 并发重复请求输掉 CAS 竞争：对方已认领续跑，幂等返回 accepted，不抛 409。
            var latest = desktopControlRepository.findByResumeRequestId(resumeRequestId.trim()).orElse(record);
            if (DesktopControlStatuses.RESUMING.equals(latest.getStatus())
                    || DesktopControlStatuses.COMPLETED.equals(latest.getStatus())) {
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
            desktopControlRepository.markStatus(record.getControlId(), DesktopControlStatuses.RESUME_PENDING);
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
                    AgentExecutorSupport.execute(dispatchExecutor, "desktopControlResume", agentRequest.getRequestId(),
                            () -> dispatchContinuation(record, agentRequest, deferredStream));
                } catch (AgentExecutorBusyException e) {
                    log.warn("{} deferred desktop-control resume busy", agentRequest.getRequestId(), e);
                    activeAgentRunRegistry.end(agentRequest.getRequestId());
                    try {
                        desktopControlRepository.markStatus(
                                record.getControlId(), DesktopControlStatuses.RESUME_PENDING);
                        deferredStream.completeWithError(e);
                    } finally {
                        notifyRunSettled(agentRequest);
                    }
                } catch (RuntimeException e) {
                    log.error("{} deferred desktop-control resume failed", agentRequest.getRequestId(), e);
                    activeAgentRunRegistry.end(agentRequest.getRequestId());
                    try {
                        try {
                            desktopControlRepository.markStatus(
                                    record.getControlId(), DesktopControlStatuses.RESUME_PENDING);
                        } catch (RuntimeException resetError) {
                            log.error("{} desktop-control resume status reset failed controlId={}",
                                    agentRequest.getRequestId(), record.getControlId(), resetError);
                            e.addSuppressed(resetError);
                        }
                        deferredStream.completeWithError(e);
                    } finally {
                        notifyRunSettled(agentRequest);
                    }
                }
            });
            return accepted(record);
        } catch (RuntimeException e) {
            activeAgentRunRegistry.end(agentRequest.getRequestId());
            try {
                if (projectingStream != null) {
                    projectingStream.completeWithError(e);
                }
            } finally {
                try {
                    desktopControlRepository.markStatus(
                            record.getControlId(), DesktopControlStatuses.RESUME_PENDING);
                } catch (RuntimeException resetError) {
                    log.error("{} desktop-control resume status reset failed controlId={}",
                            agentRequest.getRequestId(), record.getControlId(), resetError);
                    e.addSuppressed(resetError);
                }
                notifyRunSettled(agentRequest);
            }
            throw e;
        }
    }

    private static AgentQuerySubmitResult accepted(DesktopControlRecord record) {
        return AgentQuerySubmitResult.builder()
                .accepted(true)
                .sessionId(record.getSessionId())
                .requestId(record.getResumeRequestId())
                .build();
    }

    private void dispatchContinuation(DesktopControlRecord record,
                                      AgentExecutionCommand agentRequest,
                                      AgentStreamProjection projectingStream) {
        try {
            agentDispatchService.dispatch(agentRequest, projectingStream);
            desktopControlRepository.markCompleted(record.getControlId(), record.getUserId());
            GptQueryApplicationService.completeProjectionUnlessBackgroundRunning(
                    agentRequest, projectingStream, activeAgentRunRegistry, sessionInboxPort);
        } catch (Exception e) {
            log.error("{} desktop-control resume failed controlId={}",
                    agentRequest.getRequestId(), record.getControlId(), e);
            desktopControlRepository.markStatus(record.getControlId(), DesktopControlStatuses.FAILED);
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
            log.warn("{} desktop-control resume settle check failed", agentRequest.getRequestId(), e);
        }
    }

    private AgentExecutionCommand buildContinuationRequest(DesktopControlRecord record, String userId) {
        UserQuestionResumeContext resumeContext = UserQuestionResumeContext.fromJson(record.getResumeContextJson());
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
                .resumeDesktopControlId(record.getControlId())
                .resumeContextJson(record.getResumeContextJson())
                .build();
    }

    private String resolveTurnId(String sourceRequestId) {
        return conversationTurnIdResolver == null
                ? sourceRequestId
                : conversationTurnIdResolver.resolveForSource(sourceRequestId);
    }

    public static List<Message> appendCompletedObservation(List<Message> working,
                                                           DesktopControlRecord record) {
        List<Message> messages = working == null ? new ArrayList<>() : new ArrayList<>(working);
        if (record == null) {
            return messages;
        }
        String toolCallId = DesktopControlObservationSupport.resolveDesktopToolCallId(
                messages, record.getToolCallId());
        if (StringUtils.isBlank(toolCallId)) {
            return messages;
        }
        String observation = DesktopControlObservationSupport.buildCompletedObservation(
                record.getReason(), record.getControlId());
        messages.removeIf(message -> message != null
                && message.getRole() == org.wwz.ai.domain.agent.runtime.enums.RoleType.TOOL
                && toolCallId.equals(message.getToolCallId()));
        messages.add(Message.toolMessage(observation, toolCallId, null));
        return messages;
    }
}
