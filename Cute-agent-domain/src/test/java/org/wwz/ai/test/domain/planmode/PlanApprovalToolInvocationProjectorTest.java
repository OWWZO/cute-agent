package org.wwz.ai.test.domain.planmode;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationView;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.ledger.model.replay.ProjectedReplayEvent;
import org.wwz.ai.domain.agent.ledger.replay.projector.impl.PlanApprovalToolInvocationProjector;
import org.wwz.ai.domain.agent.runtime.planmode.IPlanApprovalRepository;
import org.wwz.ai.domain.agent.runtime.planmode.PlanApprovalDecision;
import org.wwz.ai.domain.agent.runtime.planmode.PlanApprovalRecord;
import org.wwz.ai.domain.agent.runtime.stream.AgentStreamAccumulator;

import java.util.List;
import java.util.Map;
import java.util.Optional;

public class PlanApprovalToolInvocationProjectorTest {

    @Test
    public void projectsPendingApprovalWithPlanContentAndRelativePath() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .toolCallId("tool-call-plan-001")
                .toolName("ExitPlanMode")
                .inputJson("{\"plan\":\"## Plan A\"}")
                .modelContentJson(ModelContent.text("{\"approvalId\":\"pa_1\",\"status\":\"waiting_user_input\",\"plan\":\"## Plan A\"}").toJson())
                .build();
        PlanApprovalRecord persisted = PlanApprovalRecord.builder()
                .approvalId("pa_1")
                .status("PENDING")
                .planContent("## Plan A")
                .planFilePath("D:/workspace/.cute/plan.md")
                .build();

        List<ProjectedReplayEvent> events = new PlanApprovalToolInvocationProjector(
                repository(persisted)).project(invocation, List.of(), new AgentStreamAccumulator());

        Map<String, Object> payload = payloadOf(events);
        Assert.assertEquals("plan_approval", payload.get("messageType"));
        Assert.assertEquals("pa_1", payload.get("approvalId"));
        Assert.assertEquals("## Plan A", payload.get("planContent"));
        Assert.assertEquals(".cute/plan.md", payload.get("planFilePath"));
        Assert.assertEquals("pending", payload.get("status"));
    }

    @Test
    public void projectsPersistedDecisionAsDecided() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .toolCallId("tool-call-plan-002")
                .toolName("ExitPlanMode")
                .inputJson("{}")
                .modelContentJson(ModelContent.text("{\"approvalId\":\"pa_2\",\"status\":\"waiting_user_input\"}").toJson())
                .build();
        PlanApprovalRecord persisted = PlanApprovalRecord.builder()
                .approvalId("pa_2")
                .status("ANSWERED")
                .planContent("## Plan B")
                .decision(PlanApprovalDecision.builder()
                        .approved(true)
                        .editedPlanContent("## Plan B edited")
                        .build())
                .build();

        List<ProjectedReplayEvent> events = new PlanApprovalToolInvocationProjector(
                repository(persisted)).project(invocation, List.of(), new AgentStreamAccumulator());

        Map<String, Object> payload = payloadOf(events);
        Assert.assertEquals("decided", payload.get("status"));
        Assert.assertEquals(true, payload.get("approved"));
        Assert.assertEquals("## Plan B edited", payload.get("editedPlanContent"));
    }

    @Test
    public void fallsBackToObservationPlanWhenRepositoryIsUnavailable() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .toolCallId("tool-call-plan-003")
                .toolName("ExitPlanMode")
                .inputJson("{\"plan\":\"## Plan C\"}")
                .modelContentJson(ModelContent.text("{\"status\":\"waiting_user_input\"}").toJson())
                .build();

        List<ProjectedReplayEvent> events = new PlanApprovalToolInvocationProjector()
                .project(invocation, List.of(), new AgentStreamAccumulator());

        Map<String, Object> payload = payloadOf(events);
        Assert.assertEquals("plan_approval", payload.get("messageType"));
        Assert.assertEquals("## Plan C", payload.get("planContent"));
        Assert.assertEquals("pending", payload.get("status"));
    }

    private Map<String, Object> payloadOf(List<ProjectedReplayEvent> events) {
        Assert.assertEquals(1, events.size());
        return castMap(events.get(0).getResultMap());
    }

    private IPlanApprovalRepository repository(PlanApprovalRecord record) {
        return new IPlanApprovalRepository() {
            @Override public void insert(PlanApprovalRecord value) { }
            @Override public Optional<PlanApprovalRecord> findByApprovalId(String approvalId) {
                return record != null && record.getApprovalId().equals(approvalId)
                        ? Optional.of(record)
                        : Optional.empty();
            }
            @Override public Optional<PlanApprovalRecord> findByResumeRequestId(String resumeRequestId) { return Optional.empty(); }
            @Override public List<PlanApprovalRecord> listOpenBySessionId(String sessionId) { return List.of(); }
            @Override public boolean hasOpenBySessionId(String sessionId) { return false; }
            @Override public boolean casDecidePending(String approvalId, String userId, PlanApprovalDecision decision, String resumeRequestId) { return false; }
            @Override public boolean casClaimResume(String resumeRequestId, String userId) { return false; }
            @Override public boolean markAnswered(String approvalId) { return false; }
            @Override public boolean markStatus(String approvalId, String status) { return false; }
            @Override public boolean casCancel(String approvalId, String userId) { return false; }
            @Override public int cancelBySourceRequestId(String sourceRequestId, String reason) { return 0; }
        };
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> castMap(Object value) {
        return (Map<String, Object>) value;
    }
}
