package org.wwz.ai.application.agent.conversation;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.application.agent.stream.AgentSessionEventBus;
import org.wwz.ai.application.agent.stream.AgentSessionStreamFrame;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerQueryService;
import org.wwz.ai.domain.agent.ledger.model.ArtifactView;
import org.wwz.ai.domain.agent.ledger.model.ConversationRunReplay;
import org.wwz.ai.domain.agent.ledger.model.DialogueSessionView;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.RunCursor;
import org.wwz.ai.domain.agent.ledger.replay.ConversationHistoryReplayService;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineItemView;
import org.wwz.ai.domain.agent.runtime.agent.ReactFinalAnswerResolver;
import org.wwz.ai.domain.agent.runtime.dto.CodeInterpreterResponse;
import org.wwz.ai.domain.agent.runtime.dto.File;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

public class SessionProjectionServiceTest {

    @Test
    public void continuationRunSharesTurnAndDoesNotDuplicateUserInput() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);

        DialogueRunView first = run(10L, "request-1", "写个文件");
        DialogueRunView resumed = run(11L, "resume_abc", "");
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 2))
                .thenReturn(List.of(resumed, first));
        Mockito.when(replay.queryRunReplay("request-1"))
                .thenReturn(replayOf(first, item("llm:1", "第一轮完成")));
        Mockito.when(replay.queryRunReplay("resume_abc"))
                .thenReturn(replayOf(resumed, item("llm:2", "续跑完成")));

        ConversationSnapshot snapshot = service(ledger, replay).querySnapshot("session-1", 2);

        List<ConversationRow> rows = snapshot.getRows();
        Assert.assertEquals(1, count(rows, ConversationRowKind.USER_INPUT));
        Assert.assertEquals(1, count(rows, ConversationRowKind.TURN_HEADER));

        ConversationRow header = first(rows, ConversationRowKind.TURN_HEADER);
        Assert.assertEquals("request-1", header.getTurnId());
        Assert.assertEquals(List.of("request-1", "resume_abc"), header.getPayload().get("runIds"));
        Assert.assertEquals(
                first.getStartedAt().atZone(ZoneId.systemDefault()).toInstant().toString(),
                header.getPayload().get("startedAt"));
        Assert.assertEquals("COMPLETED", header.getPayload().get("state"));
        Assert.assertEquals(120_000L, header.getPayload().get("activeMs"));
        Assert.assertEquals(
                resumed.getFinishedAt()
                        .atZone(ZoneId.systemDefault())
                        .toInstant()
                        .toString(),
                header.getPayload().get("endedAt"));
        List<?> segments = (List<?>) header.getPayload().get("workSegments");
        Assert.assertEquals(2, segments.size());
        Assert.assertEquals("request-1", ((Map<?, ?>) segments.get(0)).get("runId"));
        Assert.assertEquals("resume_abc", ((Map<?, ?>) segments.get(1)).get("runId"));

        for (ConversationRow row : rows) {
            Assert.assertEquals("request-1", row.getTurnId());
        }
        Assert.assertFalse(snapshot.isHasOlder());
    }

    @Test
    public void terminalRunWithoutTimelineItemsAddsReplayUnavailableNotice() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);
        DialogueRunView run = run(20L, "request-empty", "写个文件");
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 2))
                .thenReturn(List.of(run));
        Mockito.when(replay.queryRunReplay("request-empty"))
                .thenReturn(replayOf(run, List.of()));

        ConversationSnapshot snapshot = service(ledger, replay).querySnapshot("session-1", 2);

        ConversationRow notice = first(snapshot.getRows(), ConversationRowKind.SYSTEM_NOTICE);
        Assert.assertEquals("run.replay.unavailable", notice.getPayload().get("code"));
        Assert.assertTrue(String.valueOf(notice.getPayload().get("message")).contains("无法重建"));
        Assert.assertEquals("request-empty", notice.getTurnId());
    }

    @Test
    public void turnHeaderCarriesStoppedOutcomeEvenWhenLedgerSummaryIsMissingAnswer() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);

        DialogueRunView stopped = run(10L, "request-1", "写个文件");
        stopped.setStatus(ExecutionLedgerConstants.STATUS_STOPPED);
        stopped.setFinalSummaryText(ReactFinalAnswerResolver.MISSING_USER_FACING_ANSWER);
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 1))
                .thenReturn(List.of(stopped));
        Mockito.when(replay.queryRunReplay("request-1"))
                .thenReturn(replayOf(stopped, item("llm:1", "执行到一半")));

        ConversationSnapshot snapshot = service(ledger, replay).querySnapshot("session-1", 1);

        ConversationRow header = first(snapshot.getRows(), ConversationRowKind.TURN_HEADER);
        Assert.assertEquals(ConversationRunOutcomes.STOPPED,
                header.getPayload().get("runOutcome"));
    }

    @Test
    public void emptyLiveProjectionIsRebuiltFromLedgerAfterRunSettles() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);
        RecordingBus bus = new RecordingBus();
        SessionProjectionService service = new SessionProjectionService(ledger, replay, bus);

        // run 启动时账本行还没落库：活投影从空集合开始。
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 8))
                .thenReturn(List.of());
        service.ensureLive("session-1");
        bus.completeAll();

        DialogueRunView stopped = run(10L, "request-1", "帮我调研一下");
        stopped.setStatus(ExecutionLedgerConstants.STATUS_STOPPED);
        stopped.setFinalSummaryText("已停止。你可以继续发送新消息。");
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 8))
                .thenReturn(List.of(stopped));
        Mockito.when(replay.queryRunReplay("request-1"))
                .thenReturn(replayOf(stopped, finalItem("request-1")));

        ConversationSnapshot snapshot = service.querySnapshot("session-1", 8);

        Assert.assertEquals(1, count(snapshot.getRows(), ConversationRowKind.TURN_HEADER));
        Assert.assertEquals(1, count(snapshot.getRows(), ConversationRowKind.USER_INPUT));
        Assert.assertEquals(1, count(snapshot.getRows(), ConversationRowKind.ASSISTANT_TEXT));
        ConversationRow header = first(snapshot.getRows(), ConversationRowKind.TURN_HEADER);
        Assert.assertEquals(ConversationRunOutcomes.STOPPED,
                header.getPayload().get("runOutcome"));
    }

    @Test
    public void turnHeaderMarksCompletedRunWithoutFinalAnswerAsIncomplete() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);

        DialogueRunView completed = run(10L, "request-1", "写个文件");
        completed.setFinalSummaryText(null);
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 1))
                .thenReturn(List.of(completed));
        Mockito.when(replay.queryRunReplay("request-1"))
                .thenReturn(replayOf(completed, item("llm:1", "执行到一半")));

        ConversationSnapshot snapshot = service(ledger, replay).querySnapshot("session-1", 1);

        ConversationRow header = first(snapshot.getRows(), ConversationRowKind.TURN_HEADER);
        Assert.assertEquals(ConversationRunOutcomes.INCOMPLETE,
                header.getPayload().get("runOutcome"));
    }

    @Test
    public void turnHeaderMarksCompletedRunWithFinalSummaryAsSuccess() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);

        DialogueRunView completed = run(10L, "request-1", "写个文件");
        completed.setFinalSummaryText("文件已写完");
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 1))
                .thenReturn(List.of(completed));
        Mockito.when(replay.queryRunReplay("request-1"))
                .thenReturn(replayOf(completed, item("llm:1", "文件已写完")));

        ConversationSnapshot snapshot = service(ledger, replay).querySnapshot("session-1", 1);

        ConversationRow header = first(snapshot.getRows(), ConversationRowKind.TURN_HEADER);
        Assert.assertEquals(ConversationRunOutcomes.SUCCESS,
                header.getPayload().get("runOutcome"));
    }

    @Test
    public void explicitTurnIdGroupsContinuationWithoutResumePrefix() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);

        DialogueRunView first = run(10L, "request-1", "写个文件");
        first.setTurnId("request-1");
        DialogueRunView second = run(11L, "request-2", "");
        second.setTurnId("request-1");
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 2))
                .thenReturn(List.of(second, first));
        Mockito.when(replay.queryRunReplay("request-1"))
                .thenReturn(replayOf(first, item("llm:1", "第一轮完成")));
        Mockito.when(replay.queryRunReplay("request-2"))
                .thenReturn(replayOf(second, item("llm:2", "续跑完成")));

        ConversationSnapshot snapshot = service(ledger, replay).querySnapshot("session-1", 2);

        Assert.assertEquals(1, count(snapshot.getRows(), ConversationRowKind.USER_INPUT));
        Assert.assertEquals(1, count(snapshot.getRows(), ConversationRowKind.TURN_HEADER));
        ConversationRow header = first(snapshot.getRows(), ConversationRowKind.TURN_HEADER);
        Assert.assertEquals("request-1", header.getTurnId());
        Assert.assertEquals(List.of("request-1", "request-2"),
                header.getPayload().get("runIds"));
        for (ConversationRow row : snapshot.getRows()) {
            Assert.assertEquals("request-1", row.getTurnId());
        }
    }

    @Test
    public void backgroundWakeRunCarriesTypedOriginWithoutUserInput() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);

        DialogueRunView wake = run(10L, "wake-1",
                ExecutionLedgerConstants.BACKGROUND_WAKE_DISPLAY_QUERY);
        wake.setTriggerSource(ExecutionLedgerConstants.TRIGGER_SOURCE_BACKGROUND_TASK);
        wake.setTurnOrigin("backgroundResult");
        wake.setTurnOriginMetaJson(
                "{\"backgroundSource\":\"subagent\",\"workId\":\"task-1\",\"title\":\"子 Agent 完成\"}");
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 1))
                .thenReturn(List.of(wake));
        Mockito.when(replay.queryRunReplay("wake-1"))
                .thenReturn(replayOf(wake, item("llm:1", "继续执行完成")));

        ConversationSnapshot snapshot = service(ledger, replay).querySnapshot("session-1", 1);

        ConversationRow header = first(snapshot.getRows(), ConversationRowKind.TURN_HEADER);
        Assert.assertEquals(
                ExecutionLedgerConstants.RUN_KIND_BACKGROUND_WAKE,
                header.getPayload().get("runKind")
        );
        Assert.assertEquals("backgroundResult", header.getPayload().get("origin"));
        Map<?, ?> originMeta = (Map<?, ?>) header.getPayload().get("originMeta");
        Assert.assertEquals("subagent", originMeta.get("backgroundSource"));
        Assert.assertEquals("task-1", originMeta.get("workId"));
        Assert.assertEquals("子 Agent 完成", originMeta.get("title"));
        Assert.assertEquals("子 Agent 完成", header.getPayload().get("title"));
        Assert.assertEquals(0, count(snapshot.getRows(), ConversationRowKind.USER_INPUT));
    }

    @Test
    public void hasOlderIsDecidedByRunsNotRows() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);

        DialogueRunView older = run(9L, "request-older", "更早的一轮");
        DialogueRunView first = run(10L, "request-1", "第一轮");
        DialogueRunView second = run(11L, "request-2", "第二轮");
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 2))
                .thenReturn(List.of(second, first));
        Mockito.when(ledger.querySessionRunsBefore(
                        Mockito.eq("session-1"), Mockito.any(), Mockito.eq(1)))
                .thenReturn(List.of(older));
        Mockito.when(replay.queryRunReplay(Mockito.anyString()))
                .thenAnswer(invocation -> {
                    String requestId = invocation.getArgument(0);
                    return replayOf(requestId.equals("request-2") ? second : first,
                            item("llm:" + requestId, "回复 " + requestId));
                });

        ConversationSnapshot snapshot = service(ledger, replay).querySnapshot("session-1", 2);

        Assert.assertTrue(snapshot.isHasOlder());
        Assert.assertEquals(2, count(snapshot.getRows(), ConversationRowKind.USER_INPUT));
    }

    @Test
    public void loadsAllRunReplaysInOneBatch() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);

        DialogueRunView first = run(10L, "request-1", "第一轮");
        DialogueRunView second = run(11L, "request-2", "第二轮");
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 2))
                .thenReturn(List.of(second, first));
        Map<String, ConversationRunReplay> replays = new LinkedHashMap<>();
        replays.put("request-1", replayOf(first, item("llm:1", "第一轮完成")));
        replays.put("request-2", replayOf(second, item("llm:2", "第二轮完成")));
        Mockito.when(replay.queryRunReplaysForRows(Mockito.anyList())).thenReturn(replays);

        ConversationSnapshot snapshot = service(ledger, replay).querySnapshot("session-1", 2);

        Mockito.verify(replay, Mockito.times(1))
                .queryRunReplaysForRows(Mockito.anyList());
        Mockito.verify(replay, Mockito.never()).queryRunReplay(Mockito.anyString());
        Assert.assertEquals(2, count(snapshot.getRows(), ConversationRowKind.USER_INPUT));
    }

    @Test
    public void fallsBackToPerRunReplayWhenBatchFails() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);

        DialogueRunView first = run(10L, "request-1", "第一轮");
        DialogueRunView second = run(11L, "request-2", "第二轮");
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 2))
                .thenReturn(List.of(second, first));
        Mockito.when(replay.queryRunReplaysForRows(Mockito.anyList()))
                .thenThrow(new IllegalStateException("batch failed"));
        Mockito.when(replay.queryRunReplay("request-1"))
                .thenReturn(replayOf(first, item("llm:1", "第一轮完成")));
        Mockito.when(replay.queryRunReplay("request-2"))
                .thenReturn(replayOf(second, item("llm:2", "第二轮完成")));

        ConversationSnapshot snapshot = service(ledger, replay).querySnapshot("session-1", 2);

        Assert.assertEquals(2, count(snapshot.getRows(), ConversationRowKind.USER_INPUT));
        Mockito.verify(replay, Mockito.times(1)).queryRunReplay("request-1");
        Mockito.verify(replay, Mockito.times(1)).queryRunReplay("request-2");
    }

    @Test
    public void tailExpandsToTurnStartWhenWindowBeginsAtContinuation() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);

        DialogueRunView first = run(10L, "request-1", "写个文件");
        DialogueRunView resumed = run(11L, "resume_abc", "");
        DialogueRunView second = run(12L, "request-2", "再写一个");
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 2))
                .thenReturn(List.of(second, resumed));
        Mockito.when(ledger.querySessionRunsBefore(
                        Mockito.eq("session-1"), Mockito.any(), Mockito.eq(20)))
                .thenReturn(List.of(first));
        Mockito.when(replay.queryRunReplay(Mockito.anyString()))
                .thenAnswer(invocation -> {
                    String requestId = invocation.getArgument(0);
                    return replayOf(requestId.equals("request-2") ? second : first,
                            item("llm:" + requestId, "回复 " + requestId));
                });

        ConversationSnapshot snapshot = service(ledger, replay).querySnapshot("session-1", 2);

        Assert.assertEquals(2, count(snapshot.getRows(), ConversationRowKind.USER_INPUT));
        Assert.assertEquals(2, count(snapshot.getRows(), ConversationRowKind.TURN_HEADER));
        ConversationRow firstHeader = first(snapshot.getRows(), ConversationRowKind.TURN_HEADER);
        Assert.assertEquals("request-1", firstHeader.getTurnId());
        Assert.assertEquals(List.of("request-1", "resume_abc"),
                firstHeader.getPayload().get("runIds"));
        Assert.assertFalse(snapshot.isHasOlder());
        Assert.assertNull(snapshot.getOldestCursor());
    }

    @Test
    public void olderSnapshotPagesByCursorWithoutDuplicatingRows() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);

        DialogueRunView r10 = run(10L, "request-1", "第一轮");
        DialogueRunView r11 = run(11L, "request-2", "第二轮");
        DialogueRunView r12 = run(12L, "request-3", "第三轮");
        DialogueRunView r13 = run(13L, "request-4", "第四轮");
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 2))
                .thenReturn(List.of(r13, r12));
        Mockito.when(ledger.querySessionRunsBefore(
                        Mockito.eq("session-1"), Mockito.any(), Mockito.anyInt()))
                .thenAnswer(invocation -> {
                    RunCursor cursor = invocation.getArgument(1);
                    int limit = invocation.getArgument(2);
                    if (cursor.getId() == 12L) {
                        return limit == 1 ? List.of(r11) : List.of(r10, r11);
                    }
                    return List.of();
                });
        Mockito.when(replay.queryRunReplay(Mockito.anyString()))
                .thenAnswer(invocation -> {
                    String requestId = invocation.getArgument(0);
                    DialogueRunView source = switch (requestId) {
                        case "request-1" -> r10;
                        case "request-2" -> r11;
                        case "request-3" -> r12;
                        default -> r13;
                    };
                    return replayOf(source, item("llm:" + requestId, "回复 " + requestId));
                });

        SessionProjectionService service = service(ledger, replay);
        ConversationSnapshot tail = service.querySnapshot("session-1", 2);

        Assert.assertTrue(tail.isHasOlder());
        Assert.assertNotNull(tail.getOldestCursor());
        Assert.assertEquals(12L, RunCursor.decode(tail.getOldestCursor()).getId().longValue());
        Assert.assertEquals(2, count(tail.getRows(), ConversationRowKind.USER_INPUT));

        ConversationSnapshot older =
                service.queryOlderSnapshot("session-1", tail.getOldestCursor(), 2);

        Assert.assertFalse(older.isHasOlder());
        Assert.assertNull(older.getOldestCursor());
        Assert.assertEquals(2, count(older.getRows(), ConversationRowKind.USER_INPUT));
        List<String> tailRowIds = tail.getRows().stream().map(ConversationRow::getRowId).toList();
        Assert.assertTrue(older.getRows().stream()
                .noneMatch(row -> tailRowIds.contains(row.getRowId())));
    }

    @Test(expected = IllegalArgumentException.class)
    public void olderSnapshotRejectsCursorFromAnotherSession() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);

        RunCursor foreign = RunCursor.validated(
                "session-2", LocalDateTime.of(2026, 12, 1, 10, 0), 1L);

        service(ledger, replay).queryOlderSnapshot("session-1", foreign.encode(), 8);
    }

    @Test
    public void rowsAreOrderedByRunThenPosition() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);

        DialogueRunView first = run(10L, "request-1", "第一轮");
        DialogueRunView second = run(11L, "request-2", "第二轮");
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 1))
                .thenReturn(List.of(second));
        Mockito.when(replay.queryRunReplay(Mockito.anyString()))
                .thenAnswer(invocation -> {
                    String requestId = invocation.getArgument(0);
                    return replayOf(requestId.equals("request-2") ? second : first,
                            item("llm:" + requestId, "回复 " + requestId));
                });

        ConversationSnapshot snapshot = service(ledger, replay).querySnapshot("session-1", 1);

        long previous = Long.MIN_VALUE;
        for (ConversationRow row : snapshot.getRows()) {
            Assert.assertTrue("orderKey must be strictly increasing",
                    row.getOrderKey() > previous);
            previous = row.getOrderKey();
        }
        Assert.assertEquals("第二轮", first(snapshot.getRows(), ConversationRowKind.USER_INPUT)
                .getPayload().get("text"));
    }

    @Test
    public void userInputCarriesOnlyVisibleInputAttachments() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);

        DialogueRunView run = run(10L, "request-1", "读一下附件");
        run.setArtifactSummaries(List.of(
                ArtifactView.builder()
                        .id(1L)
                        .artifactRole(ExecutionLedgerConstants.ARTIFACT_ROLE_INPUT)
                        .visibility(ExecutionLedgerConstants.VISIBILITY_VISIBLE)
                        .fileName("需求.md")
                        .downloadUrl("https://files.example.com/req")
                        .mimeType("text/markdown")
                        .fileSize(12L)
                        .build(),
                ArtifactView.builder()
                        .id(2L)
                        .artifactRole(ExecutionLedgerConstants.ARTIFACT_ROLE_OUTPUT)
                        .visibility(ExecutionLedgerConstants.VISIBILITY_VISIBLE)
                        .fileName("报告.md")
                        .build(),
                ArtifactView.builder()
                        .id(3L)
                        .artifactRole(ExecutionLedgerConstants.ARTIFACT_ROLE_INPUT)
                        .visibility(ExecutionLedgerConstants.VISIBILITY_INTERNAL)
                        .fileName("internal.txt")
                        .build()
        ));
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 1))
                .thenReturn(List.of(run));
        Mockito.when(replay.queryRunReplay("request-1"))
                .thenReturn(replayOf(run, item("llm:1", "完成")));

        ConversationSnapshot snapshot = service(ledger, replay).querySnapshot("session-1", 1);

        ConversationRow userInput = first(snapshot.getRows(), ConversationRowKind.USER_INPUT);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> attachments =
                (List<Map<String, Object>>) userInput.getPayload().get("attachments");
        Assert.assertEquals(1, attachments.size());
        Assert.assertEquals("需求.md", attachments.get(0).get("name"));
        Assert.assertEquals("https://files.example.com/req", attachments.get(0).get("url"));
    }

    @Test
    public void liveSinkKeepsPersistentSubscriptionWhenANewRunStartsAfterCompletion() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);
        RecordingBus bus = new RecordingBus();

        DialogueRunView first = run(10L, "request-1", "第一轮");
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 1))
                .thenReturn(List.of(first));
        Mockito.when(replay.queryRunReplay("request-1"))
                .thenReturn(replayOf(first, item("llm:1", "第一轮完成")));

        SessionProjectionService service = new SessionProjectionService(ledger, replay, bus);
        AutoCloseable stream = service.openStream("session-1", 1, frame -> { });
        Assert.assertEquals(1, bus.subscribeCount);

        // run 收口：总线会关闭订阅，但客户端连接仍然活着。
        bus.completeAll();

        // 持久订阅不因 run 终态关闭；下一轮启动复用同一订阅，不重复注册。
        service.ensureLive("session-1");
        Assert.assertEquals(1, bus.subscribeCount);

        try {
            stream.close();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    public void settleHitlRefreshesTheLiveRowWithoutANewRunFrame() throws Exception {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);
        RecordingBus bus = new RecordingBus();

        DialogueRunView run = run(10L, "request-1", "问我一个问题");
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 1))
                .thenReturn(List.of(run));
        Mockito.when(replay.queryRunReplay("request-1"))
                .thenReturn(replayOf(run, hitlItem("uq_1")));

        List<ConversationFrame> frames = new CopyOnWriteArrayList<>();
        SessionProjectionService service = new SessionProjectionService(ledger, replay, bus);
        AutoCloseable stream = service.openStream("session-1", 1, frames::add);

        ConversationRow pending = service.querySnapshot("session-1", 1).getRows().stream()
                .filter(row -> row.getKind() == ConversationRowKind.HITL)
                .findFirst()
                .orElseThrow();
        Assert.assertEquals(Boolean.FALSE, pending.getPayload().get("resolved"));

        frames.clear();
        service.settleHitl("session-1", "uq_1",
                Map.of("hitlStatus", "answered", "answers", Map.of("A 还是 B？", "A")));

        // 实时帧经单连接有界队列异步排空，等投递后再断言。
        long deadline = System.currentTimeMillis() + 2_000;
        while (frames.stream().noneMatch(frame ->
                ConversationFrame.FRAME_DELTA.equals(frame.getFrameType()))
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        ConversationRow settled = frames.stream()
                .filter(frame -> frame.getFrameType().equals(ConversationFrame.FRAME_DELTA))
                .map(frame -> ((ConversationFramePayload.Delta) frame.getPayload()).delta())
                .filter(delta -> delta.getOp().equals(ConversationDelta.OP_UPSERT_ROW))
                .map(ConversationDelta::getRow)
                .filter(row -> row != null && row.getKind() == ConversationRowKind.HITL)
                .findFirst()
                .orElseThrow();
        Assert.assertEquals("hitl:uq_1", settled.getRowId());
        Assert.assertEquals(ConversationRowStatus.COMPLETED, settled.getStatus());
        Assert.assertEquals(Boolean.TRUE, settled.getPayload().get("resolved"));
        Assert.assertEquals("answered", settled.getPayload().get("hitlStatus"));

        try {
            stream.close();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    public void sessionTitleNoticePublishesAfterRunSubscriptionCompleted() throws Exception {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);
        RecordingBus bus = new RecordingBus();

        DialogueRunView run = run(10L, "request-1", "写个文件");
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 1))
                .thenReturn(List.of(run));
        Mockito.when(replay.queryRunReplay("request-1"))
                .thenReturn(replayOf(run, item("llm:1", "完成")));

        List<ConversationFrame> frames = new CopyOnWriteArrayList<>();
        SessionProjectionService service = new SessionProjectionService(ledger, replay, bus);
        AutoCloseable stream = service.openStream("session-1", 1, frames::add);
        // run 终态后事件总线订阅会完成，但客户端行观察流仍挂着；标题晚到必须仍能送达。
        bus.completeAll();
        frames.clear();

        service.publishSessionTitleNotice("session-1", "订单接口排查", "generated");

        // 实时帧经单连接有界队列异步排空，等投递后再断言。
        long deadline = System.currentTimeMillis() + 2_000;
        while (frames.stream().noneMatch(frame ->
                ConversationFrame.FRAME_NOTICE.equals(frame.getFrameType()))
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        ConversationFrame notice = frames.stream()
                .filter(frame -> ConversationFrame.FRAME_NOTICE.equals(frame.getFrameType()))
                .findFirst()
                .orElseThrow();
        Assert.assertTrue("标题通知不能产生展示行", frames.stream()
                .noneMatch(frame -> ConversationFrame.FRAME_DELTA.equals(frame.getFrameType())));
        Map<String, Object> payload = ((ConversationFramePayload.Notice) notice.getPayload()).notice();
        Assert.assertEquals("session.title", payload.get("kind"));
        Assert.assertEquals("订单接口排查", payload.get("title"));
        Assert.assertEquals("generated", payload.get("titleSource"));

        try {
            stream.close();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    public void workspaceWatchNoticePublishesDirectlyAfterRunSubscriptionCompleted() throws Exception {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);
        RecordingBus bus = new RecordingBus();

        DialogueRunView run = run(10L, "request-1", "写个文件");
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 1))
                .thenReturn(List.of(run));
        Mockito.when(replay.queryRunReplay("request-1"))
                .thenReturn(replayOf(run, item("llm:1", "完成")));

        List<ConversationFrame> frames = new CopyOnWriteArrayList<>();
        SessionProjectionService service = new SessionProjectionService(ledger, replay, bus);
        AutoCloseable stream = service.openStream("session-1", 1, frames::add);
        bus.completeAll();
        frames.clear();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", "background.wake");
        payload.put("source", "background");
        payload.put("sessionId", "session-1");
        payload.put("dirPath", "reports");
        service.publishWorkspaceWatchNotice("session-1", payload);

        // 实时帧经单连接有界队列异步排空，等投递后再断言。
        long deadline = System.currentTimeMillis() + 2_000;
        while (frames.stream().noneMatch(frame ->
                ConversationFrame.FRAME_NOTICE.equals(frame.getFrameType()))
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        ConversationFrame notice = frames.stream()
                .filter(frame -> ConversationFrame.FRAME_NOTICE.equals(frame.getFrameType()))
                .findFirst()
                .orElseThrow();
        Map<String, Object> actual = ((ConversationFramePayload.Notice) notice.getPayload()).notice();
        Assert.assertEquals("background.wake", actual.get("kind"));
        Assert.assertEquals("reports", actual.get("dirPath"));
        Assert.assertTrue("工作区 watcher 通知不能产生展示行", frames.stream()
                .noneMatch(frame -> ConversationFrame.FRAME_DELTA.equals(frame.getFrameType())));

        try {
            stream.close();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    public void runWakeBecomesNoticeWithoutGhostTurn() throws Exception {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);
        RecordingBus bus = new RecordingBus();

        DialogueRunView run = run(10L, "request-1", "第一轮");
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 1))
                .thenReturn(List.of(run));
        Mockito.when(replay.queryRunReplay("request-1"))
                .thenReturn(replayOf(run, item("llm:1", "完成")));

        List<ConversationFrame> frames = new CopyOnWriteArrayList<>();
        SessionProjectionService service = new SessionProjectionService(ledger, replay, bus);
        AutoCloseable stream = service.openStream("session-1", 1, frames::add);
        int rowsBefore = service.querySnapshot("session-1", 1).getRows().size();

        frames.clear();
        bus.publish("session-1", AgentSessionStreamFrame.builder()
                .packageType("run_wake")
                .runId("wake-request-1")
                .resultMap(Map.of(
                        "requestId", "wake-request-1",
                        "taskId", "task-1",
                        "triggerSource", "background_task",
                        "query", "继续"))
                .build());

        // 实时帧经单连接有界队列异步排空，等投递后再断言。
        long deadline = System.currentTimeMillis() + 2_000;
        while (frames.stream().noneMatch(frame ->
                ConversationFrame.FRAME_NOTICE.equals(frame.getFrameType()))
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        ConversationFrame notice = frames.stream()
                .filter(frame -> ConversationFrame.FRAME_NOTICE.equals(frame.getFrameType()))
                .findFirst()
                .orElseThrow();
        Map<String, Object> payload = ((ConversationFramePayload.Notice) notice.getPayload()).notice();
        Assert.assertEquals("background.wake", payload.get("kind"));
        Assert.assertEquals("wake-request-1", payload.get("requestId"));
        Assert.assertEquals(rowsBefore, service.querySnapshot("session-1", 1).getRows().size());

        try {
            stream.close();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    public void lifecycleFrameRefreshesRosterInSameStream() throws Exception {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);
        RecordingBus bus = new RecordingBus();

        DialogueRunView run = run(10L, "request-1", "第一轮");
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 1))
                .thenReturn(List.of(run));
        Mockito.when(replay.queryRunReplay("request-1"))
                .thenReturn(replayOf(run, item("llm:1", "完成")));

        SubagentDirectoryApplicationService directory =
                Mockito.mock(SubagentDirectoryApplicationService.class);
        Mockito.when(directory.loadProjectionSnapshot(
                        Mockito.eq("session-1"), Mockito.anyCollection()))
                .thenReturn(
                        new SubagentDirectoryApplicationService.Snapshot(
                                ConversationSessionState.Subagents.empty(),
                                List.of(),
                                false),
                        new SubagentDirectoryApplicationService.Snapshot(
                                ConversationSessionState.Subagents.builder()
                                        .revision(1)
                                        .childSessionIds(List.of("sub_1"))
                                        .running(List.of(
                                                ConversationSessionState.RunningSubagent.builder()
                                                        .childSessionId("sub_1")
                                                        .title("扫描项目")
                                                        .status("running")
                                                        .build()))
                                        .endedTotal(0)
                                        .build(),
                                List.of(),
                                false));

        List<ConversationFrame> frames = new CopyOnWriteArrayList<>();
        SessionProjectionService service = new SessionProjectionService(ledger, replay, bus);
        java.lang.reflect.Field field = SessionProjectionService.class
                .getDeclaredField("subagentDirectoryApplicationService");
        field.setAccessible(true);
        field.set(service, directory);
        AutoCloseable stream = service.openStream("session-1", 1, frames::add);
        frames.clear();

        bus.publish("session-1", AgentSessionStreamFrame.builder()
                .packageType("background_task_settled")
                .runId("request-1")
                .resultMap(Map.of(
                        "taskId", "task-1",
                        "status", "success",
                        "childSessionId", "sub_1"
                ))
                .build());

        // updateState 进 30ms 合并窗，等 flush 后再断言。
        long deadline = System.currentTimeMillis() + 2_000;
        while (frames.stream().noneMatch(frame ->
                ConversationFrame.FRAME_DELTA.equals(frame.getFrameType()))
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        boolean rosterUpdated = frames.stream()
                .filter(frame -> ConversationFrame.FRAME_DELTA.equals(frame.getFrameType()))
                .map(frame -> ((ConversationFramePayload.Delta) frame.getPayload()).delta())
                .filter(delta -> ConversationDelta.OP_UPDATE_STATE.equals(delta.getOp()))
                .anyMatch(delta -> delta.getState() != null
                        && delta.getState().getSubagents() != null
                        && delta.getState().getSubagents().getChildSessionIds()
                                .contains("sub_1"));
        Assert.assertTrue("lifecycle frame must refresh session roster", rosterUpdated);

        try {
            stream.close();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    public void coldReplayKeepsSingleTurnConclusionAcrossContinuationRuns() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);

        DialogueRunView first = run(10L, "request-1", "第一轮");
        DialogueRunView second = runWithTurn(11L, "resume_1", "", "request-1");
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 8))
                .thenReturn(List.of(second, first));
        Mockito.when(replay.queryRunReplay("request-1"))
                .thenReturn(replayOf(first, List.of(
                        finalAnswerItem("request-1", "第一段结论"))));
        Mockito.when(replay.queryRunReplay("resume_1"))
                .thenReturn(replayOf(second, List.of(
                        finalAnswerItem("resume_1", "第二段结论"))));

        SessionProjectionService service = service(ledger, replay);
        ConversationSnapshot snapshot = service.querySnapshot("session-1", 8);

        ConversationRow header = first(snapshot.getRows(), ConversationRowKind.TURN_HEADER);
        Assert.assertEquals(Boolean.TRUE, header.getPayload().get("closed"));
        Assert.assertEquals("run:resume_1:final",
                header.getPayload().get("conclusionRowId"));
        ConversationRow demoted = snapshot.getRows().stream()
                .filter(row -> "run:request-1:final".equals(row.getRowId()))
                .findFirst()
                .orElseThrow();
        Assert.assertEquals("intermediate", demoted.getPayload().get("phase"));
        ConversationRow conclusion = snapshot.getRows().stream()
                .filter(row -> "run:resume_1:final".equals(row.getRowId()))
                .findFirst()
                .orElseThrow();
        Assert.assertEquals("final", conclusion.getPayload().get("phase"));

        ConversationSnapshot summary = service.querySnapshot("session-1", 8, "summary");
        Assert.assertEquals(1, count(summary.getRows(), ConversationRowKind.ASSISTANT_TEXT));
        Assert.assertEquals("第二段结论",
                first(summary.getRows(), ConversationRowKind.ASSISTANT_TEXT)
                        .getPayload().get("text"));
    }

    @Test
    public void summaryDetailKeepsOnlyInputAndFinalAnswerAndTurnRowsRestoresTrajectory() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);

        DialogueRunView run = run(10L, "request-1", "写个文件");
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 1))
                .thenReturn(List.of(run));
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 8))
                .thenReturn(List.of(run));
        Mockito.when(replay.queryRunReplay("request-1"))
                .thenReturn(replayOf(run, List.of(
                        item("llm:1", "中间回复"),
                        toolItem("tool:call-1"),
                        artifactItem("artifact:1", "call-1"),
                        finalAnswerItem("request-1", "最终回复"))));

        SessionProjectionService service = service(ledger, replay);
        ConversationSnapshot summary = service.querySnapshot("session-1", 1, "summary");

        Assert.assertEquals(1, count(summary.getRows(), ConversationRowKind.TURN_HEADER));
        Assert.assertEquals(1, count(summary.getRows(), ConversationRowKind.USER_INPUT));
        Assert.assertEquals(1, count(summary.getRows(), ConversationRowKind.ASSISTANT_TEXT));
        Assert.assertEquals(0, count(summary.getRows(), ConversationRowKind.TOOL_CALL));
        ConversationRow header = first(summary.getRows(), ConversationRowKind.TURN_HEADER);
        Assert.assertEquals(1L, header.getPayload().get("toolCount"));
        Assert.assertEquals(Boolean.TRUE, header.getPayload().get("hasTrajectory"));
        ConversationRow artifact = first(summary.getRows(), ConversationRowKind.ARTIFACT);
        Assert.assertEquals("Read", artifact.getPayload().get("toolName"));
        ConversationRow answer = first(summary.getRows(), ConversationRowKind.ASSISTANT_TEXT);
        Assert.assertEquals("最终回复", answer.getPayload().get("text"));

        ConversationSnapshot full = service.queryTurnRows("session-1", "request-1");
        Assert.assertNotNull(full);
        Assert.assertEquals(1, count(full.getRows(), ConversationRowKind.TOOL_CALL));
        Assert.assertEquals(2, count(full.getRows(), ConversationRowKind.ASSISTANT_TEXT));
        // 按轮补齐只按 rowId 合并，不把该响应当成整会话快照应用。
        Assert.assertTrue(full.getRows().stream()
                .allMatch(row -> "request-1".equals(row.getTurnId())));
    }

    @Test
    public void stoppedTurnRestoresSubAgentCardsFromSessionLedgerWhenDispatchRowsAreMissing() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);

        DialogueRunView stopped = run(10L, "request-1", "派发多个 Agent 调研");
        stopped.setStatus(ExecutionLedgerConstants.STATUS_STOPPED);
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 1))
                .thenReturn(List.of(stopped));
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 8))
                .thenReturn(List.of(stopped));
        Mockito.when(replay.queryRunReplay("request-1"))
                .thenReturn(replayOf(stopped, List.of(finalItem("request-1"))));

        DialogueSessionView parent = DialogueSessionView.builder()
                .sessionId("session-1")
                .build();
        DialogueSessionView child = DialogueSessionView.builder()
                .sessionId("sub_1")
                .parentSessionId("session-1")
                .subAgentType("general-purpose")
                .title("国内免费 LLM API 调研")
                .status(ExecutionLedgerConstants.STATUS_STOPPED)
                .latestRequestId("sub:1:1")
                .startedAt(stopped.getStartedAt().plusSeconds(42))
                .build();
        Mockito.when(ledger.querySessionTree("session-1", 200))
                .thenReturn(List.of(parent, child));

        SessionProjectionService service = service(ledger, replay);
        ConversationSnapshot snapshot = service.querySnapshot("session-1", 1);

        ConversationRow card = first(snapshot.getRows(), ConversationRowKind.SUBAGENT);
        Assert.assertEquals("sub_1", card.getPayload().get("childSessionId"));
        Assert.assertEquals("sub:1:1", card.getPayload().get("childRequestId"));
        Assert.assertEquals("general-purpose", card.getPayload().get("agentName"));
        Assert.assertEquals("国内免费 LLM API 调研", card.getPayload().get("description"));
        Assert.assertEquals(ConversationRowStatus.CANCELLED, card.getStatus());
        Assert.assertEquals("request-1", card.getTurnId());

        ConversationRow conclusion = first(snapshot.getRows(), ConversationRowKind.ASSISTANT_TEXT);
        Assert.assertTrue(card.getOrderKey() < conclusion.getOrderKey());

        ConversationSnapshot summary = service.querySnapshot("session-1", 1, "summary");
        Assert.assertEquals(1, count(summary.getRows(), ConversationRowKind.SUBAGENT));
    }

    @Test
    public void resolveTurnIdForRequestUsesRunSummaryWithoutScanningRuns() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);
        DialogueRunView run = runWithTurn(10L, "request-old", "老问题", "turn-old");
        Mockito.when(ledger.queryRunSummary("request-old")).thenReturn(run);

        String turnId = service(ledger, replay)
                .resolveTurnIdForRequest("session-1", "request-old");

        Assert.assertEquals("turn-old", turnId);
        Mockito.verify(ledger, Mockito.never())
                .querySessionRuns(Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt());
    }

    @Test
    public void resolveTurnIdForRequestRejectsRunFromAnotherSession() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);
        DialogueRunView other = runWithTurn(10L, "request-other", "别处", "turn-other");
        other.setSessionId("session-other");
        Mockito.when(ledger.queryRunSummary("request-other")).thenReturn(other);

        Assert.assertNull(service(ledger, replay)
                .resolveTurnIdForRequest("session-1", "request-other"));
        Mockito.verify(ledger, Mockito.never())
                .querySessionRuns(Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt());
    }

    @Test
    public void queryTurnRowsColdUsesDirectTurnQuery() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);
        DialogueRunView run = runWithTurn(10L, "request-1", "老问题", "turn-1");
        Mockito.when(ledger.queryRunsByTurnId("session-1", "turn-1"))
                .thenReturn(List.of(run));
        Mockito.when(replay.queryRunReplay("request-1"))
                .thenReturn(replayOf(run, finalAnswerItem("request-1", "老回答")));

        ConversationSnapshot snapshot = service(ledger, replay)
                .queryTurnRowsCold("session-1", "turn-1");

        Assert.assertNotNull(snapshot);
        Assert.assertEquals("老回答",
                first(snapshot.getRows(), ConversationRowKind.ASSISTANT_TEXT)
                        .getPayload().get("text"));
        Mockito.verify(ledger, Mockito.never())
                .querySessionRuns(Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt());
    }

    @Test
    public void queryTurnRowsColdKeepsResumeRunsInSameTurn() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);
        DialogueRunView first = runWithTurn(10L, "request-1", "老问题", "turn-1");
        DialogueRunView resumed = runWithTurn(11L, "resume_1", "", "turn-1");
        Mockito.when(ledger.queryRunsByTurnId("session-1", "turn-1"))
                .thenReturn(List.of(first, resumed));
        Mockito.when(replay.queryRunReplay("request-1"))
                .thenReturn(replayOf(first, finalAnswerItem("request-1", "第一段")));
        Mockito.when(replay.queryRunReplay("resume_1"))
                .thenReturn(replayOf(resumed, finalAnswerItem("resume_1", "第二段")));

        ConversationSnapshot snapshot = service(ledger, replay)
                .queryTurnRowsCold("session-1", "turn-1");

        Assert.assertNotNull(snapshot);
        Assert.assertEquals(2, count(snapshot.getRows(), ConversationRowKind.ASSISTANT_TEXT));
        Mockito.verify(ledger).queryRunsByTurnId("session-1", "turn-1");
        Mockito.verify(ledger, Mockito.never())
                .querySessionRuns(Mockito.anyString(), Mockito.anyInt(), Mockito.anyInt());
    }

    @Test
    public void queryTurnRowsColdFallsBackForLegacyRunWithoutTurnId() {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay = Mockito.mock(ConversationHistoryReplayService.class);
        DialogueRunView legacy = run(10L, "request-legacy", "老问题");
        Mockito.when(ledger.queryRunsByTurnId("session-1", "request-legacy"))
                .thenReturn(List.of());
        Mockito.when(ledger.queryRunSummary("request-legacy")).thenReturn(legacy);
        Mockito.when(ledger.querySessionRuns("session-1", 0, 200))
                .thenReturn(List.of(legacy));
        Mockito.when(replay.queryRunReplay("request-legacy"))
                .thenReturn(replayOf(legacy, finalAnswerItem("request-legacy", "旧回答")));

        ConversationSnapshot snapshot = service(ledger, replay)
                .queryTurnRowsCold("session-1", "request-legacy");

        Assert.assertNotNull(snapshot);
        Assert.assertEquals("旧回答",
                first(snapshot.getRows(), ConversationRowKind.ASSISTANT_TEXT)
                        .getPayload().get("text"));
        Mockito.verify(ledger).querySessionRuns("session-1", 0, 200);
    }

    private long count(List<ConversationRow> rows, ConversationRowKind kind) {
        return rows.stream().filter(row -> row.getKind() == kind).count();
    }

    private SessionProjectionService service(ExecutionLedgerQueryService ledger,
                                             ConversationHistoryReplayService replay) {
        return new SessionProjectionService(
                ledger, replay, Mockito.mock(AgentSessionEventBus.class));
    }

    private ConversationRow first(List<ConversationRow> rows, ConversationRowKind kind) {
        return rows.stream()
                .filter(row -> row.getKind() == kind)
                .findFirst()
                .orElseThrow();
    }

    private DialogueRunView run(Long id, String requestId, String queryText) {
        return runWithTurn(id, requestId, queryText, null);
    }

    private DialogueRunView runWithTurn(Long id, String requestId, String queryText,
                                        String turnId) {
        return DialogueRunView.builder()
                .id(id)
                .requestId(requestId)
                .sessionId("session-1")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .queryText(queryText)
                .startedAt(LocalDateTime.of(2026, 12, 1, 10, 0).plusMinutes(id))
                .finishedAt(LocalDateTime.of(2026, 12, 1, 10, 1).plusMinutes(id))
                .createTime(LocalDateTime.of(2026, 12, 1, 9, 59).plusMinutes(id))
                .turnId(turnId)
                .build();
    }

    private ConversationRunReplay replayOf(DialogueRunView run, TimelineItemView item) {
        return ConversationRunReplay.builder()
                .run(run)
                .timelineItems(List.of(item))
                .build();
    }

    private ConversationRunReplay replayOf(DialogueRunView run, List<TimelineItemView> items) {
        return ConversationRunReplay.builder()
                .run(run)
                .timelineItems(items)
                .build();
    }

    private TimelineItemView toolItem(String itemId) {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("messageType", "tool_result");
        task.put("toolCallId", "call-1");
        task.put("toolName", "Read");
        task.put("toolResult", "ok");
        Map<String, Object> eventData = new LinkedHashMap<>();
        eventData.putAll(task);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventData", eventData);
        return TimelineItemView.builder()
                .itemId(itemId)
                .kind("TOOL_CALL")
                .status("COMPLETED")
                .orderKey(2L)
                .payload(payload)
                .build();
    }

    private TimelineItemView artifactItem(String itemId, String toolCallId) {
        Map<String, Object> fileInfo = new LinkedHashMap<>();
        fileInfo.put("fileName", "report.md");
        fileInfo.put("relativePath", "report.md");
        fileInfo.put("domainUrl", "http://127.0.0.1:1601/preview/report.md");
        fileInfo.put("ossUrl", "http://127.0.0.1:1601/download/report.md");
        fileInfo.put("fileSize", 1024);
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("messageType", "file");
        task.put("artifactId", "1");
        task.put("toolCallId", toolCallId);
        task.put("fileListOnly", false);
        task.put("fileInfo", List.of(fileInfo));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventData", task);
        return TimelineItemView.builder()
                .itemId(itemId)
                .kind("ARTIFACT")
                .status("COMPLETED")
                .orderKey(2L)
                .parentItemId("tool:" + toolCallId)
                .payload(payload)
                .build();
    }

    private TimelineItemView item(String itemId, String text) {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("messageType", "agent_stream");
        task.put("result", text);
        Map<String, Object> eventData = new LinkedHashMap<>();
        eventData.putAll(task);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventData", eventData);
        return TimelineItemView.builder()
                .itemId(itemId)
                .kind("ASSISTANT_MESSAGE")
                .status("COMPLETED")
                .orderKey(1L)
                .delta(text)
                .payload(payload)
                .build();
    }

    private TimelineItemView hitlItem(String questionId) {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("messageType", "ask_user_question");
        task.put("questionId", questionId);
        task.put("prompt", "请选择 A 还是 B？");
        task.put("questions", List.of(Map.of(
                "question", "A 还是 B？",
                "options", List.of(Map.of("label", "A"), Map.of("label", "B")))));
        task.put("status", "pending");
        Map<String, Object> eventData = new LinkedHashMap<>();
        eventData.putAll(task);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventData", eventData);
        return TimelineItemView.builder()
                .itemId("hitl:" + questionId)
                .kind("HITL")
                .status("WAITING_INPUT")
                .orderKey(1L)
                .payload(payload)
                .build();
    }

    private TimelineItemView finalItem(String requestId) {
        return TimelineItemView.builder()
                .itemId("run:" + requestId + ":final")
                .kind("ASSISTANT_MESSAGE")
                .phase("FINAL")
                .status("CANCELLED")
                .orderKey(1L)
                .build();
    }

    private TimelineItemView finalAnswerItem(String requestId, String text) {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("messageType", "agent_stream");
        task.put("result", text);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventData", task);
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

    /**
     * 只记录订阅次数与完成回调，用来验证“空档后新 run 必须重订阅”。
     */
    private static final class RecordingBus implements AgentSessionEventBus {

        private final List<Consumer<AgentSessionStreamFrame>> subscribers =
                new CopyOnWriteArrayList<>();
        private final List<Runnable> completions = new ArrayList<>();
        private int subscribeCount;

        @Override
        public void publish(String sessionId, AgentSessionStreamFrame frame) {
            for (Consumer<AgentSessionStreamFrame> subscriber : subscribers) {
                subscriber.accept(frame);
            }
        }

        @Override
        public AutoCloseable subscribe(String sessionId,
                                       Consumer<AgentSessionStreamFrame> subscriber,
                                       Runnable onComplete) {
            subscribeCount++;
            subscribers.add(subscriber);
            if (onComplete != null) {
                completions.add(onComplete);
            }
            return () -> subscribers.remove(subscriber);
        }

        private void completeAll() {
            for (Runnable completion : List.copyOf(completions)) {
                completion.run();
            }
            completions.clear();
        }
    }
}
