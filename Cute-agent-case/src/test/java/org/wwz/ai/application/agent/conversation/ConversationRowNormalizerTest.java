package org.wwz.ai.application.agent.conversation;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class ConversationRowNormalizerTest {

    @Test
    public void keepsOnlyFinalRowWhenLastAssistantTextIsDuplicated() {
        List<ConversationRow> normalized = ConversationRowNormalizer.normalize(List.of(
                assistant("llm:1", "run-1", 11, "done", ConversationRowStatus.COMPLETED),
                assistant("run:run-1:final", "run-1", 12, "done", ConversationRowStatus.COMPLETED)
        ));

        Assert.assertEquals(1, normalized.size());
        Assert.assertEquals("run:run-1:final", normalized.get(0).getRowId());
    }

    @Test
    public void prefersAssistantResponseRowOverSyntheticRunFinal() {
        List<ConversationRow> normalized = ConversationRowNormalizer.normalize(List.of(
                finalAssistant("llm:1", "run-1", 11, "done"),
                assistant("run:run-1:final", "run-1", 12, "done", ConversationRowStatus.COMPLETED)
        ));

        Assert.assertEquals(1, normalized.size());
        Assert.assertEquals("llm:1", normalized.get(0).getRowId());
        Assert.assertEquals("final", normalized.get(0).getPayload().get("phase"));
    }

    @Test
    public void syntheticFinalInheritsAssistantResponseIdFromDuplicatedResponse() {
        ConversationRow response =
                assistant("llm:1", "run-1", 11, "done", ConversationRowStatus.COMPLETED);
        response.setAssistantResponseId("llm:1");
        ConversationRow finalRow =
                assistant("run:run-1:final", "run-1", 12, "done", ConversationRowStatus.COMPLETED);
        finalRow.getPayload().put("phase", "final");
        finalRow.setAssistantResponseId("run-1");

        List<ConversationRow> normalized = ConversationRowNormalizer.normalize(
                List.of(response, finalRow));

        Assert.assertEquals(1, normalized.size());
        Assert.assertEquals("run:run-1:final", normalized.get(0).getRowId());
        Assert.assertEquals("llm:1", normalized.get(0).getAssistantResponseId());
    }

    @Test
    public void keepsBothRowsWhenFinalTextDiffers() {
        List<ConversationRow> normalized = ConversationRowNormalizer.normalize(List.of(
                assistant("llm:1", "run-1", 11, "half", ConversationRowStatus.COMPLETED),
                assistant("run:run-1:final", "run-1", 12, "full answer", ConversationRowStatus.COMPLETED)
        ));

        Assert.assertEquals(2, normalized.size());
    }

    @Test
    public void subagentRowReplacesItsDispatchToolRow() {
        ConversationRow tool = ConversationRow.builder()
                .rowId("tool:call-1")
                .runId("run-1")
                .kind(ConversationRowKind.TOOL_CALL)
                .status(ConversationRowStatus.RUNNING)
                .orderKey(10)
                .payload(new LinkedHashMap<>(Map.of("childSessionId", "sub_1")))
                .build();
        ConversationRow subagent = ConversationRow.builder()
                .rowId("subagent:sub_1")
                .runId("run-1")
                .kind(ConversationRowKind.SUBAGENT)
                .status(ConversationRowStatus.RUNNING)
                .orderKey(11)
                .payload(new LinkedHashMap<>(Map.of("childSessionId", "sub_1")))
                .build();

        List<ConversationRow> normalized = ConversationRowNormalizer.normalize(List.of(tool, subagent));

        Assert.assertEquals(1, normalized.size());
        Assert.assertEquals("subagent:sub_1", normalized.get(0).getRowId());
    }

    @Test
    public void toolRowSurvivesWhenNoSubagentRowExists() {
        ConversationRow tool = ConversationRow.builder()
                .rowId("tool:call-1")
                .runId("run-1")
                .kind(ConversationRowKind.TOOL_CALL)
                .status(ConversationRowStatus.COMPLETED)
                .orderKey(10)
                .payload(new LinkedHashMap<>(Map.of("childSessionId", "sub_1")))
                .build();

        Assert.assertEquals(1, ConversationRowNormalizer.normalize(List.of(tool)).size());
    }

    @Test
    public void canonicalSubagentRowWinsOverPromotedDispatchRow() {
        ConversationRow promoted = ConversationRow.builder()
                .rowId("tool:call-1")
                .runId("run-1")
                .kind(ConversationRowKind.SUBAGENT)
                .status(ConversationRowStatus.COMPLETED)
                .orderKey(10)
                .payload(new LinkedHashMap<>(Map.of("childSessionId", "sub_1")))
                .build();
        ConversationRow canonical = ConversationRow.builder()
                .rowId("subagent:sub_1")
                .runId("run-1")
                .kind(ConversationRowKind.SUBAGENT)
                .status(ConversationRowStatus.COMPLETED)
                .orderKey(11)
                .payload(new LinkedHashMap<>(Map.of("childSessionId", "sub_1")))
                .build();

        List<ConversationRow> normalized =
                ConversationRowNormalizer.normalize(List.of(promoted, canonical));

        Assert.assertEquals(1, normalized.size());
        Assert.assertEquals("subagent:sub_1", normalized.get(0).getRowId());
    }

    @Test
    public void terminalStatusIsNotReopenedByLateFrame() {
        ConversationRow completed = assistant("llm:1", "run-1", 11, "a", ConversationRowStatus.COMPLETED);
        ConversationRow late = assistant("llm:1", "run-1", 11, "a", ConversationRowStatus.RUNNING);

        List<ConversationRow> normalized = ConversationRowNormalizer.normalize(List.of(completed, late));

        Assert.assertEquals(ConversationRowStatus.COMPLETED, normalized.get(0).getStatus());
    }

    @Test
    public void canonicalFinalRowAbsorbsDispatchIdentityByToolCallId() {
        ConversationRow promoted = ConversationRow.builder()
                .rowId("tool:call-message-1")
                .runId("run-1")
                .kind(ConversationRowKind.SUBAGENT)
                .status(ConversationRowStatus.COMPLETED)
                .orderKey(10)
                .payload(new LinkedHashMap<>(Map.of(
                        "toolCallId", "call-1",
                        "childSessionId", "sub_1",
                        "childRequestId", "sub_1:req")))
                .build();
        ConversationRow canonical = ConversationRow.builder()
                .rowId("subagent:call-1:final")
                .runId("run-1")
                .kind(ConversationRowKind.SUBAGENT)
                .status(ConversationRowStatus.COMPLETED)
                .orderKey(11)
                .payload(new LinkedHashMap<>(Map.of(
                        "toolCallId", "call-1",
                        "summary", "CHILD_OK")))
                .build();

        List<ConversationRow> normalized =
                ConversationRowNormalizer.normalize(List.of(promoted, canonical));

        Assert.assertEquals(1, normalized.size());
        ConversationRow row = normalized.get(0);
        Assert.assertEquals("subagent:call-1:final", row.getRowId());
        Assert.assertEquals("sub_1", row.getPayload().get("childSessionId"));
        Assert.assertEquals("sub_1:req", row.getPayload().get("childRequestId"));
        Assert.assertEquals("CHILD_OK", row.getPayload().get("summary"));
    }

    @Test
    public void dispatchIdentityStillJoinsWhenLedgerRunIdsDiffer() {
        ConversationRow promoted = ConversationRow.builder()
                .rowId("tool:call-message-1")
                .runId("run-1")
                .kind(ConversationRowKind.SUBAGENT)
                .status(ConversationRowStatus.COMPLETED)
                .orderKey(10)
                .payload(new LinkedHashMap<>(Map.of(
                        "toolCallId", "call-1",
                        "childSessionId", "sub_1")))
                .build();
        ConversationRow canonical = ConversationRow.builder()
                .rowId("subagent:call-1:final")
                .runId("run-2")
                .kind(ConversationRowKind.SUBAGENT)
                .status(ConversationRowStatus.COMPLETED)
                .orderKey(11)
                .payload(new LinkedHashMap<>(Map.of(
                        "toolCallId", "call-1",
                        "summary", "CHILD_OK")))
                .build();

        List<ConversationRow> normalized =
                ConversationRowNormalizer.normalize(List.of(promoted, canonical));

        Assert.assertEquals(1, normalized.size());
        Assert.assertEquals("sub_1", normalized.get(0).getPayload().get("childSessionId"));
    }

    @Test
    public void blankAssistantTextIsDropped() {
        Assert.assertTrue(ConversationRowNormalizer
                .normalize(List.of(assistant("llm:1", "run-1", 11, "", ConversationRowStatus.COMPLETED)))
                .isEmpty());
    }

    private ConversationRow assistant(String rowId,
                                      String runId,
                                      long orderKey,
                                      String text,
                                      ConversationRowStatus status) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("text", text);
        return ConversationRow.builder()
                .rowId(rowId)
                .runId(runId)
                .kind(ConversationRowKind.ASSISTANT_TEXT)
                .status(status)
                .orderKey(orderKey)
                .payload(payload)
                .build();
    }

    private ConversationRow finalAssistant(String rowId,
                                           String runId,
                                           long orderKey,
                                           String text) {
        ConversationRow row = assistant(
                rowId, runId, orderKey, text, ConversationRowStatus.COMPLETED);
        row.getPayload().put("phase", "final");
        return row;
    }
}
