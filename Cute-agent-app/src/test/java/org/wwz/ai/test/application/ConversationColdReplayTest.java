package org.wwz.ai.test.application;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.application.agent.conversation.ConversationSnapshot;
import org.wwz.ai.application.agent.conversation.SessionProjectionService;
import org.wwz.ai.application.agent.stream.AgentSessionEventBus;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerQueryService;
import org.wwz.ai.domain.agent.ledger.model.ConversationRunReplay;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.replay.ConversationHistoryReplayService;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineItemView;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 旧 run 冷回放必须按账本事实稳定重建：同一终答只出现一次、续跑共享轮次、
 * 多次读取得到相同 rowId/顺序，不因回放次数增加而重复或漂移。
 */
public class ConversationColdReplayTest {

    @Test
    public void legacyFinalAliasAndContinuationReplayToOneStableTurn() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);
        DialogueRunView oldRun = run(10L, "old-req", "旧会话问题");
        DialogueRunView resumed = run(11L, "resume_old", "");
        // 迁移后续跑 run 的 turn_id 继承源 run；这里模拟真实账本形状。
        resumed.setTurnId("old-req");

        Mockito.when(ledger.queryRecentSessionRuns("session-old", 8))
                .thenReturn(List.of(resumed, oldRun));
        Mockito.when(replay.queryRunReplay("old-req"))
                .thenReturn(replayOf(oldRun,
                        assistant("llm:old", "旧 run 终答"),
                        finalAlias("old-req", "旧 run 终答")));
        Mockito.when(replay.queryRunReplay("resume_old"))
                .thenReturn(replayOf(resumed,
                        assistant("llm:new", "续跑终答"),
                        finalAlias("resume_old", "续跑终答")));

        SessionProjectionService service = new SessionProjectionService(
                ledger, replay, Mockito.mock(AgentSessionEventBus.class));
        ConversationSnapshot first = service.querySnapshot("session-old", 8);
        ConversationSnapshot second = service.querySnapshot("session-old", 8);

        Assert.assertEquals(1, count(first, ConversationRowKind.TURN_HEADER));
        Assert.assertEquals(1, count(first, ConversationRowKind.USER_INPUT));
        Assert.assertEquals(2, count(first, ConversationRowKind.ASSISTANT_TEXT));
        Assert.assertEquals("old-req", first(first, ConversationRowKind.TURN_HEADER).getTurnId());
        Assert.assertEquals(List.of("old-req", "resume_old"),
                first(first, ConversationRowKind.TURN_HEADER).getPayload().get("runIds"));
        Assert.assertEquals("COMPLETED",
                first(first, ConversationRowKind.TURN_HEADER).getPayload().get("state"));
        Assert.assertEquals(ConversationRowStatus.COMPLETED,
                first(first, ConversationRowKind.TURN_HEADER).getStatus());

        Assert.assertEquals(ids(first), ids(second));
        for (ConversationRow row : first.getRows()) {
            Assert.assertEquals("old-req", row.getTurnId());
        }
    }

    @Test
    public void oldRunWithOnlyRunFinalAliasStillRendersOneFinalAnswer() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);
        DialogueRunView oldRun = run(10L, "old-only-final", "旧数据只有目录行");

        Mockito.when(ledger.queryRecentSessionRuns("session-old", 8))
                .thenReturn(List.of(oldRun));
        Mockito.when(replay.queryRunReplay("old-only-final"))
                .thenReturn(replayOf(oldRun,
                        finalAlias("old-only-final", "只有旧目录行的终答")));

        ConversationSnapshot snapshot = new SessionProjectionService(
                ledger, replay, Mockito.mock(AgentSessionEventBus.class))
                .querySnapshot("session-old", 8);

        Assert.assertEquals(1, count(snapshot, ConversationRowKind.ASSISTANT_TEXT));
        Assert.assertEquals("只有旧目录行的终答",
                first(snapshot, ConversationRowKind.ASSISTANT_TEXT).getPayload().get("text"));
    }

    private List<String> ids(ConversationSnapshot snapshot) {
        return snapshot.getRows().stream().map(ConversationRow::getRowId).toList();
    }

    private long count(ConversationSnapshot snapshot, ConversationRowKind kind) {
        return snapshot.getRows().stream().filter(row -> row.getKind() == kind).count();
    }

    private ConversationRow first(ConversationSnapshot snapshot, ConversationRowKind kind) {
        return snapshot.getRows().stream()
                .filter(row -> row.getKind() == kind)
                .findFirst()
                .orElseThrow();
    }

    private DialogueRunView run(Long id, String requestId, String queryText) {
        return DialogueRunView.builder()
                .id(id)
                .requestId(requestId)
                .turnId(requestId)
                .sessionId("session-old")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .queryText(queryText)
                .startedAt(LocalDateTime.of(2026, 11, 1, 10, 0).plusMinutes(id))
                .finishedAt(LocalDateTime.of(2026, 11, 1, 10, 1).plusMinutes(id))
                .createTime(LocalDateTime.of(2026, 11, 1, 9, 59).plusMinutes(id))
                .build();
    }

    private ConversationRunReplay replayOf(DialogueRunView run, TimelineItemView... items) {
        return ConversationRunReplay.builder()
                .run(run)
                .timelineItems(List.of(items))
                .build();
    }

    private TimelineItemView assistant(String itemId, String text) {
        return item(itemId, "ASSISTANT_MESSAGE", "COMPLETED", null, text);
    }

    private TimelineItemView finalAlias(String requestId, String text) {
        return item("run:" + requestId + ":final", "ASSISTANT_MESSAGE",
                "COMPLETED", "FINAL", text);
    }

    private TimelineItemView item(String itemId,
                                  String kind,
                                  String status,
                                  String phase,
                                  String text) {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("messageType", "agent_stream");
        task.put("result", text);
        Map<String, Object> eventData = new LinkedHashMap<>();
        eventData.put("resultMap", task);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventData", eventData);
        return TimelineItemView.builder()
                .itemId(itemId)
                .kind(kind)
                .status(status)
                .phase(phase)
                .orderKey(1L)
                .delta(text)
                .payload(payload)
                .build();
    }
}
