package org.wwz.ai.application.agent.conversation;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.application.agent.stream.AgentSessionStreamFrame;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineItemView;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 同一份 run 事实必须让实时增量与冷回放得到相同的展示身份。
 *
 * <p>这里不比较时间戳；orderKey 比较相对顺序与号段：实时与冷回放
 * 共用 run 数据库 id×10⁶ 号段，混排时顺序必须一致。rowId、kind、
 * status、正文、工具身份和子 Agent 身份必须逐字段一致。</p>
 */
public class ConversationProjectionParityTest {

    private static final Set<ConversationRowKind> DISPLAY_KINDS = Set.of(
            ConversationRowKind.ASSISTANT_TEXT,
            ConversationRowKind.REASONING,
            ConversationRowKind.TOOL_CALL,
            ConversationRowKind.SUBAGENT
    );

    @Test
    public void finalAnswerAndToolIdentityMatchBetweenLiveAndCold() {
        SessionProjection projection = SessionProjection.rebuild(
                "session-1", List.of(), false, ConversationRowStatus.RUNNING, null);
        ConversationLiveProjector live = new ConversationLiveProjector("session-1", projection);

        live.onFrame(frame("req-1", 1, "agent_stream", "hello ", false, "running", "写文件"));
        live.onFrame(frame("req-1", 2, "agent_stream", "world", false, "running", "写文件"));
        live.onFrame(frame("req-1", 3, "agent_stream", "hello world", false, "running",
                "写文件", true));
        live.onFrame(toolFrame("req-1", 4, "tool_call", Map.of(
                "toolCallId", "call-1",
                "toolName", "Write",
                "argumentsRaw", "{\"file_path\":\"a.txt\"}"
        ), "running", "写文件"));
        live.onFrame(toolFrame("req-1", 5, "tool_result", Map.of(
                "toolCallId", "call-1",
                "toolName", "Write",
                "toolResult", "ok"
        ), "success", "写文件"));
        live.onFrame(frame("req-1", 6, "result", "hello world", true, "success", "写文件"));

        List<ConversationRow> cold = ConversationRowNormalizer.normalize(
                ConversationRowMapper.mapRun("req-1", run(), List.of(
                        item("llm:1", "ASSISTANT_MESSAGE", "COMPLETED",
                                eventData("agent_stream", "hello world"), "hello world"),
                        item("tool:call-1", "TOOL_CALL", "COMPLETED",
                                eventData("tool_result", Map.of(
                                        "toolCallId", "call-1",
                                        "toolName", "Write",
                                        "toolResult", "ok"
                                )), null),
                        item("run:req-1:final", "ASSISTANT_MESSAGE", "COMPLETED",
                                eventData("result", "hello world"), "hello world")
                )));

        assertDisplayParity(projection.rows(), cold);
    }

    @Test
    public void reasoningToolFinalOrderMatchesBetweenLiveAndCold() {
        SessionProjection projection = SessionProjection.rebuild(
                "session-1", List.of(), false, ConversationRowStatus.RUNNING, null);
        ConversationLiveProjector live = new ConversationLiveProjector(
                "session-1", projection, null, null, runId -> 5_000_000L);

        live.onFrame(reasoningFrame("req-1", 1, "先想"));
        live.onFrame(toolFrame("req-1", 2, "tool_call", Map.of(
                "toolCallId", "call-1",
                "toolName", "Read",
                "argumentsRaw", "{\"file_path\":\"a.txt\"}"
        ), "running", "读文件"));
        live.onFrame(toolFrame("req-1", 3, "tool_result", Map.of(
                "toolCallId", "call-1",
                "toolName", "Read",
                "toolResult", "ok"
        ), "success", "读文件"));
        live.onFrame(frame("req-1", 4, "result", "done", true, "success", "读文件"));

        List<ConversationRow> cold = ConversationRowNormalizer.normalize(
                ConversationRowMapper.mapRun("req-1", runWithDbId(5L), List.of(
                        item("llm:1:reasoning", "REASONING", "COMPLETED",
                                reasoningEventData("先想"), "先想"),
                        item("tool:call-1", "TOOL_CALL", "COMPLETED",
                                eventData("tool_result", Map.of(
                                        "toolCallId", "call-1",
                                        "toolName", "Read",
                                        "toolResult", "ok"
                                )), null),
                        item("run:req-1:final", "ASSISTANT_MESSAGE", "COMPLETED",
                                eventData("result", "done"), "done")
                )));

        assertDisplayParity(projection.rows(), cold);
        assertSameRelativeOrder(projection.rows(), cold);
        // 轮头/用户输入占 base-2/base-1，内容行全部落在同一号段内。
        Assert.assertEquals(4_999_998L,
                projection.row("turn:req-1:header").getOrderKey());
        Assert.assertEquals(4_999_999L,
                projection.row("turn:req-1").getOrderKey());
        for (ConversationRow row : projection.rows()) {
            if (DISPLAY_KINDS.contains(row.getKind())) {
                Assert.assertTrue(row.getRowId(),
                        row.getOrderKey() >= 5_000_000L
                                && row.getOrderKey() < 6_000_000L);
            }
        }
    }

    @Test
    public void toolBeforeReasoningInSameChunkKeepsArrivalOrder() {
        SessionProjection projection = SessionProjection.rebuild(
                "session-1", List.of(), false, ConversationRowStatus.RUNNING, null);
        ConversationLiveProjector live = new ConversationLiveProjector(
                "session-1", projection, null, null, runId -> 5_000_000L);

        // 同一 chunk 工具 delta 先于思考发出：顺序按首见，不按类型硬排。
        live.onFrame(toolFrame("req-1", 1, "tool_call", Map.of(
                "toolCallId", "call-1",
                "toolName", "Read",
                "argumentsRaw", "{\"file_path\":\"a.txt\"}"
        ), "running", "读文件"));
        live.onFrame(reasoningFrame("req-1", 2, "后想"));
        live.onFrame(frame("req-1", 3, "result", "done", true, "success", "读文件"));

        List<ConversationRow> cold = ConversationRowNormalizer.normalize(
                ConversationRowMapper.mapRun("req-1", runWithDbId(5L), List.of(
                        item("tool:call-1", "TOOL_CALL", "COMPLETED",
                                eventData("tool_call", Map.of(
                                        "toolCallId", "call-1",
                                        "toolName", "Read"
                                )), null),
                        item("llm:1:reasoning", "REASONING", "COMPLETED",
                                reasoningEventData("后想"), "后想"),
                        item("run:req-1:final", "ASSISTANT_MESSAGE", "COMPLETED",
                                eventData("result", "done"), "done")
                )));

        assertSameRelativeOrder(projection.rows(), cold);
    }

    @Test
    public void subagentIdentityMatchesBetweenLiveAndCold() {
        SessionProjection projection = SessionProjection.rebuild(
                "session-1", List.of(), false, ConversationRowStatus.RUNNING, null);
        ConversationLiveProjector live = new ConversationLiveProjector("session-1", projection);

        live.onFrame(toolFrame("req-1", 1, "subagent_start", Map.of(
                "toolCallId", "call-sub",
                "toolName", "Agent",
                "childSessionId", "sub_child",
                "childRequestId", "sub:req",
                "subAgentDescription", "扫描项目"
        ), "running", "派发子 Agent"));

        List<ConversationRow> cold = ConversationRowNormalizer.normalize(
                ConversationRowMapper.mapRun("req-1", run(ExecutionLedgerConstants.STATUS_RUNNING), List.of(
                        item("subagent:sub_child", "SUBAGENT", "RUNNING",
                                eventData("subagent_start", Map.of(
                                        "toolCallId", "call-sub",
                                        "toolName", "Agent",
                                        "childSessionId", "sub_child",
                                        "childRequestId", "sub:req",
                                        "subAgentDescription", "扫描项目"
                                )), null)
                )));

        assertDisplayParity(projection.rows(), cold);
    }

    private void assertSameRelativeOrder(List<ConversationRow> live,
                                         List<ConversationRow> cold) {
        List<String> liveOrder = live.stream()
                .filter(row -> DISPLAY_KINDS.contains(row.getKind()))
                .sorted(java.util.Comparator.comparingLong(
                        ConversationRow::getOrderKey))
                .map(ConversationRow::getRowId)
                .toList();
        List<String> coldOrder = cold.stream()
                .filter(row -> DISPLAY_KINDS.contains(row.getKind()))
                .sorted(java.util.Comparator.comparingLong(
                        ConversationRow::getOrderKey))
                .map(ConversationRow::getRowId)
                .toList();
        Assert.assertEquals(coldOrder, liveOrder);
    }

    private void assertDisplayParity(List<ConversationRow> live,
                                     List<ConversationRow> cold) {
        Map<String, ConversationRow> liveById = live.stream()
                .filter(row -> DISPLAY_KINDS.contains(row.getKind()))
                .collect(java.util.stream.Collectors.toMap(
                        ConversationRow::getRowId,
                        row -> row,
                        (left, right) -> left,
                        LinkedHashMap::new));
        Map<String, ConversationRow> coldById = cold.stream()
                .filter(row -> DISPLAY_KINDS.contains(row.getKind()))
                .collect(java.util.stream.Collectors.toMap(
                        ConversationRow::getRowId,
                        row -> row,
                        (left, right) -> left,
                        LinkedHashMap::new));

        Assert.assertEquals(coldById.keySet(), liveById.keySet());
        for (Map.Entry<String, ConversationRow> entry : coldById.entrySet()) {
            ConversationRow liveRow = liveById.get(entry.getKey());
            ConversationRow coldRow = entry.getValue();
            Assert.assertEquals(entry.getKey(), liveRow.getKind(), coldRow.getKind());
            Assert.assertEquals(entry.getKey(), liveRow.getStatus(), coldRow.getStatus());
            assertPayload(liveRow, coldRow, "text");
            assertPayload(liveRow, coldRow, "toolName");
            assertPayload(liveRow, coldRow, "toolCallId");
            assertPayload(liveRow, coldRow, "childSessionId");
            assertPayload(liveRow, coldRow, "childRequestId");
            assertPayload(liveRow, coldRow, "inputText");
            assertPayload(liveRow, coldRow, "inputTruncated");
            assertPayload(liveRow, coldRow, "inputLength");
            assertPayload(liveRow, coldRow, "inputBodyLength");
            assertPayload(liveRow, coldRow, "inputLineCount");
        }
    }

    private void assertPayload(ConversationRow live,
                               ConversationRow cold,
                               String field) {
        Object expected = cold.getPayload().get(field);
        if (expected == null) {
            return;
        }
        Assert.assertEquals(cold.getRowId() + "." + field,
                expected, live.getPayload().get(field));
    }

    private DialogueRunView run() {
        return run(ExecutionLedgerConstants.STATUS_SUCCESS);
    }

    private DialogueRunView runWithDbId(long dbId) {
        DialogueRunView run = run();
        run.setId(dbId);
        return run;
    }

    private Map<String, Object> reasoningEventData(String text) {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("messageType", "llm_reasoning");
        task.put("llmInvocationId", "1");
        task.put("reasoningContent", text);
        return eventData("llm_reasoning", task);
    }

    private AgentSessionStreamFrame reasoningFrame(String runId,
                                                   long seq,
                                                   String text) {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("messageType", "llm_reasoning");
        task.put("llmInvocationId", "1");
        task.put("reasoningContent", text);
        return frame(runId, seq, "llm_reasoning", task, false, "running", "读文件");
    }

    private DialogueRunView run(int status) {
        return DialogueRunView.builder()
                .id(1L)
                .requestId("req-1")
                .turnId("req-1")
                .sessionId("session-1")
                .status(status)
                .queryText("写文件")
                .startedAt(LocalDateTime.of(2026, 12, 9, 10, 0))
                .finishedAt(LocalDateTime.of(2026, 12, 9, 10, 1))
                .durationMs(60_000L)
                .build();
    }

    private TimelineItemView item(String itemId,
                                  String kind,
                                  String status,
                                  Map<String, Object> eventData,
                                  String delta) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventData", eventData);
        return TimelineItemView.builder()
                .itemId(itemId)
                .kind(kind)
                .status(status)
                .phase("FINAL")
                .orderKey(1L)
                .delta(delta)
                .payload(payload)
                .build();
    }

    private Map<String, Object> eventData(String messageType, String text) {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("messageType", messageType);
        task.put("result", text);
        return eventData(messageType, task);
    }

    private Map<String, Object> eventData(String messageType, Map<String, Object> task) {
        Map<String, Object> eventData = new LinkedHashMap<>(task);
        eventData.put("messageType", messageType);
        return eventData;
    }

    private AgentSessionStreamFrame frame(String runId,
                                          long seq,
                                          String messageType,
                                          String text,
                                          boolean finished,
                                          String status,
                                          String query) {
        return frame(runId, seq, messageType, text, finished, status, query, false);
    }

    private AgentSessionStreamFrame frame(String runId,
                                          long seq,
                                          String messageType,
                                          String text,
                                          boolean finished,
                                          String status,
                                          String query,
                                          boolean finalChunk) {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("messageType", messageType);
        task.put("requestId", runId);
        task.put("result", text);
        if (finalChunk) {
            task.put("isFinal", true);
        }
        if ("agent_stream".equals(messageType)) {
            task.put("llmInvocationId", "1");
        }
        return frame(runId, seq, messageType, task, finished, status, query);
    }

    private AgentSessionStreamFrame toolFrame(String runId,
                                              long seq,
                                              String messageType,
                                              Map<String, Object> stage,
                                              String status,
                                              String query) {
        Map<String, Object> task = new LinkedHashMap<>(stage);
        task.put("messageType", messageType);
        task.put("requestId", runId);
        return frame(runId, seq, messageType, task, false, status, query);
    }

    private AgentSessionStreamFrame frame(String runId,
                                          long seq,
                                          String messageType,
                                          Map<String, Object> task,
                                          boolean finished,
                                          String status,
                                          String query) {
        Map<String, Object> eventData = new LinkedHashMap<>();
        task.put("requestId", runId);
        eventData.putAll(task);
        Map<String, Object> resultMap = new LinkedHashMap<>();
        resultMap.put("eventData", eventData);
        return AgentSessionStreamFrame.builder()
                .runId(runId)
                .eventSeq(seq)
                .status(status)
                .finished(finished)
                .query(query)
                .packageType("result")
                .resultMap(resultMap)
                .build();
    }

    @Test
    public void toolInputStreamTerminalMatchesColdReplay() {
        SessionProjection projection = SessionProjection.rebuild(
                "session-1", List.of(), false, ConversationRowStatus.RUNNING, null);
        ConversationLiveProjector live = new ConversationLiveProjector("session-1", projection);
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("streamToolKey", "stream:abc");
        first.put("toolName", "Write");
        first.put("argumentsRaw", "window-1");
        first.put("argsStreaming", true);
        first.put("truncated", false);
        first.put("argumentsLength", 100);
        first.put("argumentsBodyLength", 90);
        first.put("argumentsLineCount", 5);
        first.put("argumentsDelta", "frag-0");
        first.put("argumentsDeltaFrom", 0);
        first.put("argumentsStableLength", 6);
        first.put("argumentsDeltaReset", false);
        live.onFrame(toolFrame("req-1", 1, "tool_call_delta", first,
                "running", "write file"));
        Map<String, Object> second = new LinkedHashMap<>(first);
        second.put("argumentsRaw", "window-2");
        second.put("argumentsLength", 160);
        second.put("argumentsBodyLength", 150);
        second.put("argumentsLineCount", 8);
        second.put("argumentsDelta", "frag-a");
        second.put("argumentsDeltaFrom", 6);
        second.put("argumentsStableLength", 12);
        List<ConversationDelta> deltas = live.onFrame(toolFrame(
                "req-1", 2, "tool_call_delta", second, "running", "write file"));
        Assert.assertTrue(deltas.stream().anyMatch(delta ->
                ConversationDelta.OP_APPEND_TEXT.equals(delta.getOp())
                        && ConversationDelta.FIELD_INPUT_TEXT.equals(delta.getField())
                        && "frag-a".equals(delta.getText())
                        && Integer.valueOf(8).equals(delta.getInputLineCount())));
        // 快照行仍是窗口口径，计数未截断。
        ConversationRow streaming = projection.row("tool:stream:abc");
        Assert.assertEquals("window-2", streaming.getPayload().get("inputText"));
        Assert.assertEquals(8, streaming.getPayload().get("inputLineCount"));
        live.onFrame(toolFrame("req-1", 3, "tool_call", Map.of(
                "toolCallId", "call-1",
                "streamToolKey", "stream:abc",
                "toolName", "Write",
                "argumentsRaw", "window-final",
                "truncated", true,
                "argumentsLength", 5000,
                "argumentsBodyLength", 4900,
                "argumentsLineCount", 200
        ), "running", "write file"));
        live.onFrame(toolFrame("req-1", 4, "tool_result", Map.of(
                "toolCallId", "call-1",
                "toolName", "Write",
                "toolResult", "ok"
        ), "success", "write file"));
        live.onFrame(frame("req-1", 5, "result", "done", true, "success",
                "write file"));

        List<ConversationRow> cold = ConversationRowNormalizer.normalize(
                ConversationRowMapper.mapRun("req-1", run(), List.of(
                        item("tool:call-1", "TOOL_CALL", "COMPLETED",
                                eventData("tool_result", Map.of(
                                        "toolCallId", "call-1",
                                        "toolName", "Write",
                                        "toolResult", "ok",
                                        "argumentsRaw", "window-final",
                                        "truncated", true,
                                        "argumentsLength", 5000,
                                        "argumentsBodyLength", 4900,
                                        "argumentsLineCount", 200
                                )), null),
                        item("run:req-1:final", "ASSISTANT_MESSAGE", "COMPLETED",
                                eventData("result", "done"), "done")
                )));
        assertDisplayParity(projection.rows(), cold);
    }
}
