package org.wwz.ai.test.application.agent.planmode;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.application.agent.run.AgentRunLaunchGate;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.runtime.cancel.ActiveAgentRunRegistry;
import org.wwz.ai.domain.agent.runtime.planmode.IPlanApprovalRepository;
import org.wwz.ai.domain.agent.runtime.planmode.PlanApprovalStatuses;
import org.wwz.ai.types.agent.user.UserRequestContext;

import java.util.Optional;
import org.wwz.ai.application.agent.planmode.PlanApprovalResumeApplicationService;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall;
import org.wwz.ai.domain.agent.runtime.planmode.PlanApprovalDecision;
import org.wwz.ai.domain.agent.runtime.planmode.PlanApprovalRecord;

import java.util.List;

public class PlanApprovalResumeApplicationServiceTest {

    @After
    public void clearUserContext() {
        UserRequestContext.clear();
    }

    @Test
    public void resumingDuplicateResumeIsIdempotentAccepted() {
        PlanApprovalRecord record = PlanApprovalRecord.builder()
                .approvalId("pa_1")
                .resumeRequestId("resume-1")
                .sessionId("session-1")
                .userId("user-1")
                .status(PlanApprovalStatuses.RESUMING)
                .build();
        IPlanApprovalRepository repository = Mockito.mock(IPlanApprovalRepository.class);
        Mockito.when(repository.findByResumeRequestId("resume-1"))
                .thenReturn(Optional.of(record));
        ConversationSessionAuthorizationService authorization =
                new ConversationSessionAuthorizationService(null, null, null) {
                    @Override
                    public DialogueSession ensureInteractiveSessionAccessible(String userId, String sessionId) {
                        return DialogueSession.builder().sessionId(sessionId).userId(userId).build();
                    }
                };
        PlanApprovalResumeApplicationService service = new PlanApprovalResumeApplicationService(
                repository, null, authorization, new ActiveAgentRunRegistry(), null,
                new AgentRunLaunchGate(0), null, null, null);
        UserRequestContext.bind("user-1");

        // 刷新/双击重复提交：两次都 accepted，不抛 409，也不重复 claim。
        Assert.assertTrue(service.resume("resume-1").isAccepted());
        Assert.assertTrue(service.resume("resume-1").isAccepted());
        Assert.assertEquals(PlanApprovalStatuses.RESUMING, record.getStatus());
        Mockito.verify(repository, Mockito.never()).casClaimResume(Mockito.anyString(), Mockito.anyString());
    }

    @Test
    public void appendDecisionObservationRepairsMissingToolCallId() {
        ToolCall exitPlanMode = ToolCall.builder()
                .id("")
                .type("function")
                .function(ToolCall.Function.builder()
                        .name("exit_plan_mode")
                        .arguments("{}")
                        .build())
                .build();
        List<Message> working = List.of(
                Message.fromToolCalls("submit plan", List.of(exitPlanMode)),
                Message.toolMessage(
                        "{\"tool\":\"exit_plan_mode\",\"status\":\"waiting_user_input\"}",
                        "",
                        null)
        );
        PlanApprovalRecord record = PlanApprovalRecord.builder()
                .approvalId("pa_1")
                .planContent("## Approved plan")
                .decision(PlanApprovalDecision.builder().approved(true).build())
                .build();

        List<Message> result = PlanApprovalResumeApplicationService.appendDecisionObservation(
                working, record);

        Assert.assertEquals(2, result.size());
        Message observation = result.get(1);
        Assert.assertNotNull(observation.getToolCallId());
        Assert.assertFalse(observation.getToolCallId().isBlank());
        Assert.assertTrue(observation.getContent().contains("Approved Plan"));
    }
}
