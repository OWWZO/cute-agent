package org.wwz.ai.test.domain.desktopcontrol;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationView;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.ledger.model.replay.ProjectedReplayEvent;
import org.wwz.ai.domain.agent.ledger.replay.projector.impl.RequestDesktopControlToolInvocationProjector;
import org.wwz.ai.domain.agent.runtime.stream.AgentStreamAccumulator;
import org.wwz.ai.domain.agent.runtime.desktopcontrol.DesktopControlRecord;
import org.wwz.ai.domain.agent.runtime.desktopcontrol.DesktopControlStatuses;
import org.wwz.ai.domain.agent.runtime.desktopcontrol.IDesktopControlRepository;

import java.util.List;
import java.util.Map;
import java.util.Optional;

public class RequestDesktopControlToolInvocationProjectorTest {

    @Test
    public void replayOmitsLiveStreamUrl() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .id(3L)
                .toolCallId("tool-call-desk-001")
                .toolName("RequestDesktopControl")
                .inputJson("{\"reason\":\"请登录\"}")
                .modelContentJson(ModelContent.text("{\"message\":\"桌面控制已交给用户。reason=请登录 controlId=dc_1\",\"status\":\"waiting_user_input\",\"reason\":\"请登录\",\"controlId\":\"dc_1\"}").toJson())
                .build();

        List<ProjectedReplayEvent> events = new RequestDesktopControlToolInvocationProjector()
                .project(invocation, List.of(), new AgentStreamAccumulator());

        Assert.assertEquals(1, events.size());
        Map<String, Object> response = castMap(events.get(0).getResultMap());
        Map<String, Object> payload = response;
        Assert.assertEquals("desktop_control", payload.get("messageType"));
        Assert.assertEquals("dc_1", payload.get("controlId"));
        Assert.assertEquals("请登录", payload.get("reason"));
        Assert.assertFalse(payload.containsKey("streamUrl"));
    }

    @Test
    public void usesPersistedCompletedStateWhenObservationIsWaiting() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .toolCallId("tool-call-desk-002")
                .sessionId("s1")
                .toolName("RequestDesktopControl")
                .inputJson("{\"reason\":\"请登录\"}")
                .modelContentJson(ModelContent.text("{\"status\":\"waiting_user_input\",\"reason\":\"请登录\",\"controlId\":\"dc_2\"}").toJson())
                .build();
        IDesktopControlRepository repository = new IDesktopControlRepository() {
            @Override
            public void insert(DesktopControlRecord record) {
            }

            @Override
            public Optional<DesktopControlRecord> findByControlId(String controlId) {
                return Optional.of(DesktopControlRecord.builder()
                        .controlId("dc_2")
                        .reason("请登录")
                        .streamUrl("https://stale.example/vnc.html")
                        .status(DesktopControlStatuses.COMPLETED)
                        .build());
            }

            @Override
            public Optional<DesktopControlRecord> findByResumeRequestId(String resumeRequestId) {
                return Optional.empty();
            }

            @Override
            public List<DesktopControlRecord> listOpenBySessionId(String sessionId) {
                return List.of();
            }

            @Override
            public boolean hasOpenBySessionId(String sessionId) {
                return false;
            }

            @Override
            public boolean casResumePending(String controlId, String userId, String resumeRequestId) {
                return false;
            }

            @Override
            public boolean casClaimResume(String resumeRequestId, String userId) {
                return false;
            }

            @Override
            public boolean markCompleted(String controlId, String userId) {
                return false;
            }

            @Override
            public boolean markStatus(String controlId, String status) {
                return false;
            }

            @Override
            public boolean casCancel(String controlId, String userId) {
                return false;
            }
        };

        List<ProjectedReplayEvent> events = new RequestDesktopControlToolInvocationProjector(repository)
                .project(invocation, List.of(), new AgentStreamAccumulator());
        Map<String, Object> payload = castMap(events.get(0).getResultMap());
        Assert.assertEquals("completed", payload.get("status"));
        Assert.assertEquals("COMPLETED", payload.get("persistenceStatus"));
        Assert.assertFalse(payload.containsKey("streamUrl"));
    }

    @Test
    public void replaySurvivesWhenYieldStateLookupThrows() {
        // 历史回放不能因附属状态读失败而中断：读不到就按 observation 里的痕迹投影
        ToolInvocationView invocation = ToolInvocationView.builder()
                .id(9L)
                .sessionId("s-boom")
                .toolCallId("tool-call-desk-009")
                .toolName("RequestDesktopControl")
                .inputJson("{\"reason\":\"请登录\"}")
                .modelContentJson(ModelContent.text("{\"controlId\":\"dc_9\",\"reason\":\"请登录\",\"status\":\"waiting_user_input\"}").toJson())
                .build();
        IDesktopControlRepository repository = new IDesktopControlRepository() {
            @Override
            public void insert(DesktopControlRecord record) {
            }

            @Override
            public Optional<DesktopControlRecord> findByControlId(String controlId) {
                throw new IllegalStateException("ledger read failed");
            }

            @Override
            public Optional<DesktopControlRecord> findByResumeRequestId(String resumeRequestId) {
                return Optional.empty();
            }

            @Override
            public List<DesktopControlRecord> listOpenBySessionId(String sessionId) {
                throw new IllegalStateException("ledger read failed");
            }

            @Override
            public boolean hasOpenBySessionId(String sessionId) {
                return false;
            }

            @Override
            public boolean casResumePending(String controlId, String userId, String resumeRequestId) {
                return false;
            }

            @Override
            public boolean casClaimResume(String resumeRequestId, String userId) {
                return false;
            }

            @Override
            public boolean markCompleted(String controlId, String userId) {
                return false;
            }

            @Override
            public boolean markStatus(String controlId, String status) {
                return false;
            }

            @Override
            public boolean casCancel(String controlId, String userId) {
                return false;
            }
        };

        List<ProjectedReplayEvent> events = new RequestDesktopControlToolInvocationProjector(repository)
                .project(invocation, List.of(), new AgentStreamAccumulator());

        Assert.assertEquals(1, events.size());
        Map<String, Object> payload = castMap(events.get(0).getResultMap());
        Assert.assertEquals("desktop_control", payload.get("messageType"));
        Assert.assertEquals("pending", payload.get("status"));
        Assert.assertEquals("dc_9", payload.get("controlId"));
        Assert.assertFalse(payload.containsKey("persistenceStatus"));
    }

    @Test
    public void failedInvocationWithoutObservationStatusReplaysAsCancelled() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .toolCallId("tool-call-desk-fail")
                .toolName("RequestDesktopControl")
                .inputJson("{\"reason\":\"请登录\"}")
                .toolResult("Error: 打开桌面失败")
                .status(org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants.STATUS_FAILED)
                .build();

        List<ProjectedReplayEvent> events = new RequestDesktopControlToolInvocationProjector()
                .project(invocation, List.of(), new AgentStreamAccumulator());

        Map<String, Object> payload = castMap(events.get(0).getResultMap());
        Assert.assertEquals("cancelled", payload.get("status"));
    }

    @Test
    public void failedObservationStatusReplaysAsCancelledEvenWhenInvocationSucceeded() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .toolCallId("tool-call-desk-fail-2")
                .toolName("RequestDesktopControl")
                .inputJson("{\"reason\":\"请登录\"}")
                .modelContentJson(ModelContent.text("{\"status\":\"failed\",\"reason\":\"请登录\",\"controlId\":\"dc_x\"}").toJson())
                .status(org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants.STATUS_SUCCESS)
                .build();

        List<ProjectedReplayEvent> events = new RequestDesktopControlToolInvocationProjector()
                .project(invocation, List.of(), new AgentStreamAccumulator());

        Map<String, Object> payload = castMap(events.get(0).getResultMap());
        Assert.assertEquals("cancelled", payload.get("status"));
    }

    @Test
    public void waitingObservationWithWaitingInputStatusStaysPending() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .toolCallId("tool-call-desk-wait")
                .toolName("RequestDesktopControl")
                .inputJson("{\"reason\":\"请登录\"}")
                .modelContentJson(ModelContent.text("{\"status\":\"waiting_user_input\",\"reason\":\"请登录\",\"controlId\":\"dc_w\"}").toJson())
                .status(org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants.STATUS_WAITING_INPUT)
                .build();

        List<ProjectedReplayEvent> events = new RequestDesktopControlToolInvocationProjector()
                .project(invocation, List.of(), new AgentStreamAccumulator());

        Map<String, Object> payload = castMap(events.get(0).getResultMap());
        Assert.assertEquals("pending", payload.get("status"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object value) {
        return (Map<String, Object>) value;
    }
}
