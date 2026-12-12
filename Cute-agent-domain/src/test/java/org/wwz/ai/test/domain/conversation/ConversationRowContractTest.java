package org.wwz.ai.test.domain.conversation;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;

import java.util.LinkedHashMap;
import java.util.Map;

public class ConversationRowContractTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    public void wireKindValuesAreFrozen() {
        Assert.assertEquals("turnHeader", ConversationRowKind.TURN_HEADER.wireValue());
        Assert.assertEquals("userInput", ConversationRowKind.USER_INPUT.wireValue());
        Assert.assertEquals("assistantText", ConversationRowKind.ASSISTANT_TEXT.wireValue());
        Assert.assertEquals("reasoning", ConversationRowKind.REASONING.wireValue());
        Assert.assertEquals("toolCall", ConversationRowKind.TOOL_CALL.wireValue());
        Assert.assertEquals("artifact", ConversationRowKind.ARTIFACT.wireValue());
        Assert.assertEquals("plan", ConversationRowKind.PLAN.wireValue());
        Assert.assertEquals("hitl", ConversationRowKind.HITL.wireValue());
        Assert.assertEquals("subagent", ConversationRowKind.SUBAGENT.wireValue());
        Assert.assertEquals("systemNotice", ConversationRowKind.SYSTEM_NOTICE.wireValue());
    }

    @Test
    public void unknownKindDegradesToSystemNotice() {
        Assert.assertEquals(ConversationRowKind.SYSTEM_NOTICE,
                ConversationRowKind.fromWire("futureRowKind"));
        Assert.assertEquals(ConversationRowKind.SYSTEM_NOTICE,
                ConversationRowKind.fromWire(null));
    }

    @Test
    public void unknownStatusDegradesToRunningInsteadOfSuccess() {
        Assert.assertEquals(ConversationRowStatus.RUNNING,
                ConversationRowStatus.fromWire("NOT_A_STATUS"));
    }

    @Test
    public void rowSerialisesFrozenFieldNames() throws Exception {
        ConversationRow row = ConversationRow.builder()
                .protocolVersion(ConversationRow.PROTOCOL_VERSION)
                .rowId("assistant:llm:42")
                .entityId("llm:42")
                .sessionId("session-fixture")
                .runId("run-fixture")
                .turnId("turn-fixture")
                .assistantResponseId("llm:42")
                .kind(ConversationRowKind.ASSISTANT_TEXT)
                .status(ConversationRowStatus.COMPLETED)
                .orderKey(10L)
                .createdAt("2026-12-01T10:00:00.000Z")
                .updatedAt("2026-12-01T10:00:01.000Z")
                .payload(new LinkedHashMap<>(Map.of(
                        "text", "fixture assistant text",
                        "phase", "final"
                )))
                .build();

        Map<?, ?> json = mapper.readValue(mapper.writeValueAsString(row), Map.class);

        Assert.assertEquals("2.0", json.get("protocolVersion"));
        Assert.assertEquals("assistant:llm:42", json.get("rowId"));
        Assert.assertEquals("assistantText", json.get("kind"));
        Assert.assertEquals("COMPLETED", json.get("status"));
        Assert.assertEquals(10, json.get("orderKey"));
        Assert.assertTrue(json.containsKey("createdAt"));
        Assert.assertTrue(json.containsKey("updatedAt"));
        Assert.assertTrue(json.containsKey("payload"));
        Map<?, ?> payload = (Map<?, ?>) json.get("payload");
        Assert.assertEquals("fixture assistant text", payload.get("text"));
        Assert.assertEquals("final", payload.get("phase"));
        Assert.assertFalse(payload.containsKey("phase_typo"));
    }
}
