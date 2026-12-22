package org.wwz.ai.domain.agent.runtime.planmode;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerRunSupport;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationFinishRecord;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.memory.SessionWorkingMemoryService;
import org.wwz.ai.domain.agent.runtime.yield.PendingYieldToolCalls;
import org.wwz.ai.domain.agent.runtime.command.AgentExecutionCommand;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.agent.ReActAgent;
import org.wwz.ai.domain.agent.runtime.yieldcard.AfterCommitCardSender;
import org.wwz.ai.domain.agent.runtime.tool.common.planmode.TaskToolNames;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * ExitPlanMode 让步收口：事务内写 approval + working_memory + WAITING_INPUT，提交后再发卡片。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PlanApprovalYieldService {

    private static final long DEFAULT_TIMEOUT_MINUTES = 30L;

    private final IPlanApprovalRepository planApprovalRepository;
    private final SessionWorkingMemoryService sessionWorkingMemoryService;
    private final AfterCommitCardSender afterCommitCardSender;

    @Transactional(rollbackFor = Exception.class)
    public PlanApprovalRecord yieldAndNotify(AgentContext agentContext,
                                             ReActAgent executor,
                                             AgentExecutionCommand request,
                                             PlanApprovalRequiredException signal,
                                             String entryAgent) {
        if (agentContext == null || signal == null) {
            throw new IllegalStateException("yield requires agentContext and signal");
        }
        String approvalId = "pa_" + UUID.randomUUID().toString().replace("-", "");
        Long runId = agentContext.getAgentRunState() == null ? null : agentContext.getAgentRunState().getRunId();
        String waitingObservation = PlanApprovalObservationSupport.buildWaitingObservation(
                signal.getPlanContent(), approvalId);
        String toolCallId = PlanApprovalObservationSupport.resolveExitPlanToolCallId(
                executor == null || executor.getMemory() == null ? null : executor.getMemory().getMessages(),
                signal.getToolCallId());
        // yield 时 memory 只有 assistant.tool_calls、尚无 tool result；先补 waiting 占位，避免网关 400。
        PendingYieldToolCalls.appendWaitingToolResult(
                executor == null || executor.getMemory() == null ? null : executor.getMemory().getMessages(),
                toolCallId,
                waitingObservation);
        Long toolInvocationId = null;
        if (agentContext.getAgentRunState() != null && StringUtils.isNotBlank(toolCallId)) {
            toolInvocationId = agentContext.getAgentRunState().resolveToolInvocationId(toolCallId);
        }
        PlanApprovalResumeContext resumeContext = PlanApprovalResumeContext.from(agentContext, request, entryAgent);
        String userId = request == null ? null : request.getUserId();

        PlanApprovalRecord record = PlanApprovalRecord.builder()
                .approvalId(approvalId)
                .userId(userId)
                .sessionId(agentContext.getSessionId())
                .sourceRunId(runId)
                .sourceRequestId(agentContext.getRequestId())
                .toolInvocationId(toolInvocationId)
                .toolCallId(toolCallId)
                .planContent(signal.getPlanContent())
                .planFilePath(signal.getPlanFilePath())
                .status(PlanApprovalStatuses.PENDING)
                .expiresAt(LocalDateTime.now().plusMinutes(DEFAULT_TIMEOUT_MINUTES))
                .resumeContextJson(PlanApprovalResumeContext.toJson(resumeContext))
                .build();

        planApprovalRepository.insert(record);
        if (executor != null) {
            sessionWorkingMemoryService.persistTurn(
                    agentContext.getSessionId(),
                    agentContext.getRequestId(),
                    runId,
                    entryAgent,
                    executor.exportWorkingMemoryDelta()
            );
        }
        if (toolInvocationId != null && agentContext.getExecutionRecorder() != null) {
            agentContext.getExecutionRecorder().finishToolInvocationWithoutTimeline(ToolInvocationFinishRecord.builder()
                    .toolInvocationId(toolInvocationId)
                    .runId(runId)
                    .requestId(ExecutionLedgerRunSupport.ledgerRequestId(agentContext))
                    .sessionId(agentContext.getSessionId())
                    .toolCallId(toolCallId)
                    .toolName(TaskToolNames.EXIT_PLAN_MODE)
                    .status(ExecutionLedgerConstants.STATUS_WAITING_INPUT)
                    .modelContentJson(ModelContent.text(waitingObservation).toJson())
                    .finishedAt(LocalDateTime.now())
                    .build());
        }
        ExecutionLedgerRunSupport.finishRun(
                agentContext,
                ExecutionLedgerConstants.STATUS_WAITING_INPUT,
                null,
                "WAITING_PLAN_APPROVAL",
                "等待用户批准 exit_plan_mode 计划"
        );
        afterCommitCardSender.send(agentContext, record.getApprovalId(), "plan_approval", () -> PlanApprovalObservationSupport.toClientPayload(record));
        log.info("{} yielded PlanApproval approvalId={} toolCallId={}",
                agentContext.getRequestId(), approvalId, toolCallId);
        return record;
    }

}
