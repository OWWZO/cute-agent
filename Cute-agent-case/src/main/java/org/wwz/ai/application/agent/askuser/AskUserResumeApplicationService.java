package org.wwz.ai.application.agent.askuser;

import com.alibaba.fastjson.JSON;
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
import org.wwz.ai.domain.agent.runtime.askuser.AskUserQuestionObservationSupport;
import org.wwz.ai.domain.agent.runtime.askuser.IUserQuestionRepository;
import org.wwz.ai.domain.agent.runtime.askuser.McpInput;
import org.wwz.ai.domain.agent.runtime.askuser.UserQuestionRecord;
import org.wwz.ai.domain.agent.runtime.askuser.UserQuestionResumeContext;
import org.wwz.ai.domain.agent.runtime.askuser.UserQuestionStatuses;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.mcp.port.McpProgressListener;
import org.wwz.ai.domain.agent.runtime.tool.mcp.port.McpToolExecutor;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpRequestFingerprint;
import org.wwz.ai.domain.agent.runtime.cancel.ActiveAgentRunRegistry;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * AskUserQuestion resume：claim 后派发 continuation Run B（空 query + tool observation）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AskUserResumeApplicationService {

    private final IUserQuestionRepository userQuestionRepository;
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

    /**
     * CAS claim 后提交 continuation run。观察流走 GET session stream。
     */
    public AgentQuerySubmitResult resume(String resumeRequestId) {
        if (StringUtils.isBlank(resumeRequestId)) {
            throw new IllegalArgumentException("resumeRequestId 不能为空");
        }
        String userId = UserRequestContext.currentUserId();
        if (StringUtils.isBlank(userId)) {
            throw new IllegalArgumentException("userId不能为空");
        }

        UserQuestionRecord record = userQuestionRepository.findByResumeRequestId(resumeRequestId.trim()).orElse(null);
        if (record == null) {
            throw new IllegalArgumentException("resume 记录不存在");
        }
        if (StringUtils.isNotBlank(record.getUserId()) && !record.getUserId().equals(userId)) {
            throw new IllegalArgumentException("无权恢复该问题");
        }

        try {
            conversationSessionAuthorizationService.ensureInteractiveSessionAccessible(
                    userId, record.getSessionId());
        } catch (SessionOwnershipDeniedException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }

        if (UserQuestionStatuses.ANSWERED.equals(record.getStatus())) {
            return accepted(record);
        }
        // 幂等：重复 resume（刷新/双击）时续跑已在飞，直接返回 accepted 让调用方挂观察，
        // 不再抛 409（与 ANSWERED 分支同一语义，见 hitl-resume-restore-plan 3.5）。
        if (UserQuestionStatuses.RESUMING.equals(record.getStatus())) {
            return accepted(record);
        }
        if (!UserQuestionStatuses.RESUME_PENDING.equals(record.getStatus())) {
            throw new IllegalStateException("问题状态不可 resume: " + record.getStatus());
        }

        boolean claimed = userQuestionRepository.casClaimResume(resumeRequestId.trim(), userId);
        if (!claimed) {
            // 并发重复请求输掉 CAS 竞争：对方已认领续跑，幂等返回 accepted，不抛 409。
            var latest = userQuestionRepository.findByResumeRequestId(resumeRequestId.trim()).orElse(record);
            if (UserQuestionStatuses.RESUMING.equals(latest.getStatus())
                    || UserQuestionStatuses.ANSWERED.equals(latest.getStatus())) {
                return accepted(latest);
            }
            throw new AgentConcurrentRunException(
                    "claim 失败或续跑已被认领", record.getResumeRequestId(), record.getSessionId());
        }

        AgentExecutionCommand agentRequest;
        try {
            agentRequest = buildContinuationRequest(record, userId);
        } catch (RuntimeException e) {
            log.error("{} ask-user resume context parse failed questionId={}",
                    record.getResumeRequestId(), record.getQuestionId(), e);
            resetResumeStatus(record, record.getResumeRequestId(), e);
            throw e;
        }
        try {
            activeAgentRunRegistry.begin(
                    agentRequest.getRequestId(), agentRequest.getSessionId(), userId);
            SessionInboxSupport.releaseHeldUserMessages(sessionInboxPort, agentRequest.getSessionId());
        } catch (RuntimeException e) {
            resetResumeStatus(record, agentRequest.getRequestId(), e);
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
                    AgentExecutorSupport.execute(dispatchExecutor, "askUserResume", agentRequest.getRequestId(),
                            () -> dispatchContinuation(record, agentRequest, deferredStream));
                } catch (AgentExecutorBusyException e) {
                    log.warn("{} deferred ask-user resume busy", agentRequest.getRequestId(), e);
                    cleanupFailedResume(record, agentRequest, deferredStream, e);
                } catch (RuntimeException e) {
                    log.error("{} deferred ask-user resume failed", agentRequest.getRequestId(), e);
                    cleanupFailedResume(record, agentRequest, deferredStream, e);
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
                resetResumeStatus(record, agentRequest.getRequestId(), e);
                notifyRunSettled(agentRequest);
            }
            throw e;
        }
    }

    private void cleanupFailedResume(UserQuestionRecord record,
                                     AgentExecutionCommand agentRequest,
                                     AgentStreamProjection projectingStream,
                                     RuntimeException error) {
        activeAgentRunRegistry.end(agentRequest.getRequestId());
        try {
            resetResumeStatus(record, agentRequest.getRequestId(), error);
            projectingStream.completeWithError(error);
        } finally {
            notifyRunSettled(agentRequest);
        }
    }

    private void resetResumeStatus(UserQuestionRecord record, String requestId, RuntimeException error) {
        try {
            userQuestionRepository.markStatus(record.getQuestionId(), UserQuestionStatuses.RESUME_PENDING);
        } catch (RuntimeException resetError) {
            log.error("{} ask-user resume status reset failed questionId={}",
                    requestId, record.getQuestionId(), resetError);
            error.addSuppressed(resetError);
        }
    }

    private static AgentQuerySubmitResult accepted(UserQuestionRecord record) {
        return AgentQuerySubmitResult.builder()
                .accepted(true)
                .sessionId(record.getSessionId())
                .requestId(record.getResumeRequestId())
                .build();
    }

    private void dispatchContinuation(UserQuestionRecord record,
                                      AgentExecutionCommand agentRequest,
                                      AgentStreamProjection projectingStream) {
        try {
            agentDispatchService.dispatch(agentRequest, projectingStream);
            userQuestionRepository.markStatus(record.getQuestionId(), UserQuestionStatuses.ANSWERED);
            GptQueryApplicationService.completeProjectionUnlessBackgroundRunning(
                    agentRequest, projectingStream, activeAgentRunRegistry, sessionInboxPort);
        } catch (Exception e) {
            log.error("{} ask-user resume failed questionId={}",
                    agentRequest.getRequestId(), record.getQuestionId(), e);
            userQuestionRepository.markStatus(record.getQuestionId(), UserQuestionStatuses.FAILED);
            if (projectingStream.isAborted()) {
                projectingStream.complete();
                GptQueryApplicationService.endRunUnlessBackground(agentRequest, activeAgentRunRegistry);
                return;
            }
            projectingStream.completeWithError(e);
            GptQueryApplicationService.endRunUnlessBackground(agentRequest, activeAgentRunRegistry);
        } finally {
            // end 之后复查：HITL 期间完成的后台通知由本轮的下一步 drain 或下一次唤醒处理。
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
            log.warn("{} ask-user resume settle check failed", agentRequest.getRequestId(), e);
        }
    }

    private AgentExecutionCommand buildContinuationRequest(UserQuestionRecord record, String userId) {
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
                .resumeQuestionId(record.getQuestionId())
                .resumeContextJson(record.getResumeContextJson())
                .build();
    }

    private String resolveTurnId(String sourceRequestId) {
        return conversationTurnIdResolver == null
                ? sourceRequestId
                : conversationTurnIdResolver.resolveForSource(sourceRequestId);
    }

    /**
     * 用真实答案替换 waiting 占位（或补齐缺失的）tool observation，保证 function-call 成对。
     */
    public static List<Message> appendAnswerObservation(List<Message> working,
                                                        UserQuestionRecord record) {
        List<Message> messages = working == null ? new ArrayList<>() : new ArrayList<>(working);
        if (record == null) {
            return messages;
        }
        String toolCallId = AskUserQuestionObservationSupport.resolveAskUserToolCallId(
                messages, record.getToolCallId());
        if (StringUtils.isBlank(toolCallId)) {
            return messages;
        }
        String observation = AskUserQuestionObservationSupport.buildAnswerObservation(
                record.getQuestions(), record.getAnswers(), record.getQuestionId());
        messages.removeIf(message -> message != null
                && message.getRole() == org.wwz.ai.domain.agent.runtime.enums.RoleType.TOOL
                && toolCallId.equals(message.getToolCallId()));
        messages.add(Message.toolMessage(observation, toolCallId, null));
        return messages;
    }

    /**
     * MCP InputRequired 的续跑不是“把答案写回 AskUserQuestion”，而是用原始
     * toolCallId 恢复同一次 MCP 调用，并用真实工具结果替换 waiting 占位。
     */
    public static List<Message> appendMcpResumeObservation(List<Message> working,
                                                            UserQuestionRecord record,
                                                            McpInput mcpInput,
                                                            McpToolExecutor mcpToolExecutor) {
        if (record == null || mcpInput == null) {
            return working == null ? new ArrayList<>() : new ArrayList<>(working);
        }
        if (mcpToolExecutor == null) {
            throw new IllegalStateException("MCP InputRequired 续跑缺少 McpToolExecutor");
        }
        String toolCallId = StringUtils.defaultIfBlank(record.getToolCallId(), mcpInput.getToolCallId());
        if (StringUtils.isBlank(toolCallId)) {
            throw new IllegalStateException("MCP InputRequired 续跑缺少 toolCallId");
        }
        if (StringUtils.isBlank(record.getToolCallId()) || StringUtils.isBlank(mcpInput.getToolCallId())
                || !StringUtils.equals(record.getToolCallId(), mcpInput.getToolCallId())) {
            throw new IllegalStateException("MCP InputRequired 续跑 toolCallId 不匹配");
        }
        if (StringUtils.isBlank(mcpInput.getMcpId())
                || StringUtils.isBlank(mcpInput.getToolName())
                || StringUtils.isBlank(mcpInput.getArgumentsJson())
                || StringUtils.isBlank(mcpInput.getRequestState())
                || StringUtils.isBlank(mcpInput.getRequestFingerprint())) {
            throw new IllegalStateException("MCP InputRequired 续跑上下文不完整");
        }
        String actualFingerprint = McpRequestFingerprint.of(
                mcpInput.getMcpId(), mcpInput.getToolName(), mcpInput.getArgumentsJson());
        if (!StringUtils.equals(actualFingerprint, mcpInput.getRequestFingerprint())) {
            throw new IllegalStateException("MCP InputRequired 续跑上下文 fingerprint 不匹配");
        }
        try {
            JSON.parseObject(mcpInput.getArgumentsJson());
        } catch (Exception e) {
            throw new IllegalStateException("MCP InputRequired 续跑参数快照损坏", e);
        }
        Map<String, Object> inputResponses = buildMcpInputResponses(record);
        ToolResultPayload payload = mcpToolExecutor.resumeTool(
                mcpInput, inputResponses, McpProgressListener.NOOP);
        ModelContent modelContent = payload == null ? null : payload.getModelContent();
        String observation = modelContent != null
                ? modelContent.text()
                : payload == null ? "" : StringUtils.defaultString(payload.getToolResult());
        if (StringUtils.isBlank(observation) && (modelContent == null || !modelContent.hasMedia())) {
            observation = "MCP tool returned no result.";
            modelContent = ModelContent.text(observation);
        }
        List<Message> messages = working == null ? new ArrayList<>() : new ArrayList<>(working);
        messages.removeIf(message -> message != null
                && message.getRole() == org.wwz.ai.domain.agent.runtime.enums.RoleType.TOOL
                && toolCallId.equals(message.getToolCallId()));
        messages.add(modelContent != null
                ? Message.toolMessage(modelContent, toolCallId)
                : Message.toolMessage(observation, toolCallId, null));
        return messages;
    }

    private static Map<String, Object> buildMcpInputResponses(UserQuestionRecord record) {
        Map<String, Object> responses = new LinkedHashMap<>();
        if (record == null || record.getQuestions() == null) {
            return responses;
        }
        Map<String, String> answers = record.getAnswers() == null ? Map.of() : record.getAnswers();
        for (Map<String, Object> question : record.getQuestions()) {
            if (question == null || question.get("mcpInputKey") == null) {
                continue;
            }
            String key = String.valueOf(question.get("mcpInputKey"));
            String answer = answers.get(String.valueOf(question.get("question")));
            if (StringUtils.isNotBlank(answer)) {
                responses.put(key, answer);
            }
        }
        return responses;
    }
}
