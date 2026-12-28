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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 断线增量续传黄金测试：窗内只补增量、超窗/纪元不符回落快照、
 * 补增量后的终态与全量快照一致。
 */
public class ConversationResumeTest {

    @Test
    public void deciderResumesOnlyInsideWindow() {
        Assert.assertEquals(ProjectionResumeDecider.Action.SNAPSHOT,
                ProjectionResumeDecider.decideResume(null, null, "epoch-1", 5, 10).action());
        Assert.assertEquals(ProjectionResumeDecider.Action.SNAPSHOT,
                ProjectionResumeDecider.decideResume("epoch-0", 9L, "epoch-1", 5, 10).action());
        Assert.assertEquals(ProjectionResumeDecider.Action.SNAPSHOT,
                ProjectionResumeDecider.decideResume("epoch-1", 3L, "epoch-1", 5, 10).action());
        Assert.assertEquals(ProjectionResumeDecider.Action.SNAPSHOT,
                ProjectionResumeDecider.decideResume("epoch-1", 11L, "epoch-1", 5, 10).action());
        Assert.assertEquals(ProjectionResumeDecider.Action.RESUME_DELTAS,
                ProjectionResumeDecider.decideResume("epoch-1", 4L, "epoch-1", 5, 10).action());
        Assert.assertEquals(ProjectionResumeDecider.Action.RESUME_DELTAS,
                ProjectionResumeDecider.decideResume("epoch-1", 10L, "epoch-1", 5, 10).action());
    }

    @Test
    public void deltaLogEvictsByCountAndBytesAndDetectsGaps() {
        ConversationDeltaLog byCount = new ConversationDeltaLog(3, Long.MAX_VALUE);
        for (long seq = 1; seq <= 5; seq++) {
            byCount.append(seq, "t", appendDelta("x"));
        }
        Assert.assertEquals(3, byCount.size());
        Assert.assertEquals(3, byCount.earliestSeq(5));
        Assert.assertNull("超窗水位不能补", byCount.replayAfter(1, 5));
        Assert.assertEquals(3, byCount.replayAfter(2, 5).size());
        Assert.assertTrue(byCount.replayAfter(5, 5).isEmpty());

        ConversationDeltaLog byBytes = new ConversationDeltaLog(100, 600);
        byBytes.append(1, "t", appendDelta("a".repeat(200)));
        byBytes.append(2, "t", appendDelta("b".repeat(200)));
        byBytes.append(3, "t", appendDelta("c".repeat(200)));
        Assert.assertTrue("字节上限必须淘汰最旧增量", byBytes.size() < 3);
        Assert.assertTrue(byBytes.estimatedBytes() <= 600);

        // 单条超过字节上限不入日志，留下的缺口必须被续传判定发现。
        ConversationDeltaLog gap = new ConversationDeltaLog(100, 600);
        gap.append(1, "t", appendDelta("x"));
        gap.append(2, "t", appendDelta("y".repeat(2_000)));
        gap.append(3, "t", appendDelta("z"));
        Assert.assertNull("日志中间有缺口时不能补增量", gap.replayAfter(1, 3));
        Assert.assertEquals(1, gap.replayAfter(2, 3).size());
    }

    @Test
    public void replayedDeltasReachSameFinalStateAsSnapshot() {
        SessionProjection projection = SessionProjection.rebuild(
                "session-1",
                List.of(row("llm:1", ConversationRowKind.ASSISTANT_TEXT, 10, "hello")),
                false, ConversationRowStatus.RUNNING, "req-1");
        ConversationSnapshot baseline = projection.snapshot();
        long baseSeq = baseline.getSeq();
        // 快照行是投影行引用，客户端基线必须在断线时刻深拷贝，
        // 否则后续原地追加会改写"已收到"的正文。
        Map<String, ConversationRow> baselineRows = new LinkedHashMap<>();
        for (ConversationRow row : baseline.getRows()) {
            baselineRows.put(row.getRowId(), copyRow(row));
        }
        ConversationSessionState baselineState = baseline.getState();

        // 客户端在基线之后断线；服务端继续产生五种增量并记日志。
        List<ConversationDelta> produced = new ArrayList<>();
        produced.addAll(projection.appendText("llm:1", " world"));
        produced.addAll(projection.upsert(
                row("tool:1", ConversationRowKind.TOOL_CALL, 20, null)));
        produced.addAll(projection.updateStatus(
                "tool:1", ConversationRowStatus.COMPLETED));
        produced.addAll(projection.upsert(
                row("llm:2", ConversationRowKind.ASSISTANT_TEXT, 30, "draft")));
        produced.addAll(projection.removeRow("llm:2"));
        produced.addAll(projection.setQueue(List.of(
                ConversationSessionState.QueueItem.builder()
                        .itemId("7").state("PENDING").preview("排队").build())));
        for (ConversationDelta delta : produced) {
            projection.recordDelta(delta, "2026-12-28T00:00:00Z");
        }
        ConversationSnapshot snapshotAtReplay = projection.snapshot();
        Map<String, String> expectedTextByRow = new LinkedHashMap<>();
        Map<String, ConversationRowStatus> expectedStatusByRow = new LinkedHashMap<>();
        for (ConversationRow row : snapshotAtReplay.getRows()) {
            Object text = row.getPayload() == null ? null : row.getPayload().get("text");
            expectedTextByRow.put(row.getRowId(), text == null ? null : String.valueOf(text));
            expectedStatusByRow.put(row.getRowId(), row.getStatus());
        }
        // 后续原地改行不能改写已入日志的旧增量。
        projection.appendText("llm:1", "!");

        SessionProjection.DeltaReplay replay = projection.replayAfter(baseSeq);
        Assert.assertNotNull(replay);
        Assert.assertEquals(produced.size(), replay.deltas().size());
        for (int i = 0; i < replay.deltas().size(); i++) {
            Assert.assertEquals(baseSeq + i + 1, replay.deltas().get(i).seq());
        }

        // 客户端模型：基线快照行集合 + 补发增量逐条应用。
        Map<String, ConversationRow> clientRows = new LinkedHashMap<>(baselineRows);
        ConversationSessionState clientState = baselineState;
        for (SessionProjection.SequencedDelta sequenced : replay.deltas()) {
            ConversationDelta delta = sequenced.delta();
            switch (delta.getOp()) {
                case ConversationDelta.OP_UPSERT_ROW ->
                        clientRows.put(delta.getRow().getRowId(), copyRow(delta.getRow()));
                case ConversationDelta.OP_APPEND_TEXT -> {
                    ConversationRow target = clientRows.get(delta.getRowId());
                    Map<String, Object> payload = new LinkedHashMap<>(target.getPayload());
                    payload.put("text", payload.get("text") + delta.getText());
                    target.setPayload(payload);
                }
                case ConversationDelta.OP_UPDATE_STATUS ->
                        clientRows.get(delta.getRowId()).setStatus(delta.getStatus());
                case ConversationDelta.OP_REMOVE_ROW ->
                        clientRows.remove(delta.getRowId());
                case ConversationDelta.OP_UPDATE_STATE -> clientState = delta.getState();
                default -> Assert.fail("未知增量操作 " + delta.getOp());
            }
        }

        // 终态与补发水位处的全量快照一致；正文不应带上日志外的 "!"，
        // 否则说明日志存的是会被原地改写的行引用。
        Assert.assertEquals(snapshotAtReplay.getSeq(), replay.currentSeq());
        Assert.assertEquals(snapshotAtReplay.getRows().size(), clientRows.size());
        for (Map.Entry<String, String> expected : expectedTextByRow.entrySet()) {
            ConversationRow actualRow = clientRows.get(expected.getKey());
            Assert.assertNotNull(actualRow);
            Assert.assertEquals(expectedStatusByRow.get(expected.getKey()),
                    actualRow.getStatus());
            Object actualText = actualRow.getPayload() == null
                    ? null : actualRow.getPayload().get("text");
            Assert.assertEquals(expected.getValue(),
                    actualText == null ? null : String.valueOf(actualText));
        }
        Assert.assertEquals("hello world",
                clientRows.get("llm:1").getPayload().get("text"));
        Assert.assertEquals(1, clientState.getQueue().getItems().size());
    }

    @Test
    public void reconnectInsideWindowReplaysDeltasWithoutSnapshot() throws Exception {
        SessionProjectionService service = serviceWithHitl(new RecordingBus());
        List<ConversationFrame> first = new ArrayList<>();
        AutoCloseable stream = service.openStream("session-1", 1, first::add);
        ConversationFrame snapshot = first.stream()
                .filter(frame -> ConversationFrame.FRAME_SNAPSHOT.equals(frame.getFrameType()))
                .findFirst().orElseThrow();
        String epoch = snapshot.getLogEpoch();
        long baseSeq = snapshot.getSeq();
        stream.close();

        // 断线期间 HITL 结算产生增量，保留宽限内记入日志。
        service.settleHitl("session-1", "uq_1",
                Map.of("hitlStatus", "answered", "answers", Map.of("A 还是 B？", "A")));

        List<ConversationFrame> resumed = new CopyOnWriteArrayList<>();
        AutoCloseable second = service.openStream(
                "session-1", 1, resumed::add, null, epoch, baseSeq);
        Assert.assertTrue("窗内续传不应再发快照", resumed.stream()
                .noneMatch(frame -> ConversationFrame.FRAME_SNAPSHOT.equals(frame.getFrameType())));
        Assert.assertEquals(ConversationFrame.FRAME_HELLO, resumed.get(0).getFrameType());
        List<ConversationFrame> deltas = resumed.stream()
                .filter(frame -> ConversationFrame.FRAME_DELTA.equals(frame.getFrameType()))
                .toList();
        Assert.assertFalse(deltas.isEmpty());
        long expected = baseSeq;
        for (ConversationFrame delta : deltas) {
            expected += 1;
            Assert.assertEquals(expected, delta.getSeq());
            Assert.assertEquals(Long.valueOf(expected - 1), delta.getFromSeq());
            Assert.assertEquals(Long.valueOf(expected), delta.getToSeq());
            Assert.assertEquals(epoch, delta.getLogEpoch());
        }

        // 补发之后转入实时：新结算增量序号继续衔接。
        resumed.clear();
        service.settleHitl("session-1", "uq_1",
                Map.of("hitlStatus", "answered", "answers", Map.of("A 还是 B？", "B")));
        long deadline = System.currentTimeMillis() + 2_000;
        while (resumed.stream().noneMatch(frame ->
                ConversationFrame.FRAME_DELTA.equals(frame.getFrameType()))
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        List<ConversationFrame> live = resumed.stream()
                .filter(frame -> ConversationFrame.FRAME_DELTA.equals(frame.getFrameType()))
                .toList();
        Assert.assertFalse(live.isEmpty());
        Assert.assertEquals(expected + 1, live.get(0).getSeq());
        second.close();
    }

    @Test
    public void reconnectWithStaleEpochFallsBackToSnapshot() throws Exception {
        SessionProjectionService service = serviceWithHitl(new RecordingBus());
        List<ConversationFrame> frames = new ArrayList<>();
        AutoCloseable stream = service.openStream(
                "session-1", 1, frames::add, null, "epoch-from-old-process", 3L);
        Assert.assertTrue(frames.stream()
                .anyMatch(frame -> ConversationFrame.FRAME_SNAPSHOT.equals(frame.getFrameType())));
        Assert.assertNotEquals("epoch-from-old-process", frames.get(0).getLogEpoch());
        stream.close();
    }

    @Test
    public void reconnectBeforeWindowFallsBackToSnapshot() throws Exception {
        SessionProjectionService service = serviceWithHitl(new RecordingBus());
        List<ConversationFrame> first = new ArrayList<>();
        AutoCloseable stream = service.openStream("session-1", 1, first::add);
        ConversationFrame snapshot = first.stream()
                .filter(frame -> ConversationFrame.FRAME_SNAPSHOT.equals(frame.getFrameType()))
                .findFirst().orElseThrow();
        String epoch = snapshot.getLogEpoch();
        long baseSeq = snapshot.getSeq();
        stream.close();

        for (int i = 0; i < ConversationDeltaLog.MAX_ENTRIES + 5; i++) {
            service.settleHitl("session-1", "uq_1",
                    Map.of("hitlStatus", "answered", "answers", Map.of("q", "a" + i)));
        }
        Map<?, ?> deltaLog = (Map<?, ?>) service.diagnostics("session-1").get("deltaLog");
        Assert.assertTrue(((Number) deltaLog.get("size")).intValue()
                <= ConversationDeltaLog.MAX_ENTRIES);

        List<ConversationFrame> resumed = new ArrayList<>();
        AutoCloseable second = service.openStream(
                "session-1", 1, resumed::add, null, epoch, baseSeq);
        Assert.assertTrue("超窗水位必须回落快照", resumed.stream()
                .anyMatch(frame -> ConversationFrame.FRAME_SNAPSHOT.equals(frame.getFrameType())));
        second.close();
    }

    @Test
    public void retainedProjectionIsTornDownAfterGrace() throws Exception {
        SessionProjectionService service = serviceWithHitl(new RecordingBus());
        service.setResumeRetentionMillis(30);
        List<ConversationFrame> frames = new ArrayList<>();
        AutoCloseable stream = service.openStream("session-1", 1, frames::add);
        Assert.assertEquals(1, service.liveSessionCount());
        stream.close();
        long deadline = System.currentTimeMillis() + 2_000;
        while (service.liveSessionCount() > 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        Assert.assertEquals("宽限超期后活投影必须拆解", 0, service.liveSessionCount());
    }

    @Test
    public void slowConsumerOverflowResyncsWithSnapshotOthersUnaffected() throws Exception {
        SessionProjectionService service = serviceWithHitl(new RecordingBus());
        service.setSinkPendingLimits(8, Long.MAX_VALUE);
        List<ConversationFrame> slow = new CopyOnWriteArrayList<>();
        List<ConversationFrame> fast = new CopyOnWriteArrayList<>();
        java.util.concurrent.CountDownLatch release =
                new java.util.concurrent.CountDownLatch(1);
        AutoCloseable slowStream = service.openStream("session-1", 1, frame -> {
            slow.add(frame);
            if (ConversationFrame.FRAME_DELTA.equals(frame.getFrameType())) {
                try {
                    release.await(5, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        AutoCloseable fastStream = service.openStream("session-1", 1, fast::add);
        slow.clear();
        fast.clear();
        for (int i = 0; i < 50; i++) {
            service.settleHitl("session-1", "uq_1",
                    Map.of("hitlStatus", "answered", "answers", Map.of("q", "a" + i)));
        }
        // 快连接不受慢连接影响，增量照常到达。
        long deadline = System.currentTimeMillis() + 2_000;
        while (fast.stream().filter(frame ->
                ConversationFrame.FRAME_DELTA.equals(frame.getFrameType())).count() < 50
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        Assert.assertTrue("快连接应收到全部增量", fast.stream().filter(frame ->
                ConversationFrame.FRAME_DELTA.equals(frame.getFrameType())).count() >= 50);
        release.countDown();
        deadline = System.currentTimeMillis() + 2_000;
        while (slow.stream().noneMatch(frame ->
                ConversationFrame.FRAME_SNAPSHOT.equals(frame.getFrameType()))
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        Assert.assertTrue("慢连接超限应以快照 resync 收口", slow.stream().anyMatch(frame ->
                ConversationFrame.FRAME_SNAPSHOT.equals(frame.getFrameType())));
        Assert.assertTrue("慢连接不应积压全部增量", slow.stream().filter(frame ->
                ConversationFrame.FRAME_DELTA.equals(frame.getFrameType())).count() < 50);
        slowStream.close();
        fastStream.close();
    }

    @Test
    public void slowConsumerByteLimitAlsoResyncs() throws Exception {
        SessionProjectionService service = serviceWithHitl(new RecordingBus());
        service.setSinkPendingLimits(10_000, 2_048);
        List<ConversationFrame> slow = new CopyOnWriteArrayList<>();
        java.util.concurrent.CountDownLatch release =
                new java.util.concurrent.CountDownLatch(1);
        AutoCloseable stream = service.openStream("session-1", 1, frame -> {
            slow.add(frame);
            if (ConversationFrame.FRAME_DELTA.equals(frame.getFrameType())) {
                try {
                    release.await(5, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        slow.clear();
        String big = "x".repeat(600);
        for (int i = 0; i < 20; i++) {
            service.settleHitl("session-1", "uq_1",
                    Map.of("hitlStatus", "answered", "answers", Map.of("q", big + i)));
        }
        release.countDown();
        long deadline = System.currentTimeMillis() + 2_000;
        while (slow.stream().noneMatch(frame ->
                ConversationFrame.FRAME_SNAPSHOT.equals(frame.getFrameType()))
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        Assert.assertTrue("字节超限应以快照 resync 收口", slow.stream().anyMatch(frame ->
                ConversationFrame.FRAME_SNAPSHOT.equals(frame.getFrameType())));
        stream.close();
    }

    private SessionProjectionService serviceWithHitl(RecordingBus bus) {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replay =
                Mockito.mock(ConversationHistoryReplayService.class);
        DialogueRunView run = DialogueRunView.builder()
                .id(10L)
                .requestId("request-1")
                .sessionId("session-1")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .queryText("问我一个问题")
                .startedAt(LocalDateTime.of(2026, 12, 1, 10, 0))
                .finishedAt(LocalDateTime.of(2026, 12, 1, 10, 1))
                .createTime(LocalDateTime.of(2026, 12, 1, 9, 59))
                .build();
        Mockito.when(ledger.queryRecentSessionRuns("session-1", 1))
                .thenReturn(List.of(run));
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("messageType", "ask_user_question");
        task.put("questionId", "uq_1");
        task.put("prompt", "请选择 A 还是 B？");
        task.put("questions", List.of(Map.of(
                "question", "A 还是 B？",
                "options", List.of(Map.of("label", "A"), Map.of("label", "B")))));
        task.put("status", "pending");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventData", task);
        TimelineItemView hitl = TimelineItemView.builder()
                .itemId("hitl:uq_1")
                .kind("HITL")
                .status("WAITING_INPUT")
                .orderKey(1L)
                .payload(payload)
                .build();
        Mockito.when(replay.queryRunReplay("request-1"))
                .thenReturn(ConversationRunReplay.builder()
                        .run(run)
                        .timelineItems(List.of(hitl))
                        .build());
        return new SessionProjectionService(ledger, replay, bus);
    }

    private ConversationDelta appendDelta(String text) {
        return ConversationDelta.builder()
                .op(ConversationDelta.OP_APPEND_TEXT)
                .rowId("llm:1")
                .text(text)
                .build();
    }

    private ConversationRow row(String rowId,
                                ConversationRowKind kind,
                                long orderKey,
                                String text) {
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
                .status(ConversationRowStatus.RUNNING)
                .orderKey(orderKey)
                .payload(payload)
                .build();
    }

    private ConversationRow copyRow(ConversationRow row) {
        return row.toBuilder()
                .payload(new LinkedHashMap<>(row.getPayload()))
                .build();
    }

    private static final class RecordingBus implements AgentSessionEventBus {

        private final List<Consumer<AgentSessionStreamFrame>> subscribers =
                new CopyOnWriteArrayList<>();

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
            subscribers.add(subscriber);
            return () -> subscribers.remove(subscriber);
        }
    }

    @Test
    public void inputTextAppendSurvivesDeltaLogReplay() {
        SessionProjection projection = SessionProjection.rebuild(
                "session-1", List.of(), false,
                ConversationRowStatus.RUNNING, "req-1");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("toolName", "Write");
        payload.put("inputText", "window-1");
        payload.put("inputTruncated", false);
        payload.put("inputLength", 100);
        payload.put("inputBodyLength", 90);
        payload.put("inputLineCount", 5);
        ConversationRow tool = ConversationRow.builder()
                .rowId("tool:1").entityId("tool:1").sessionId("session-1")
                .runId("req-1").turnId("req-1")
                .kind(ConversationRowKind.TOOL_CALL)
                .status(ConversationRowStatus.RUNNING)
                .orderKey(10L).payload(payload).build();
        List<ConversationDelta> produced = new ArrayList<>(projection.upsert(tool));
        projection.noteToolInputStable("tool:1", 100);
        long baseSeq = projection.seq();
        for (ConversationDelta delta : produced) {
            projection.recordDelta(delta, "2026-12-28T00:00:00Z");
        }
        baseSeq = projection.seq();
        // 快照口径：inputText 是窗口；断线补发片段接在窗口尾部不重复。
        ConversationSnapshot snapshot = projection.snapshot();
        Assert.assertEquals("window-1", snapshot.getRows().get(0)
                .getPayload().get("inputText"));
        Map<String, Object> nextPayload = new LinkedHashMap<>(payload);
        nextPayload.put("inputText", "window-2");
        nextPayload.put("inputLength", 160);
        nextPayload.put("inputLineCount", 8);
        ConversationRow next = tool.toBuilder().payload(nextPayload).build();
        List<ConversationDelta> appended =
                projection.appendToolInput(next, "frag-a", 100);
        Assert.assertEquals(1, appended.size());
        for (ConversationDelta delta : appended) {
            projection.recordDelta(delta, "2026-12-28T00:00:01Z");
        }
        SessionProjection.DeltaReplay replay = projection.replayAfter(baseSeq);
        Assert.assertNotNull(replay);
        Assert.assertEquals(1, replay.deltas().size());
        ConversationDelta replayed = replay.deltas().get(0).delta();
        // 日志深拷贝必须带 field 与计数，否则补发会拼错字段。
        Assert.assertEquals(ConversationDelta.FIELD_INPUT_TEXT, replayed.getField());
        Assert.assertEquals("frag-a", replayed.getText());
        Assert.assertEquals(Integer.valueOf(160), replayed.getInputLength());
        Assert.assertEquals(Integer.valueOf(8), replayed.getInputLineCount());
        // 坐标断裂时增量拒绝，调用方整行回退。
        Assert.assertTrue(projection.appendToolInput(next, "x", 999).isEmpty());
    }
}
