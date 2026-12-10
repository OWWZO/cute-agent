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
 * <p>这里不比较时间戳和 orderKey 的绝对值：实时用挂钟，冷回放用账本时间；
 * 但 rowId、kind、status、正文、工具身份和子 Agent 身份必须逐字段一致。</p>
 */
public class ConversationProjectionParityTest {

    private static final Set<ConversationRowKind> DISPLAY_KINDS = Set.of(
            ConversationRowKind.ASSISTANT_TEXT,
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
        Map<String, Object> resultMap = new LinkedHashMap<>(task);
        resultMap.put("messageType", messageType);
        Map<String, Object> eventData = new LinkedHashMap<>();
        eventData.put("resultMap", resultMap);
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
        eventData.put("resultMap", task);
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
}
