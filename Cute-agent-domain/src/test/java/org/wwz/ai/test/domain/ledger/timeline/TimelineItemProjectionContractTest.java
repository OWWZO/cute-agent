package org.wwz.ai.test.domain.ledger.timeline;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineItemProjection;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineItemView;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class TimelineItemProjectionContractTest {

    @Test
    public void uiIdentityContractIsNormalizedForLiveAndReplayShapes() {
        Map<String, Object> livePayload = new LinkedHashMap<>();
        livePayload.put("messageType", "task");
        livePayload.put("messageId", "msg-1");
        livePayload.put("requestId", "req-1");
        livePayload.put("toolCallId", "tool-1");
        livePayload.put("childSessionId", "child-session-1");
        livePayload.put("childRequestId", "child-req-1");
        livePayload.put("parentToolUseId", "parent-tool-1");
        livePayload.put("semanticRole", "TOOL_INTERNAL_LLM");
        livePayload.put("visibility", "INTERNAL");
        livePayload.put("producerToolCallId", "fetch-call-1");
        livePayload.put("conclusionEligible", false);
        livePayload.put("subAgentId", "sub-agent-1");
        livePayload.put("subAgentType", "general-purpose");
        livePayload.put("status", "success");
        livePayload.put("result", "done");
        Map<String, Object> replayPayload = flatReplayPayload(livePayload);

        TimelineItemView live = TimelineItemProjection.projectEvent(
                "req-1", "parent-session", 1, livePayload, "success", false);
        TimelineItemView replay = TimelineItemProjection.projectEvent(
                "req-1", "parent-session", 2, replayPayload, "success", false);

        Assert.assertEquals("tool:tool-1", live.getItemId());
        Assert.assertEquals(live.getItemId(), replay.getItemId());
        assertSameUiContract(live, replay);
        assertSameUiContract(live, TimelineItemProjection.projectEvent(
                "req-1", "parent-session", 3, livePayload, "running", true));
        Assert.assertNotEquals(replay.getItemId(), TimelineItemProjection.projectEvent(
                "req-1", "parent-session", 4,
                Map.of("messageType", "tool_call", "toolCallId", "tool-2"),
                "running", false).getItemId());
    }

    @Test
    public void missingIdentityStaysMissing() {
        TimelineItemView replay = TimelineItemProjection.projectEvent(
                "req-1", "session-1", 1,
                Map.of("messageType", "tool_call", "toolCallId", "tool-1"),
                "running", false);

        Map<String, Object> eventData = eventData(replay);
        Assert.assertFalse(eventData.containsKey("resultMap"));
        Assert.assertTrue(eventData.get("childSessionId") == null
                || String.valueOf(eventData.get("childSessionId")).isBlank());
        Assert.assertTrue(eventData.get("childRequestId") == null
                || String.valueOf(eventData.get("childRequestId")).isBlank());
        Assert.assertTrue(eventData.get("parentToolUseId") == null
                || String.valueOf(eventData.get("parentToolUseId")).isBlank());
    }

    @Test
    public void flatSubAgentDispatchKeepsAllIdentityFields() {
        Map<String, Object> event = Map.of(
                "messageType", "tool_call",
                "toolCallId", "nested-tool",
                "childSessionId", "child-session-2",
                "childRequestId", "child-req-2",
                "parentToolUseId", "parent-tool-1",
                "subAgentId", "sub-agent-2",
                "subAgentType", "general-purpose",
                "status", "running"
        );

        TimelineItemView view = TimelineItemProjection.projectEvent(
                "req-1", "parent-session", 1, event, "running", false);
        Map<String, Object> eventData = eventData(view);

        Assert.assertFalse(eventData.containsKey("resultMap"));
        Assert.assertEquals("child-session-2", eventData.get("childSessionId"));
        Assert.assertEquals("child-req-2", eventData.get("childRequestId"));
        Assert.assertEquals("parent-tool-1", eventData.get("parentToolUseId"));
        Assert.assertEquals("sub-agent-2", eventData.get("subAgentId"));
        Assert.assertEquals("general-purpose", eventData.get("subAgentType"));
    }

    @Test
    public void terminalStatusesAreStableAcrossFrameStatusChanges() {
        List<String> statuses = List.of("failed", "stopped", "timeout");
        for (String status : statuses) {
            Map<String, Object> payload = Map.of(
                    "messageType", "tool_call",
                    "toolCallId", "tool-" + status,
                    "status", status
            );
            TimelineItemView live = TimelineItemProjection.projectEvent(
                    "req-1", "session-1", 1, payload, "running", false);
            TimelineItemView replay = TimelineItemProjection.projectEvent(
                    "req-1", "session-1", 2, flatReplayPayload(payload), "success", true);
            Assert.assertEquals(live.getStatus(), replay.getStatus());
        }
    }

    private static void assertSameUiContract(TimelineItemView left, TimelineItemView right) {
        Assert.assertEquals(left.getRunId(), right.getRunId());
        Assert.assertEquals(left.getSessionId(), right.getSessionId());
        Assert.assertEquals(left.getItemId(), right.getItemId());
        Assert.assertEquals(left.getParentItemId(), right.getParentItemId());
        Assert.assertEquals(left.getAgentId(), right.getAgentId());
        Assert.assertEquals(left.getKind(), right.getKind());
        Assert.assertEquals(left.getStatus(), right.getStatus());
        assertSameUiEventData(eventData(left), eventData(right));
    }

    private static void assertSameUiEventData(Map<String, Object> left, Map<String, Object> right) {
        for (String key : List.of(
                "eventId", "runId", "sessionId", "itemId", "parentItemId",
                "messageType", "messageId", "requestId", "toolCallId",
                "parentToolUseId", "subAgentId", "subAgentType",
                "childSessionId", "childRequestId", "status", "itemStatus",
                "semanticRole", "visibility", "producerToolCallId",
                "conclusionEligible", "delta", "responseAll")) {
            Assert.assertEquals(key, left.get(key), right.get(key));
        }
    }

    private static Map<String, Object> flatReplayPayload(Map<String, Object> source) {
        Map<String, Object> payload = new LinkedHashMap<>(source);
        payload.putIfAbsent("taskId", "task-1");
        payload.putIfAbsent("taskOrder", 1);
        payload.putIfAbsent("messageOrder", 1);
        return payload;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> eventData(TimelineItemView view) {
        Object value = view.getPayload().get("eventData");
        Assert.assertTrue(value instanceof Map<?, ?>);
        return new LinkedHashMap<>((Map<String, Object>) value);
    }

}
