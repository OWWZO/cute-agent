package org.wwz.ai.application.agent.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.conversation.ConversationRow;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 帧载荷类型化后，wire JSON 必须与协议 2.0 完全一致：
 * payload 直接是业务对象，不出现 {@code {"snapshot": …}} 之类的额外信封。
 */
public class ConversationFrameWireTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    public void snapshotPayloadSerializesWithoutWrapper() throws Exception {
        ConversationSnapshot snapshot = ConversationSnapshot.builder()
                .sessionId("s1")
                .logEpoch("epoch-1")
                .seq(3)
                .watermark(3)
                .status(org.wwz.ai.domain.agent.conversation.ConversationRowStatus.RUNNING)
                .rows(List.of())
                .hasOlder(false)
                .latestRequestId("run-1")
                .build();

        JsonNode payload = payloadOf(ConversationFrame.builder()
                .protocolVersion(ConversationRow.PROTOCOL_VERSION)
                .frameType(ConversationFrame.FRAME_SNAPSHOT)
                .topic(ConversationFrame.TOPIC_CONVERSATION)
                .sessionId("s1")
                .logEpoch("epoch-1")
                .seq(3)
                .sentAt("2026-12-11T00:00:00Z")
                .payload(new ConversationFramePayload.Snapshot(snapshot))
                .build());

        assertFalse(payload.has("snapshot"));
        assertEquals("s1", payload.get("sessionId").asText());
        assertEquals(3, payload.get("seq").asLong());
        assertTrue(payload.get("rows").isArray());
    }

    @Test
    public void deltaPayloadSerializesWithoutWrapper() throws Exception {
        JsonNode payload = payloadOf(ConversationFrame.builder()
                .protocolVersion(ConversationRow.PROTOCOL_VERSION)
                .frameType(ConversationFrame.FRAME_DELTA)
                .topic(ConversationFrame.TOPIC_CONVERSATION)
                .sessionId("s1")
                .logEpoch("epoch-1")
                .seq(4)
                .sentAt("2026-12-11T00:00:00Z")
                .payload(new ConversationFramePayload.Delta(ConversationDelta.builder()
                        .op(ConversationDelta.OP_REMOVE_ROW)
                        .rowId("row-1")
                        .build()))
                .build());

        assertFalse(payload.has("delta"));
        assertEquals("removeRow", payload.get("op").asText());
        assertEquals("row-1", payload.get("rowId").asText());
    }

    @Test
    public void deltaFrameCarriesSeqRangeAndOtherFramesOmitIt() throws Exception {
        JsonNode delta = mapper.readTree(mapper.writeValueAsString(
                ConversationFrame.builder()
                        .protocolVersion(ConversationRow.PROTOCOL_VERSION)
                        .frameType(ConversationFrame.FRAME_DELTA)
                        .topic(ConversationFrame.TOPIC_CONVERSATION)
                        .sessionId("s1")
                        .logEpoch("epoch-1")
                        .seq(4)
                        .fromSeq(3L)
                        .toSeq(4L)
                        .sentAt("2026-12-11T00:00:00Z")
                        .payload(new ConversationFramePayload.Delta(
                                ConversationDelta.builder()
                                        .op(ConversationDelta.OP_REMOVE_ROW)
                                        .rowId("row-1")
                                        .build()))
                        .build()));
        Assert.assertEquals(3, delta.get("fromSeq").asLong());
        Assert.assertEquals(4, delta.get("toSeq").asLong());
        Assert.assertEquals(4, delta.get("seq").asLong());

        JsonNode hello = mapper.readTree(mapper.writeValueAsString(
                frame(ConversationFrame.FRAME_HELLO,
                        new ConversationFramePayload.Hello("conn-1", 10_000L))));
        Assert.assertFalse("非增量帧不下发区间字段", hello.has("fromSeq"));
        Assert.assertFalse(hello.has("toSeq"));
    }

    @Test
    public void helloAndNoticePayloadsKeepFlatShape() throws Exception {
        JsonNode hello = payloadOf(ConversationFrame.builder()
                .protocolVersion(ConversationRow.PROTOCOL_VERSION)
                .frameType(ConversationFrame.FRAME_HELLO)
                .topic(ConversationFrame.TOPIC_CONVERSATION)
                .sessionId("s1")
                .logEpoch("epoch-1")
                .seq(0)
                .sentAt("2026-12-11T00:00:00Z")
                .payload(new ConversationFramePayload.Hello("conn-1", 10_000L))
                .build());
        assertEquals("conn-1", hello.get("connectionId").asText());
        assertEquals(10_000L, hello.get("heartbeatMillis").asLong());

        Map<String, Object> notice = new LinkedHashMap<>();
        notice.put("kind", "background.wake");
        notice.put("source", "background");
        JsonNode noticePayload = payloadOf(ConversationFrame.builder()
                .protocolVersion(ConversationRow.PROTOCOL_VERSION)
                .frameType(ConversationFrame.FRAME_NOTICE)
                .topic(ConversationFrame.TOPIC_CONVERSATION)
                .sessionId("s1")
                .logEpoch("epoch-1")
                .seq(0)
                .sentAt("2026-12-11T00:00:00Z")
                .payload(new ConversationFramePayload.Notice(notice))
                .build());
        assertFalse(noticePayload.has("notice"));
        assertEquals("background.wake", noticePayload.get("kind").asText());
    }

    @Test
    public void fixturePayloadsMatchBackendSerialization() throws Exception {
        JsonNode fixtures = mapper.readTree(fixturePath().toFile());

        ConversationSnapshot snapshot = mapper.treeToValue(
                fixtures.get("snapshot").get("payload"),
                ConversationSnapshot.class
        );
        assertPayloadSubset(
                fixtures.get("snapshot").get("payload"),
                payloadOf(frame(ConversationFrame.FRAME_SNAPSHOT,
                        new ConversationFramePayload.Snapshot(snapshot)))
        );

        ConversationDelta delta = mapper.treeToValue(
                fixtures.get("delta").get("payload"),
                ConversationDelta.class
        );
        assertPayloadSubset(
                fixtures.get("delta").get("payload"),
                payloadOf(frame(ConversationFrame.FRAME_DELTA,
                        new ConversationFramePayload.Delta(delta)))
        );

        assertPayloadSubset(
                fixtures.get("hello").get("payload"),
                payloadOf(frame(ConversationFrame.FRAME_HELLO,
                        new ConversationFramePayload.Hello("conn-1", 10_000L)))
        );

        Map<String, Object> notice = new LinkedHashMap<>();
        notice.put("kind", "background.wake");
        notice.put("source", "background");
        assertPayloadSubset(
                fixtures.get("notice").get("payload"),
                payloadOf(frame(ConversationFrame.FRAME_NOTICE,
                        new ConversationFramePayload.Notice(notice)))
        );

        assertPayloadSubset(
                fixtures.get("error").get("payload"),
                payloadOf(frame(ConversationFrame.FRAME_ERROR,
                        new ConversationFramePayload.Error("boom", "E1")))
        );
    }

    private JsonNode payloadOf(ConversationFrame frame) throws Exception {
        JsonNode root = mapper.readTree(mapper.writeValueAsString(frame));
        assertTrue(root.has("payload"));
        return root.get("payload");
    }

    private ConversationFrame frame(String frameType, ConversationFramePayload payload) {
        return ConversationFrame.builder()
                .protocolVersion(ConversationRow.PROTOCOL_VERSION)
                .frameType(frameType)
                .topic(ConversationFrame.TOPIC_CONVERSATION)
                .sessionId("s1")
                .logEpoch("epoch-1")
                .seq(1)
                .sentAt("2026-12-11T00:00:00Z")
                .payload(payload)
                .build();
    }

    /** 只要求 fixture 里出现的字段一致；后端新增字段不算破坏契约。 */
    private void assertPayloadSubset(JsonNode expected, JsonNode actual) {
        if (expected.isObject()) {
            Iterator<String> names = expected.fieldNames();
            while (names.hasNext()) {
                String name = names.next();
                assertTrue("missing payload field: " + name, actual.has(name));
                assertPayloadSubset(expected.get(name), actual.get(name));
            }
            return;
        }
        assertEquals(expected, actual);
    }

    private Path fixturePath() {
        List<Path> candidates = List.of(
                Path.of("..", "ui", "src", "conversation", "protocol",
                        "__fixtures__", "frames.json"),
                Path.of("ui", "src", "conversation", "protocol",
                        "__fixtures__", "frames.json")
        );
        for (Path candidate : candidates) {
            if (Files.exists(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("frames.json fixture not found");
    }
}
