package org.wwz.ai.application.agent.conversation;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class SessionProjectionTest {

    @Test
    public void upsertAddsRowAndSnapshotIsSorted() {
        SessionProjection projection = empty();

        projection.upsert(row("b", ConversationRowKind.ASSISTANT_TEXT, 20, "b"));
        projection.upsert(row("a", ConversationRowKind.ASSISTANT_TEXT, 10, "a"));

        ConversationSnapshot snapshot = projection.snapshot();
        Assert.assertEquals(2, snapshot.getRows().size());
        Assert.assertEquals("a", snapshot.getRows().get(0).getRowId());
        Assert.assertEquals("b", snapshot.getRows().get(1).getRowId());
    }

    @Test
    public void appendTextAddsToExistingAssistantRow() {
        SessionProjection projection = empty();
        projection.upsert(row("llm:1", ConversationRowKind.ASSISTANT_TEXT, 10, "hello "));

        List<ConversationDelta> deltas = projection.appendText("llm:1", "world");

        Assert.assertEquals(1, deltas.size());
        Assert.assertEquals(ConversationDelta.OP_APPEND_TEXT, deltas.get(0).getOp());
        Assert.assertEquals("world", deltas.get(0).getText());
        Assert.assertEquals("hello world", projection.row("llm:1").getPayload().get("text"));
    }

    @Test
    public void terminalStatusIsNotReopened() {
        SessionProjection projection = empty();
        projection.upsert(row("tool:1", ConversationRowKind.TOOL_CALL, 10, null,
                ConversationRowStatus.COMPLETED));

        projection.upsert(row("tool:1", ConversationRowKind.TOOL_CALL, 10, null,
                ConversationRowStatus.RUNNING));

        Assert.assertEquals(ConversationRowStatus.COMPLETED,
                projection.row("tool:1").getStatus());
    }

    @Test
    public void toolStreamDraftIsAbsorbedIntoCanonicalToolRow() {
        SessionProjection projection = empty();
        projection.upsert(toolRow("tool:stream:abc", null, "stream:abc",
                "{\"command\":\"l", ConversationRowStatus.RUNNING, "Bash"));

        List<ConversationDelta> deltas = projection.upsert(
                toolRow("tool:call-1", "call-1", "stream:abc",
                        "{\"command\":\"ls\"}", ConversationRowStatus.RUNNING, null));

        Assert.assertTrue(deltas.stream()
                .anyMatch(delta -> ConversationDelta.OP_REMOVE_ROW.equals(delta.getOp())
                        && "tool:stream:abc".equals(delta.getRowId())));
        Assert.assertNull(projection.row("tool:stream:abc"));
        ConversationRow canonical = projection.row("tool:call-1");
        Assert.assertNotNull(canonical);
        Assert.assertEquals("Bash", canonical.getPayload().get("toolName"));
        Assert.assertEquals("{\"command\":\"ls\"}", canonical.getPayload().get("argumentsText"));
    }

    @Test
    public void completedToolKeepsIdentityWhenLateDeltaArrives() {
        SessionProjection projection = empty();
        projection.upsert(toolRow("tool:call-1", "call-1", null,
                "{\"command\":\"ls\"}", ConversationRowStatus.COMPLETED, "Bash"));

        projection.upsert(toolRow("tool:call-1", "call-1", null,
                "{\"command\":\"ls -al\"}", ConversationRowStatus.RUNNING, null));

        ConversationRow row = projection.row("tool:call-1");
        Assert.assertEquals(ConversationRowStatus.COMPLETED, row.getStatus());
        Assert.assertEquals("Bash", row.getPayload().get("toolName"));
        Assert.assertEquals("{\"command\":\"ls -al\"}", row.getPayload().get("argumentsText"));
    }

    @Test
    public void canonicalToolRowIsNotRemovedWhenStreamKeyEqualsToolCallId() {
        SessionProjection projection = empty();
        projection.upsert(toolRow("tool:call-1", "call-1", "call-1",
                "{\"command\":\"ls\"}", ConversationRowStatus.RUNNING, "Bash"));

        List<ConversationDelta> deltas = projection.upsert(
                toolRow("tool:call-1", "call-1", "call-1",
                        "{\"command\":\"ls -al\"}", ConversationRowStatus.RUNNING, null));

        Assert.assertFalse(deltas.stream()
                .anyMatch(delta -> ConversationDelta.OP_REMOVE_ROW.equals(delta.getOp())));
        Assert.assertNotNull(projection.row("tool:call-1"));
        Assert.assertEquals("{\"command\":\"ls -al\"}",
                projection.row("tool:call-1").getPayload().get("argumentsText"));
    }

    @Test
    public void terminalDraftStatusSurvivesCanonicalAbsorption() {
        SessionProjection projection = empty();
        projection.upsert(toolRow("tool:stream:abc", null, "stream:abc",
                "{\"command\":\"ls\"}", ConversationRowStatus.COMPLETED, "Bash"));

        projection.upsert(toolRow("tool:call-1", "call-1", "stream:abc",
                "{\"command\":\"ls\"}", ConversationRowStatus.RUNNING, null));

        Assert.assertNull(projection.row("tool:stream:abc"));
        Assert.assertEquals(ConversationRowStatus.COMPLETED,
                projection.row("tool:call-1").getStatus());
    }

    @Test
    public void finalAnswerRemovesDuplicatedAssistantRow() {
        SessionProjection projection = empty();
        projection.upsert(row("llm:1", ConversationRowKind.ASSISTANT_TEXT, 10, "done"));

        List<ConversationDelta> deltas = projection.upsert(
                row("run:req-1:final", ConversationRowKind.ASSISTANT_TEXT, 11, "done"));

        Assert.assertTrue(deltas.stream()
                .anyMatch(delta -> ConversationDelta.OP_REMOVE_ROW.equals(delta.getOp())
                        && "llm:1".equals(delta.getRowId())));
        Assert.assertNull(projection.row("llm:1"));
        Assert.assertNotNull(projection.row("run:req-1:final"));
    }

    @Test
    public void canonicalSubagentRowRemovesPromotedDispatchRow() {
        SessionProjection projection = empty();
        projection.upsert(subagent("tool:call-1", "sub_1"));

        projection.upsert(subagent("subagent:sub_1", "sub_1"));

        Assert.assertNull(projection.row("tool:call-1"));
        Assert.assertNotNull(projection.row("subagent:sub_1"));
    }

    @Test
    public void promotedDispatchRowIsSkippedWhenCanonicalExists() {
        SessionProjection projection = empty();
        projection.upsert(subagent("subagent:sub_1", "sub_1"));

        projection.upsert(subagent("tool:call-1", "sub_1"));

        Assert.assertNull(projection.row("tool:call-1"));
        Assert.assertEquals(1, projection.snapshot().getRows().size());
    }

    @Test
    public void seqIncrementsPerDelta() {
        SessionProjection projection = empty();
        long before = projection.seq();

        Assert.assertEquals(before + 1, projection.nextSeq());
        Assert.assertEquals(before + 2, projection.nextSeq());
        Assert.assertEquals(before + 2, projection.snapshot().getSeq());
    }

    @Test
    public void toolRowUpgradesToSubagentWhenIdentityArrivesLater() {
        SessionProjection projection = empty();
        projection.upsert(row("tool:call-1", ConversationRowKind.TOOL_CALL, 10, null,
                ConversationRowStatus.RUNNING));

        projection.upsert(subagent("tool:call-1", "sub_1"));

        ConversationRow row = projection.row("tool:call-1");
        Assert.assertEquals(ConversationRowKind.SUBAGENT, row.getKind());
        Assert.assertEquals("sub_1", row.getPayload().get("childSessionId"));
    }

    @Test
    public void canonicalFinalRowAbsorbsPromotedIdentityByToolCallId() {
        SessionProjection projection = empty();
        projection.upsert(subagentWithTool("tool:call-message-1", "call-1", "sub_1"));

        projection.upsert(subagentWithTool("subagent:call-1:final", "call-1", null));

        Assert.assertNull(projection.row("tool:call-message-1"));
        ConversationRow canonical = projection.row("subagent:call-1:final");
        Assert.assertNotNull(canonical);
        Assert.assertEquals("sub_1", canonical.getPayload().get("childSessionId"));
        Assert.assertEquals(1, projection.snapshot().getRows().size());
    }

    @Test
    public void promotedRowArrivingAfterCanonicalOnlyMergesIdentity() {
        SessionProjection projection = empty();
        projection.upsert(subagentWithTool("subagent:call-1:final", "call-1", null));

        projection.upsert(subagentWithTool("tool:call-message-1", "call-1", "sub_1"));

        Assert.assertNull(projection.row("tool:call-message-1"));
        Assert.assertEquals("sub_1",
                projection.row("subagent:call-1:final").getPayload().get("childSessionId"));
        Assert.assertEquals(1, projection.snapshot().getRows().size());
    }

    private SessionProjection empty() {
        return SessionProjection.rebuild(
                "session-1", List.of(), false, ConversationRowStatus.RUNNING, null);
    }

    private ConversationRow row(String rowId, ConversationRowKind kind, long orderKey, String text) {
        return row(rowId, kind, orderKey, text, ConversationRowStatus.RUNNING);
    }

    private ConversationRow row(String rowId,
                                ConversationRowKind kind,
                                long orderKey,
                                String text,
                                ConversationRowStatus status) {
        Map<String, Object> payload = new LinkedHashMap<>();
        if (text != null) {
            payload.put("text", text);
        }
        return ConversationRow.builder()
                .rowId(rowId)
                .entityId(rowId)
                .sessionId("session-1")
                .runId("req-1")
                .turnId("req-1")
                .kind(kind)
                .status(status)
                .orderKey(orderKey)
                .payload(payload)
                .build();
    }

    private ConversationRow subagent(String rowId, String childSessionId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("childSessionId", childSessionId);
        return ConversationRow.builder()
                .rowId(rowId)
                .entityId(rowId)
                .sessionId("session-1")
                .runId("req-1")
                .turnId("req-1")
                .kind(ConversationRowKind.SUBAGENT)
                .status(ConversationRowStatus.RUNNING)
                .orderKey(10)
                .payload(payload)
                .build();
    }

    private ConversationRow toolRow(String rowId,
                                    String toolCallId,
                                    String streamToolKey,
                                    String argumentsText,
                                    ConversationRowStatus status,
                                    String toolName) {
        Map<String, Object> payload = new LinkedHashMap<>();
        if (toolCallId != null) {
            payload.put("toolCallId", toolCallId);
        }
        if (streamToolKey != null) {
            payload.put("streamToolKey", streamToolKey);
        }
        if (argumentsText != null) {
            payload.put("argumentsText", argumentsText);
        }
        if (toolName != null) {
            payload.put("toolName", toolName);
        }
        return ConversationRow.builder()
                .rowId(rowId)
                .entityId(rowId)
                .sessionId("session-1")
                .runId("req-1")
                .turnId("req-1")
                .kind(ConversationRowKind.TOOL_CALL)
                .status(status)
                .orderKey(10)
                .payload(payload)
                .build();
    }

    private ConversationRow subagentWithTool(String rowId,
                                             String toolCallId,
                                             String childSessionId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("toolCallId", toolCallId);
        if (childSessionId != null) {
            payload.put("childSessionId", childSessionId);
        }
        return ConversationRow.builder()
                .rowId(rowId)
                .entityId(rowId)
                .sessionId("session-1")
                .runId("req-1")
                .turnId("req-1")
                .kind(ConversationRowKind.SUBAGENT)
                .status(ConversationRowStatus.RUNNING)
                .orderKey(10)
                .payload(payload)
                .build();
    }
}
