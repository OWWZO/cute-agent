package org.wwz.ai.application.agent.conversation;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.application.agent.stream.AgentSessionEventBus;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerQueryService;
import org.wwz.ai.domain.agent.ledger.model.ConversationRunReplay;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.replay.ConversationHistoryReplayService;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineItemView;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class ConversationTurnReplayApplicationServiceTest {

    @Test
    public void buildsRootAndNestedSubAgentReplayTree() {
        Fixture fixture = new Fixture();
        DialogueRunView rootRun = fixture.run(
                10L, "session-root", "root-request", "turn-root", "根问题");
        DialogueRunView childRun = fixture.run(
                20L, "session-child", "child-request", "child-turn", "子问题");
        DialogueRunView grandRun = fixture.run(
                30L, "session-grand", "grand-request", "grand-turn", "孙问题");

        fixture.sessionRuns("session-root", List.of(rootRun));
        fixture.sessionRuns("session-child", List.of(childRun));
        fixture.sessionRuns("session-grand", List.of(grandRun));
        fixture.replay(rootRun, List.of(
                fixture.subagentItem("subagent:call-1", "call-1",
                        "session-child", "child-request", "Explore", "处理子任务"),
                fixture.finalItem(rootRun.getRequestId(), "根回答")));
        fixture.replay(childRun, List.of(
                fixture.subagentItem("subagent:call-2", "call-2",
                        "session-grand", "grand-request", "Review", "复核结果"),
                fixture.finalItem(childRun.getRequestId(), "子回答")));
        fixture.replay(grandRun, List.of(
                fixture.finalItem(grandRun.getRequestId(), "孙回答")));

        ConversationTurnReplay replay = fixture.service().query("session-root", "turn-root");

        Assert.assertNotNull(replay);
        Assert.assertEquals("turn-root", replay.getTurnId());
        Assert.assertEquals("root-request", replay.getRequestId());
        Assert.assertTrue(rows(replay.getRoot()).stream()
                .anyMatch(row -> row.getKind() == ConversationRowKind.SUBAGENT));
        Assert.assertEquals(1, replay.getSubSessions().size());

        ConversationTurnReplay.SubSession child = replay.getSubSessions().get(0);
        Assert.assertEquals("session-child", child.getChildSessionId());
        Assert.assertEquals("child-request", child.getChildRequestId());
        Assert.assertEquals("call-1", child.getParentToolCallId());
        Assert.assertEquals("Explore", child.getSubAgentType());
        Assert.assertEquals("处理子任务", child.getDescription());
        Assert.assertEquals(1, child.getSubSessions().size());

        ConversationTurnReplay.SubSession grand = child.getSubSessions().get(0);
        Assert.assertEquals("session-grand", grand.getChildSessionId());
        Assert.assertEquals("grand-request", grand.getChildRequestId());
        Assert.assertEquals("call-2", grand.getParentToolCallId());
        Assert.assertFalse(replay.getMeta().isTruncated());
        Assert.assertTrue(replay.getMeta().getMissingSubSessionIds().isEmpty());
        Assert.assertEquals(
                List.of("session-child"),
                replay.getRoot().getState().getSubagents().getChildSessionIds());
    }

    @Test
    public void reportsMissingChildSessionExplicitly() {
        Fixture fixture = new Fixture();
        DialogueRunView rootRun = fixture.run(
                10L, "session-root", "root-request", "turn-root", "根问题");
        fixture.sessionRuns("session-root", List.of(rootRun));
        fixture.replay(rootRun, List.of(
                fixture.subagentItem("subagent:call-1", "call-1",
                        "session-missing", "missing-request", "Explore", "缺失子任务"),
                fixture.finalItem(rootRun.getRequestId(), "根回答")));
        Mockito.when(fixture.ledger.querySessionRuns(
                        Mockito.eq("session-missing"),
                        Mockito.eq(0),
                        Mockito.eq(200)))
                .thenReturn(List.of());
        Mockito.when(fixture.ledger.queryRecentSessionRuns("session-missing", 1))
                .thenReturn(List.of());

        ConversationTurnReplay replay = fixture.service().query("session-root", "turn-root");

        Assert.assertNotNull(replay);
        Assert.assertTrue(replay.getSubSessions().isEmpty());
        Assert.assertEquals(
                List.of("session-missing"),
                replay.getMeta().getMissingSubSessionIds());
    }

    @Test
    public void coldReadKeepsResumedRunsAndExcludesOtherTurns() {
        Fixture fixture = new Fixture();
        DialogueRunView rootRun = fixture.run(
                10L, "session-root", "root-request", "turn-root", "根问题");
        DialogueRunView resumeRun = fixture.run(
                11L, "session-root", "resume_root-request", "turn-root", "继续");
        DialogueRunView nextRun = fixture.run(
                12L, "session-root", "next-request", "turn-next", "下一轮问题");
        fixture.sessionRuns("session-root", List.of(rootRun, resumeRun, nextRun));
        fixture.replay(rootRun, List.of(
                fixture.finalItem(rootRun.getRequestId(), "根回答")));
        fixture.replay(resumeRun, List.of(
                fixture.finalItem(resumeRun.getRequestId(), "续跑回答")));
        fixture.replay(nextRun, List.of(
                fixture.finalItem(nextRun.getRequestId(), "下一轮回答")));

        ConversationTurnReplay replay =
                fixture.service().query("session-root", "turn-root");

        Assert.assertNotNull(replay);
        List<ConversationRow> rows = rows(replay.getRoot());
        Assert.assertFalse(rows.isEmpty());
        Assert.assertTrue(rows.stream().allMatch(
                row -> "turn-root".equals(row.getTurnId())));
        Assert.assertTrue(rows.stream()
                .anyMatch(row -> row.getPayload() != null
                        && String.valueOf(row.getPayload().get("text"))
                        .contains("续跑回答")));
        Assert.assertFalse(rows.stream()
                .anyMatch(row -> row.getPayload() != null
                        && String.valueOf(row.getPayload().get("text"))
                        .contains("下一轮回答")));
        Assert.assertEquals(
                List.of("root-request", "resume_root-request"),
                replay.getRoot().getRows().stream()
                        .filter(row -> row.getKind() == ConversationRowKind.TURN_HEADER)
                        .findFirst()
                        .orElseThrow()
                        .getPayload()
                        .get("runIds"));
    }

    private static List<ConversationRow> rows(ConversationSnapshot snapshot) {
        return snapshot == null || snapshot.getRows() == null
                ? List.of()
                : snapshot.getRows();
    }

    private static final class Fixture {
        private final ExecutionLedgerQueryService ledger =
                Mockito.mock(ExecutionLedgerQueryService.class);
        private final ConversationHistoryReplayService historyReplay =
                Mockito.mock(ConversationHistoryReplayService.class);
        private final Map<String, ConversationRunReplay> replays = new LinkedHashMap<>();

        private Fixture() {
            Mockito.when(historyReplay.queryRunReplaysForRows(Mockito.anyList()))
                    .thenAnswer(invocation -> {
                        List<DialogueRunView> runs = invocation.getArgument(0);
                        Map<String, ConversationRunReplay> result = new LinkedHashMap<>();
                        for (DialogueRunView run : runs) {
                            ConversationRunReplay replay = replays.get(run.getRequestId());
                            if (replay != null) {
                                result.put(run.getRequestId(), replay);
                            }
                        }
                        return result;
                    });
        }

        private void sessionRuns(String sessionId, List<DialogueRunView> runs) {
            Mockito.when(ledger.querySessionRuns(sessionId, 0, 200)).thenReturn(runs);
            // findTurnRuns 已改为按 turnId 定向读取（df957cc27），
            // fixture 需同步 stub，否则冷读回放拿不到任何 run。
            Map<String, List<DialogueRunView>> byTurn = new LinkedHashMap<>();
            for (DialogueRunView run : runs) {
                byTurn.computeIfAbsent(run.getTurnId(), key -> new ArrayList<>()).add(run);
            }
            byTurn.forEach((turnId, turnRuns) -> Mockito
                    .when(ledger.queryRunsByTurnId(sessionId, turnId))
                    .thenReturn(turnRuns));
            // 子会话冷读按 requestId 反查所属轮次（resolveTurnIdForRequest），
            // 并以最近 run 兜底定位；fixture 同步 stub 这两条读取路径。
            for (DialogueRunView run : runs) {
                Mockito.when(ledger.queryRunSummary(run.getRequestId())).thenReturn(run);
            }
            if (!runs.isEmpty()) {
                Mockito.when(ledger.queryRecentSessionRuns(sessionId, 1))
                        .thenReturn(List.of(runs.get(runs.size() - 1)));
            }
        }

        private void replay(DialogueRunView run, List<TimelineItemView> items) {
            replays.put(run.getRequestId(), ConversationRunReplay.builder()
                    .run(run)
                    .timelineItems(items)
                    .build());
        }

        private DialogueRunView run(Long id,
                                    String sessionId,
                                    String requestId,
                                    String turnId,
                                    String query) {
            return DialogueRunView.builder()
                    .id(id)
                    .requestId(requestId)
                    .turnId(turnId)
                    .sessionId(sessionId)
                    .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                    .queryText(query)
                    .startedAt(LocalDateTime.of(2026, 12, 14, 10, 0).plusMinutes(id))
                    .finishedAt(LocalDateTime.of(2026, 12, 14, 10, 1).plusMinutes(id))
                    .createTime(LocalDateTime.of(2026, 12, 14, 9, 59).plusMinutes(id))
                    .build();
        }

        private TimelineItemView subagentItem(String itemId,
                                              String toolCallId,
                                              String childSessionId,
                                              String childRequestId,
                                              String subAgentType,
                                              String description) {
            Map<String, Object> eventData = new LinkedHashMap<>();
            eventData.put("messageType", "subagent");
            eventData.put("toolCallId", toolCallId);
            eventData.put("childSessionId", childSessionId);
            eventData.put("childRequestId", childRequestId);
            eventData.put("subAgentType", subAgentType);
            eventData.put("subAgentDescription", description);
            eventData.put("status", "success");
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("eventData", eventData);
            return TimelineItemView.builder()
                    .itemId(itemId)
                    .kind("SUBAGENT")
                    .status("COMPLETED")
                    .orderKey(2L)
                    .payload(payload)
                    .build();
        }

        private TimelineItemView finalItem(String requestId, String text) {
            Map<String, Object> eventData = new LinkedHashMap<>();
            eventData.put("messageType", "agent_stream");
            eventData.put("result", text);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("eventData", eventData);
            return TimelineItemView.builder()
                    .itemId("run:" + requestId + ":final")
                    .kind("ASSISTANT_MESSAGE")
                    .phase("FINAL")
                    .status("COMPLETED")
                    .orderKey(3L)
                    .delta(text)
                    .payload(payload)
                    .build();
        }

        private ConversationTurnReplayApplicationService service() {
            SessionProjectionService projectionService = new SessionProjectionService(
                    ledger,
                    historyReplay,
                    Mockito.mock(AgentSessionEventBus.class)
            );
            return new ConversationTurnReplayApplicationService(ledger, projectionService);
        }
    }
}
