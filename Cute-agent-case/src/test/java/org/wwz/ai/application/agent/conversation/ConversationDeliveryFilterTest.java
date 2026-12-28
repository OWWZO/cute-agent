package org.wwz.ai.application.agent.conversation;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 黄金测试：同一事件序列走 continuous 与 replayable 两档，
 * 终态逐行一致；replayable 过滤流式内容但终态整行收口，
 * 序号区间连续覆盖被过滤帧。
 */
public class ConversationDeliveryFilterTest {

    @Test
    public void bothDeliveriesReachIdenticalTerminalState() {
        List<ConversationFrame> raw = rawSequence();
        Map<String, ConversationRow> finalRows = finalRows();

        ConversationDeliveryFilter continuous = new ConversationDeliveryFilter(
                ConversationDelivery.CONTINUOUS, false, finalRows::get);
        ConversationDeliveryFilter replayable = new ConversationDeliveryFilter(
                ConversationDelivery.REPLAYABLE, false, finalRows::get);

        List<ConversationFrame> continuousOut = continuous.transform(raw);
        List<ConversationFrame> replayableOut = replayable.transform(raw);

        System.out.println("[delivery] rawFrames=" + raw.size()
                + " continuousFrames=" + continuousOut.size()
                + " replayableFrames=" + replayableOut.size());
        Assert.assertTrue("replayable 应少于全流", replayableOut.size() < continuousOut.size());

        ClientState continuousState = apply(continuousOut);
        ClientState replayableState = apply(replayableOut);
        Assert.assertEquals(continuousState.rows.keySet(), replayableState.rows.keySet());
        for (String rowId : continuousState.rows.keySet()) {
            ConversationRow expected = continuousState.rows.get(rowId);
            ConversationRow actual = replayableState.rows.get(rowId);
            Assert.assertEquals(rowId + " kind", expected.getKind(), actual.getKind());
            Assert.assertEquals(rowId + " status", expected.getStatus(), actual.getStatus());
            Assert.assertEquals(rowId + " text",
                    textOf(expected), textOf(actual));
        }
        Assert.assertEquals(continuousState.state.getPlan().getTitle(),
                replayableState.state.getPlan().getTitle());
        assertIntervalChain(replayableOut);
    }

    @Test
    public void replayableFiltersReasoningAppendButTerminalStatusClosesRow() {
        Map<String, ConversationRow> finalRows = finalRows();
        ConversationDeliveryFilter replayable = new ConversationDeliveryFilter(
                ConversationDelivery.REPLAYABLE, false, finalRows::get);
        List<ConversationFrame> out = replayable.transform(List.of(
                frame(1, ConversationDeltaCoalescerTest.upsert(row(
                        "reason:1", ConversationRowKind.REASONING,
                        ConversationRowStatus.RUNNING, ""))),
                frame(2, ConversationDeltaCoalescerTest.append("reason:1", "想")),
                frame(3, ConversationDeltaCoalescerTest.append("reason:1", "法")),
                frame(4, ConversationDeltaCoalescerTest.status(
                        "reason:1", ConversationRowStatus.COMPLETED))));
        // 推理 append 被过滤，终态 updateStatus 合成整行 upsert 收口。
        Assert.assertEquals(2, out.size());
        ConversationDelta last = deltaOf(out.get(1));
        Assert.assertEquals(ConversationDelta.OP_UPSERT_ROW, last.getOp());
        Assert.assertEquals("想法", textOf(last.getRow()));
        assertIntervalChain(out);
    }

    @Test
    public void deliveryParseDefaultsToContinuous() {
        Assert.assertEquals(ConversationDelivery.CONTINUOUS,
                ConversationDelivery.parse(null));
        Assert.assertEquals(ConversationDelivery.CONTINUOUS,
                ConversationDelivery.parse("bogus"));
        Assert.assertEquals(ConversationDelivery.REPLAYABLE,
                ConversationDelivery.parse("replayable"));
    }

    private List<ConversationFrame> rawSequence() {
        List<ConversationFrame> frames = new ArrayList<>();
        long seq = 0;
        frames.add(frame(++seq, ConversationDeltaCoalescerTest.upsert(row(
                "llm:1", ConversationRowKind.ASSISTANT_TEXT,
                ConversationRowStatus.RUNNING, ""))));
        for (int i = 0; i < 20; i++) {
            frames.add(frame(++seq, ConversationDeltaCoalescerTest.append("llm:1", "字")));
        }
        frames.add(frame(++seq, ConversationDeltaCoalescerTest.upsert(row(
                "reason:1", ConversationRowKind.REASONING,
                ConversationRowStatus.RUNNING, ""))));
        frames.add(frame(++seq, ConversationDeltaCoalescerTest.append("reason:1", "想")));
        frames.add(frame(++seq, ConversationDeltaCoalescerTest.append("reason:1", "法")));
        frames.add(frame(++seq, ConversationDeltaCoalescerTest.status(
                "reason:1", ConversationRowStatus.COMPLETED)));
        frames.add(frame(++seq, ConversationDeltaCoalescerTest.upsert(row(
                "tool:1", ConversationRowKind.TOOL_CALL,
                ConversationRowStatus.RUNNING, "partial-1"))));
        frames.add(frame(++seq, ConversationDeltaCoalescerTest.upsert(row(
                "tool:1", ConversationRowKind.TOOL_CALL,
                ConversationRowStatus.RUNNING, "partial-2"))));
        frames.add(frame(++seq, ConversationDeltaCoalescerTest.upsert(row(
                "tool:1", ConversationRowKind.TOOL_CALL,
                ConversationRowStatus.RUNNING, "partial-3"))));
        // 工具终态只有 updateStatus，被过滤的 progress 须整行收口。
        frames.add(frame(++seq, ConversationDeltaCoalescerTest.status(
                "tool:1", ConversationRowStatus.COMPLETED)));
        frames.add(frame(++seq, stateDelta("旧计划")));
        frames.add(frame(++seq, stateDelta("新计划")));
        frames.add(frame(++seq, ConversationDeltaCoalescerTest.upsert(row(
                "llm:1", ConversationRowKind.ASSISTANT_TEXT,
                ConversationRowStatus.COMPLETED, "字".repeat(20)))));
        frames.add(frame(++seq, ConversationDeltaCoalescerTest.upsert(row(
                "turn:req-1:header", ConversationRowKind.TURN_HEADER,
                ConversationRowStatus.COMPLETED, null))));
        return frames;
    }

    private Map<String, ConversationRow> finalRows() {
        Map<String, ConversationRow> rows = new LinkedHashMap<>();
        rows.put("reason:1", row("reason:1", ConversationRowKind.REASONING,
                ConversationRowStatus.COMPLETED, "想法"));
        rows.put("tool:1", row("tool:1", ConversationRowKind.TOOL_CALL,
                ConversationRowStatus.COMPLETED, "partial-3"));
        return rows;
    }

    private ConversationDelta stateDelta(String planTitle) {
        return ConversationDeltaCoalescerTest.state(ConversationSessionState.builder()
                .plan(ConversationSessionState.Plan.builder().title(planTitle).build())
                .build());
    }

    private static final class ClientState {
        private final Map<String, ConversationRow> rows = new LinkedHashMap<>();
        private ConversationSessionState state;
    }

    /** 按前端语义应用增量：upsert 整行、append 拼接、status、remove、state 替换。 */
    private ClientState apply(List<ConversationFrame> frames) {
        ClientState client = new ClientState();
        for (ConversationFrame frame : frames) {
            ConversationDelta delta = deltaOf(frame);
            switch (delta.getOp()) {
                case ConversationDelta.OP_UPSERT_ROW -> client.rows.put(
                        delta.getRow().getRowId(), copyRow(delta.getRow()));
                case ConversationDelta.OP_APPEND_TEXT -> {
                    ConversationRow row = client.rows.get(delta.getRowId());
                    Assert.assertNotNull("append 目标行须已下发: " + delta.getRowId(), row);
                    Map<String, Object> payload = new LinkedHashMap<>(row.getPayload());
                    payload.put("text", textOf(row) + delta.getText());
                    row.setPayload(payload);
                }
                case ConversationDelta.OP_UPDATE_STATUS -> {
                    ConversationRow row = client.rows.get(delta.getRowId());
                    Assert.assertNotNull(row);
                    row.setStatus(delta.getStatus());
                }
                case ConversationDelta.OP_REMOVE_ROW -> client.rows.remove(delta.getRowId());
                case ConversationDelta.OP_UPDATE_STATE -> client.state = delta.getState();
                default -> Assert.fail("未知 op " + delta.getOp());
            }
        }
        return client;
    }

    private void assertIntervalChain(List<ConversationFrame> frames) {
        long expectedFrom = -1;
        for (ConversationFrame frame : frames) {
            if (expectedFrom >= 0) {
                Assert.assertEquals("区间须连续覆盖",
                        Long.valueOf(expectedFrom), frame.getFromSeq());
            }
            Assert.assertEquals(Long.valueOf(frame.getSeq()), frame.getToSeq());
            expectedFrom = frame.getSeq();
        }
    }

    private ConversationFrame frame(long seq, ConversationDelta delta) {
        return ConversationFrame.builder()
                .protocolVersion(ConversationRow.PROTOCOL_VERSION)
                .frameType(ConversationFrame.FRAME_DELTA)
                .topic(ConversationFrame.TOPIC_CONVERSATION)
                .sessionId("session-1")
                .logEpoch("epoch-1")
                .seq(seq)
                .fromSeq(seq - 1)
                .toSeq(seq)
                .sentAt("2026-12-28T00:00:00Z")
                .payload(new ConversationFramePayload.Delta(delta))
                .build();
    }

    private ConversationDelta deltaOf(ConversationFrame frame) {
        return ((ConversationFramePayload.Delta) frame.getPayload()).delta();
    }

    private ConversationRow row(String rowId, ConversationRowKind kind,
                                ConversationRowStatus status, String text) {
        return ConversationDeltaCoalescerTest.row(rowId, kind, status, text);
    }

    private ConversationRow copyRow(ConversationRow row) {
        return row.toBuilder()
                .payload(row.getPayload() == null
                        ? new LinkedHashMap<>() : new LinkedHashMap<>(row.getPayload()))
                .build();
    }

    private String textOf(ConversationRow row) {
        Object text = row.getPayload() == null ? null : row.getPayload().get("text");
        return text == null ? "" : String.valueOf(text);
    }
}
