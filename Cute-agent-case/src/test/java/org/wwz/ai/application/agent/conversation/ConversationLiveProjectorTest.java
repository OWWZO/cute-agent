package org.wwz.ai.application.agent.conversation;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.application.agent.stream.AgentSessionStreamFrame;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;
import org.wwz.ai.domain.agent.conversation.display.ToolDisplay;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineItemView;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class ConversationLiveProjectorTest {

    @Test
    public void contextUsageFrameBecomesSessionStateWithoutNoticeRow() {
        Fixture fixture = new Fixture();
        Map<String, Object> eventData = new LinkedHashMap<>();
        eventData.put("messageType", "context_usage");
        eventData.put("promptTokens", 50_046);
        eventData.put("used", 50_046);
        eventData.put("max", 1_000_000);
        eventData.put("sys", 12_000);
        eventData.put("tools", 3_000);
        eventData.put("history", 35_046);
        Map<String, Object> resultMap = new LinkedHashMap<>();
        resultMap.put("eventData", eventData);
        AgentSessionStreamFrame frame = AgentSessionStreamFrame.builder()
                .runId("req-1")
                .eventSeq(1)
                .status("running")
                .packageType("result")
                .resultMap(resultMap)
                .build();

        List<ConversationDelta> deltas = fixture.projector.onFrame(frame);

        ConversationDelta stateDelta = deltas.stream()
                .filter(delta -> ConversationDelta.OP_UPDATE_STATE.equals(delta.getOp()))
                .findFirst()
                .orElse(null);
        Assert.assertNotNull(stateDelta);
        Assert.assertEquals(Integer.valueOf(50_046),
                stateDelta.getState().getContextUsage().getUsed());
        Assert.assertEquals(Integer.valueOf(1_000_000),
                stateDelta.getState().getContextUsage().getMax());
        Assert.assertTrue(fixture.projection.rows().stream()
                .noneMatch(row -> row.getKind() == ConversationRowKind.SYSTEM_NOTICE));
    }

    @Test
    public void firstFrameCreatesTurnHeaderUserInputAndAssistantRow() {
        Fixture fixture = new Fixture();

        List<ConversationDelta> deltas = fixture.projector.onFrame(
                frame("req-1", 1, "agent_stream", "hello ", false, "running", "写个文件"));

        Assert.assertEquals(3, deltas.size());
        Assert.assertEquals(ConversationRowKind.TURN_HEADER, deltas.get(0).getRow().getKind());
        Assert.assertEquals(ConversationRowKind.USER_INPUT, deltas.get(1).getRow().getKind());
        Assert.assertEquals(ConversationRowKind.ASSISTANT_TEXT, deltas.get(2).getRow().getKind());
    }

    @Test
    public void provisionalOrderBaseIsRekeyedWhenLedgerBaseArrives() {
        SessionProjection projection = SessionProjection.rebuild(
                "session-1", List.of(), false, ConversationRowStatus.RUNNING, null);
        java.util.concurrent.atomic.AtomicReference<Long> base =
                new java.util.concurrent.atomic.AtomicReference<>();
        ConversationLiveProjector projector = new ConversationLiveProjector(
                "session-1", projection, null, null, runId -> base.get());

        projector.onFrame(frame("req-1", 1, "agent_stream", "hello ",
                false, "running", "写个文件"));
        long provisionalHeaderKey =
                projection.row("turn:req-1:header").getOrderKey();
        Assert.assertTrue(provisionalHeaderKey < 5_000_000L);

        base.set(5_000_000L);
        List<ConversationDelta> deltas = projector.onFrame(
                frame("req-1", 2, "agent_stream", "world",
                        false, "running", "写个文件"));

        Assert.assertEquals(4_999_998L,
                projection.row("turn:req-1:header").getOrderKey());
        Assert.assertEquals(4_999_999L,
                projection.row("turn:req-1").getOrderKey());
        Assert.assertTrue(projection.row("llm:1").getOrderKey() >= 5_000_000L);
        Assert.assertTrue(deltas.stream().anyMatch(delta ->
                ConversationDelta.OP_UPSERT_ROW.equals(delta.getOp())
                        && delta.getRow() != null
                        && "turn:req-1:header".equals(delta.getRow().getRowId())
                        && delta.getRow().getOrderKey() == 4_999_998L));
    }

    @Test
    public void streamingTextAppendsToTheSameRow() {
        Fixture fixture = new Fixture();
        fixture.projector.onFrame(
                frame("req-1", 1, "agent_stream", "hello ", false, "running", "写个文件"));

        List<ConversationDelta> deltas = fixture.projector.onFrame(
                frame("req-1", 2, "agent_stream", "world", false, "running", "写个文件"));

        Assert.assertEquals(1, deltas.size());
        Assert.assertEquals(ConversationDelta.OP_APPEND_TEXT, deltas.get(0).getOp());
        Assert.assertEquals("hello world",
                fixture.projection.row("llm:1").getPayload().get("text"));
    }

    @Test
    public void subagentProgressPatchesDispatchRowWithoutCreatingAnotherRow() {
        Fixture fixture = new Fixture();
        fixture.projector.onFrame(toolFrame(
                "req-1", 1, "subagent_start",
                Map.of(
                        "toolName", "Agent",
                        "toolCallId", "call-1",
                        "childSessionId", "sub_1",
                        "childRequestId", "sub:req",
                        "subAgentType", "Explore",
                        "subAgentDescription", "扫描项目",
                        "status", "running"
                ),
                "running", "派发任务"));

        Assert.assertEquals(1, subagentRows(fixture));
        Assert.assertNotNull(fixture.projection.row("subagent:sub_1"));

        fixture.projector.onFrame(toolFrame(
                "req-1", 2, "subagent_progress",
                Map.of(
                        "parentToolUseId", "call-1",
                        "kind", "line",
                        "text", "已读取 3 个文件",
                        "phase", "working",
                        "status", "running",
                        "elapsedMs", 1200
                ),
                "running", "派发任务"));

        Assert.assertEquals(1, subagentRows(fixture));
        ConversationRow row = fixture.projection.row("subagent:sub_1");
        Assert.assertEquals("working", row.getPayload().get("subAgentPhase"));
        Assert.assertEquals(1200L, row.getPayload().get("subAgentElapsedMs"));
        Assert.assertEquals(List.of("已读取 3 个文件"),
                row.getPayload().get("subAgentProgressLines"));
    }

    @Test
    public void subagentProgressWithoutDispatchTargetIsDropped() {
        Fixture fixture = new Fixture();

        List<ConversationDelta> deltas = fixture.projector.onFrame(toolFrame(
                "req-1", 1, "subagent_progress",
                Map.of(
                        "agentId", "agent-1",
                        "kind", "heartbeat",
                        "status", "running",
                        "elapsedMs", 1200
                ),
                "running", "派发任务"));

        Assert.assertTrue(deltas.isEmpty());
        Assert.assertTrue(fixture.projection.rows().isEmpty());
    }

    @Test
    public void finalStreamSnapshotReplacesInsteadOfAppending() {
        Fixture fixture = new Fixture();
        fixture.projector.onFrame(
                frame("req-1", 1, "agent_stream", "LIVE_OK", false, "running", "写个文件"));

        fixture.projector.onFrame(
                frame("req-1", 2, "agent_stream", "LIVE_OK", false, "success", "写个文件", true));

        Assert.assertEquals("LIVE_OK",
                fixture.projection.row("llm:1").getPayload().get("text"));
        Assert.assertEquals("final",
                fixture.projection.row("llm:1").getPayload().get("phase"));
        Assert.assertEquals(ConversationRowStatus.COMPLETED,
                fixture.projection.row("llm:1").getStatus());
    }

    @Test
    public void finalStreamSnapshotRemainsCanonicalWhenResultArrives() {
        Fixture fixture = new Fixture();
        fixture.projector.onFrame(
                frame("req-1", 1, "agent_stream", "LIVE_OK", false, "running",
                        "写个文件", true));

        List<ConversationDelta> deltas = fixture.projector.onFrame(
                frame("req-1", 2, "result", "LIVE_OK", true, "success", "写个文件"));

        Assert.assertFalse(deltas.stream()
                .anyMatch(delta -> ConversationDelta.OP_UPSERT_ROW.equals(delta.getOp())
                        && delta.getRow() != null
                        && "run:req-1:final".equals(delta.getRow().getRowId())));
        Assert.assertNotNull(fixture.projection.row("llm:1"));
        Assert.assertNull(fixture.projection.row("run:req-1:final"));
        Assert.assertEquals("final",
                fixture.projection.row("llm:1").getPayload().get("phase"));
    }

    @Test
    public void runTerminalCompletesRowsLeftRunning() {
        Fixture fixture = new Fixture();
        fixture.projector.onFrame(
                frame("req-1", 1, "agent_stream", "partial", false, "running", "写个文件"));

        fixture.projector.onFrame(
                frame("req-1", 2, "result", "done", true, "success", "写个文件"));

        Assert.assertEquals(ConversationRowStatus.COMPLETED,
                fixture.projection.row("llm:1").getStatus());
        ConversationRow header = fixture.projection.row("turn:req-1:header");
        Assert.assertEquals(ConversationRowStatus.COMPLETED, header.getStatus());
        Assert.assertEquals("COMPLETED", header.getPayload().get("state"));
        Assert.assertEquals(Boolean.TRUE, header.getPayload().get("closed"));
        Assert.assertEquals("run:req-1:final",
                header.getPayload().get("conclusionRowId"));
        Assert.assertEquals(ConversationRunOutcomes.SUCCESS,
                header.getPayload().get("runOutcome"));
        List<?> segments = (List<?>) header.getPayload().get("workSegments");
        Assert.assertEquals(1, segments.size());
        Assert.assertEquals("COMPLETED",
                ((Map<?, ?>) segments.get(0)).get("state"));
    }

    @Test
    public void deepSearchCompletionFrameKeepsReportChaptersAndAnswer() {
        Fixture fixture = new Fixture();
        Map<String, Object> stage = new LinkedHashMap<>();
        stage.put("messageType", "report");
        stage.put("isFinal", true);
        stage.put("query", "新能源汽车行业");
        stage.put("answer", "完整研究报告");
        stage.put("searchResult", Map.of(
                "query", List.of("新能源汽车行业"),
                "docs", List.of(List.of(Map.of(
                        "title", "来源 A",
                        "link", "https://example.com/a"
                ))),
                "chapters", List.of(
                        Map.of(
                                "chapterId", "C1",
                                "chapterTitle", "第一章",
                                "chapterSummary", "第一章总结"
                        ),
                        Map.of(
                                "chapterId", "C2",
                                "chapterTitle", "第二章",
                                "chapterSummary", "第二章总结"
                        )
                )
        ));

        fixture.projector.onFrame(toolFrame(
                "req-1", 1, "deep_search",
                Map.of(
                        "toolName", "deep_search",
                        "toolCallId", "call-ds",
                        "toolParam", Map.of("query", "新能源汽车行业"),
                        "isFinal", true,
                        "stage", stage
                ),
                "running", "研究新能源汽车行业"));

        fixture.projector.onFrame(toolFrame(
                "req-1", 2, "tool_result",
                Map.of(
                        "toolName", "deep_search",
                        "toolCallId", "call-ds",
                        "toolParam", Map.of("query", "新能源汽车行业"),
                        "toolResult", "{\"chapters\":[]}"
                ),
                "running", "研究新能源汽车行业"));

        ConversationRow row = fixture.projection.row("tool:call-ds");
        Assert.assertNotNull(row);
        Assert.assertEquals(ConversationRowStatus.COMPLETED, row.getStatus());
        Map<?, ?> output = (Map<?, ?>) row.getPayload().get("output");
        ToolDisplay.DeepSearch display =
                (ToolDisplay.DeepSearch) output.get("display");
        Assert.assertEquals("完整研究报告", display.answer());
        Assert.assertEquals(2, display.chapters().size());
        Assert.assertEquals("第一章", display.chapters().get(0).title());
        Assert.assertEquals("第二章", display.chapters().get(1).title());
    }

    @Test
    public void deepSearchReportFrameWithoutAnswerKeepsEarlierAnswer() {
        Fixture fixture = new Fixture();
        Map<String, Object> chapterOnlyStage = new LinkedHashMap<>();
        chapterOnlyStage.put("messageType", "report");
        chapterOnlyStage.put("query", "新能源汽车行业");
        chapterOnlyStage.put("searchResult", Map.of(
                "query", List.of("新能源汽车行业"),
                "chapters", List.of(
                        Map.of("chapterId", "C1", "chapterTitle", "第一章"),
                        Map.of("chapterId", "C2", "chapterTitle", "第二章")
                )
        ));
        fixture.projector.onFrame(toolFrame(
                "req-1", 1, "deep_search",
                Map.of(
                        "toolName", "deep_search",
                        "toolCallId", "call-ds",
                        "toolParam", Map.of("query", "新能源汽车行业"),
                        "isFinal", true,
                        "stage", chapterOnlyStage
                ),
                "running", "研究新能源汽车行业"));

        Map<String, Object> answerStage = new LinkedHashMap<>();
        answerStage.put("messageType", "report");
        answerStage.put("query", "新能源汽车行业");
        answerStage.put("answer", "完整研究报告");
        fixture.projector.onFrame(toolFrame(
                "req-1", 2, "deep_search",
                Map.of(
                        "toolName", "deep_search",
                        "toolCallId", "call-ds",
                        "toolParam", Map.of("query", "新能源汽车行业"),
                        "isFinal", false,
                        "stage", answerStage
                ),
                "running", "研究新能源汽车行业"));

        fixture.projector.onFrame(toolFrame(
                "req-1", 3, "deep_search",
                Map.of(
                        "toolName", "deep_search",
                        "toolCallId", "call-ds",
                        "toolParam", Map.of("query", "新能源汽车行业"),
                        "isFinal", false,
                        "stage", chapterOnlyStage
                ),
                "running", "研究新能源汽车行业"));

        ConversationRow row = fixture.projection.row("tool:call-ds");
        Assert.assertNotNull(row);
        Map<?, ?> output = (Map<?, ?>) row.getPayload().get("output");
        ToolDisplay.DeepSearch display =
                (ToolDisplay.DeepSearch) output.get("display");
        Assert.assertEquals("完整研究报告", display.answer());
        Assert.assertEquals(2, display.chapters().size());
    }

    @Test
    public void hitlYieldStaysWaitingInputInsteadOfIncomplete() {
        Fixture fixture = new Fixture();
        fixture.projector.onFrame(
                frame("req-1", 1, "agent_stream", "先问一下", false, "running", "问我"));

        fixture.projector.onFrame(
                frame("req-1", 2, "ask_user_question", "", true, "waiting_input", "问我"));

        ConversationRow header = fixture.projection.row("turn:req-1:header");
        Assert.assertEquals(ConversationRowStatus.WAITING_INPUT, header.getStatus());
        Assert.assertEquals("WAITING_INPUT", header.getPayload().get("state"));
        Assert.assertEquals(ConversationRunOutcomes.WAITING_INPUT,
                header.getPayload().get("runOutcome"));
    }

    @Test
    public void finalAnswerCollapsesDuplicatedStreamedText() {
        Fixture fixture = new Fixture();
        fixture.projector.onFrame(
                frame("req-1", 1, "agent_stream", "hello ", false, "running", "写个文件"));
        fixture.projector.onFrame(
                frame("req-1", 2, "agent_stream", "world", false, "running", "写个文件"));

        List<ConversationDelta> deltas = fixture.projector.onFrame(
                frame("req-1", 3, "result", "hello world", true, "success", "写个文件"));

        Assert.assertTrue(deltas.stream()
                .anyMatch(delta -> ConversationDelta.OP_REMOVE_ROW.equals(delta.getOp())
                        && "llm:1".equals(delta.getRowId())));
        Assert.assertNull(fixture.projection.row("llm:1"));
        Assert.assertNotNull(fixture.projection.row("run:req-1:final"));
        Assert.assertEquals(ConversationRowStatus.COMPLETED,
                fixture.projection.row("turn:req-1:header").getStatus());
    }

    @Test
    public void resumeRunSharesTurnWithoutDuplicatingUserInput() {
        Fixture fixture = new Fixture();
        fixture.projector.onFrame(
                frame("req-1", 1, "agent_stream", "a", false, "running", "写个文件"));

        fixture.projector.onFrame(
                frame("resume_1", 2, "agent_stream", "b", false, "running", ""));

        long headers = fixture.projection.rows().stream()
                .filter(row -> row.getKind() == ConversationRowKind.TURN_HEADER)
                .count();
        long inputs = fixture.projection.rows().stream()
                .filter(row -> row.getKind() == ConversationRowKind.USER_INPUT)
                .count();
        Assert.assertEquals(1, headers);
        Assert.assertEquals(1, inputs);
        Assert.assertTrue(fixture.projection.rows().stream()
                .allMatch(row -> "req-1".equals(row.getTurnId())));
    }

    @Test
    public void continuationRunReopensSettledTurnHeader() {
        Fixture fixture = new Fixture();
        fixture.projector.onFrame(
                frame("req-1", 1, "agent_stream", "a", false, "running", "写个文件"));
        fixture.projector.onFrame(
                frame("req-1", 2, "result", "done", true, "success", "写个文件"));
        Assert.assertEquals(ConversationRowStatus.COMPLETED,
                fixture.projection.row("turn:req-1:header").getStatus());
        Assert.assertEquals(Boolean.TRUE,
                fixture.projection.row("turn:req-1:header").getPayload().get("closed"));
        Assert.assertEquals("run:req-1:final",
                fixture.projection.row("turn:req-1:header")
                        .getPayload().get("conclusionRowId"));
        Assert.assertTrue(fixture.projection.rows().stream()
                .anyMatch(row -> row.getKind() == ConversationRowKind.ASSISTANT_TEXT
                        && "final".equals(row.getPayload().get("phase"))));

        fixture.projector.onFrame(
                frame("resume_1", 3, "agent_stream", "b", false, "running", ""));

        ConversationRow reopened = fixture.projection.row("turn:req-1:header");
        Assert.assertEquals(ConversationRowStatus.RUNNING, reopened.getStatus());
        Assert.assertEquals("RUNNING", reopened.getPayload().get("state"));
        Assert.assertEquals(2,
                ((List<?>) reopened.getPayload().get("workSegments")).size());
        Assert.assertEquals(Boolean.FALSE, reopened.getPayload().get("closed"));
        Assert.assertNull(reopened.getPayload().get("conclusionRowId"));
        Assert.assertTrue(fixture.projection.rows().stream()
                .filter(row -> row.getKind() == ConversationRowKind.ASSISTANT_TEXT)
                .noneMatch(row -> "final".equals(row.getPayload().get("phase"))));

        fixture.projector.onFrame(
                frame("resume_1", 4, "result", "done", true, "success", ""));

        ConversationRow settled = fixture.projection.row("turn:req-1:header");
        Assert.assertEquals(ConversationRowStatus.COMPLETED, settled.getStatus());
        Assert.assertEquals("COMPLETED", settled.getPayload().get("state"));
        Assert.assertNotNull(settled.getPayload().get("activeMs"));
    }

    @Test
    public void emptyFinishedFailedFrameStillSettlesTurnHeader() {
        Fixture fixture = new Fixture();
        fixture.projector.onFrame(
                frame("req-1", 1, "agent_stream", "partial", false, "running", "写个文件"));

        // stream failed 的失败帧曾 resultMap 为空被投影层整帧丢弃，轮头永不收口。
        AgentSessionStreamFrame failed = AgentSessionStreamFrame.builder()
                .runId("req-1")
                .reqId("req-1")
                .eventSeq(2)
                .status("failed")
                .finished(true)
                .errorMsg("Agent 执行失败，请稍后重试")
                .packageType("result")
                .resultMap(Map.of())
                .build();
        fixture.projector.onFrame(failed);

        ConversationRow header = fixture.projection.row("turn:req-1:header");
        Assert.assertEquals(ConversationRowStatus.FAILED, header.getStatus());
        Assert.assertEquals("FAILED", header.getPayload().get("state"));
        Assert.assertEquals(Boolean.TRUE, header.getPayload().get("closed"));
        Assert.assertEquals(ConversationRunOutcomes.FAILED,
                header.getPayload().get("runOutcome"));
        Assert.assertEquals(ConversationRowStatus.FAILED, fixture.projection.status());

        // 同一 run 迟到的 RUNNING 帧不能把终态重新打开（假活计时）。
        fixture.projector.onFrame(
                frame("req-1", 3, "agent_stream", "late", false, "running", "写个文件"));
        Assert.assertEquals(ConversationRowStatus.FAILED,
                fixture.projection.row("turn:req-1:header").getStatus());
        Assert.assertEquals("FAILED",
                fixture.projection.row("turn:req-1:header").getPayload().get("state"));
        Assert.assertEquals(ConversationRowStatus.FAILED, fixture.projection.status());
    }

    @Test
    public void toolFailureAbsorbedByFinalAnswerKeepsSuccessWithFailureHint() {
        Fixture fixture = new Fixture();
        fixture.projector.onFrame(toolFrame(
                "req-1", 1, "tool_call",
                Map.of("toolCallId", "call-1", "toolName", "Read"),
                "running", "读文件"));
        fixture.projector.onFrame(toolFrame(
                "req-1", 2, "tool_result",
                Map.of(
                        "toolCallId", "call-1",
                        "toolName", "Read",
                        "status", "error",
                        "errorMsg", "ENOENT: no such file"
                ),
                "running", "读文件"));
        fixture.projector.onFrame(
                frame("req-1", 3, "result", "文件不存在，已说明原因", true, "success", "读文件"));

        ConversationRow header = fixture.projection.row("turn:req-1:header");
        // run 状态判定不动：仍是 SUCCESS / COMPLETED，只多一个失败提示信号给标题。
        Assert.assertEquals(ConversationRowStatus.COMPLETED, header.getStatus());
        Assert.assertEquals(ConversationRunOutcomes.SUCCESS,
                header.getPayload().get("runOutcome"));
        Assert.assertEquals(Boolean.TRUE, header.getPayload().get("hasToolFailure"));
    }

    @Test
    public void stoppedTerminalFrameKeepsStoppedOutcomeEvenWithMissingAnswerText() {
        Fixture fixture = new Fixture();
        fixture.projector.onFrame(
                frame("req-1", 1, "agent_stream", "执行到一半", false, "running", "写个文件"));

        fixture.projector.onFrame(frame(
                "req-1", 2, "result",
                "任务已执行完成，但未能生成面向用户的最终说明。请补充问题后重试，或查看过程中的工具结果。",
                true, "stopped", "写个文件"));

        ConversationRow header = fixture.projection.row("turn:req-1:header");
        Assert.assertEquals("CANCELLED", header.getPayload().get("state"));
        Assert.assertEquals(ConversationRunOutcomes.STOPPED,
                header.getPayload().get("runOutcome"));
    }

    @Test
    public void lateQueryFrameStillFillsMissingUserInput() {
        Fixture fixture = new Fixture();
        fixture.projector.onFrame(
                frame("req-1", 1, "agent_stream", "a", false, "running", ""));

        fixture.projector.onFrame(
                frame("req-1", 2, "agent_stream", "b", false, "running", "写个文件"));

        Assert.assertEquals("写个文件",
                fixture.projection.row("turn:req-1").getPayload().get("text"));
    }

    @Test
    public void missingQueryFramesFallBackToLedgerPrompt() {
        SessionProjection projection = SessionProjection.rebuild(
                "session-1", List.of(), false, ConversationRowStatus.RUNNING, null);
        ConversationLiveProjector projector = new ConversationLiveProjector(
                "session-1",
                projection,
                runId -> "req-2".equals(runId) ? "从账本回填的提示词" : null
        );

        projector.onFrame(
                frame("req-2", 1, "agent_stream", "ok", false, "running", ""));
        projector.onFrame(
                frame("req-2", 2, "result", "ok", true, "success", ""));

        List<ConversationRow> inputs = projection.rows().stream()
                .filter(row -> row.getKind() == ConversationRowKind.USER_INPUT)
                .toList();
        Assert.assertEquals(1, inputs.size());
        Assert.assertEquals("从账本回填的提示词", inputs.get(0).getPayload().get("text"));
    }

    @Test
    public void sessionScopedRunIdMustNotCreateTurn() {
        Fixture fixture = new Fixture();
        AgentSessionStreamFrame frame = AgentSessionStreamFrame.builder()
                .runId("session-1")
                .eventSeq(1)
                .packageType("result")
                .resultMap(Map.of("eventData", Map.of(
                        "messageType", "file",
                        "requestId", "session-1",
                        "runId", "session-1"
                )))
                .build();

        Assert.assertTrue(fixture.projector.onFrame(frame).isEmpty());
        Assert.assertTrue(fixture.projection.rows().isEmpty());
    }

    @Test
    public void wakeControlFrameMarksNextHeaderAsBackgroundWake() {
        Fixture fixture = new Fixture();
        AgentSessionStreamFrame wake = AgentSessionStreamFrame.builder()
                .runId("wake-1")
                .packageType("run_wake")
                .resultMap(Map.of(
                        "triggerSource", "background_task",
                        "origin", "backgroundResult",
                        "originMeta", Map.of(
                                "backgroundSource", "subagent",
                                "workId", "task-1",
                                "title", "后台子 Agent 完成"
                        )))
                .build();

        Assert.assertTrue(fixture.projector.onFrame(wake).isEmpty());

        fixture.projector.onFrame(frame(
                "wake-1", 1, "agent_stream", "继续执行", false, "running",
                "后台任务已完成，正在继续处理"));

        Assert.assertEquals(
                ExecutionLedgerConstants.RUN_KIND_BACKGROUND_WAKE,
                fixture.projection.row("turn:wake-1:header").getPayload().get("runKind")
        );
        ConversationRow header = fixture.projection.row("turn:wake-1:header");
        Assert.assertEquals("backgroundResult", header.getPayload().get("origin"));
        Assert.assertEquals("后台子 Agent 完成", header.getPayload().get("title"));
        Assert.assertTrue(fixture.projection.rows().stream()
                .noneMatch(row -> row.getKind() == ConversationRowKind.USER_INPUT));
    }

    @Test
    public void continuationPrefersExplicitTurnIdOverResumePrefix() {
        SessionProjection projection = SessionProjection.rebuild(
                "session-1", List.of(), false, ConversationRowStatus.RUNNING, null);
        ConversationLiveProjector projector = new ConversationLiveProjector(
                "session-1",
                projection,
                null,
                runId -> "run-next".equals(runId) ? "turn-origin" : null
        );

        projector.onFrame(frame("turn-origin", 1, "agent_stream", "a", false, "running", "第一轮"));
        projector.onFrame(frame("run-next", 2, "agent_stream", "b", false, "running", ""));

        Assert.assertEquals(1, projection.rows().stream()
                .filter(row -> row.getKind() == ConversationRowKind.TURN_HEADER)
                .count());
        Assert.assertTrue(projection.rows().stream()
                .allMatch(row -> "turn-origin".equals(row.getTurnId())));
    }

    @Test
    public void resumePrefixIsOnlyLegacyFallbackWhenLedgerHasNoTurnId() {
        SessionProjection projection = SessionProjection.rebuild(
                "session-1", List.of(), false, ConversationRowStatus.RUNNING, null);
        ConversationLiveProjector projector = new ConversationLiveProjector(
                "session-1",
                projection,
                null,
                runId -> null
        );

        projector.onFrame(frame("req-1", 1, "agent_stream", "a", false, "running", "第一轮"));
        projector.onFrame(frame("resume_1", 2, "agent_stream", "b", false, "running", ""));

        Assert.assertEquals(1, projection.rows().stream()
                .filter(row -> row.getKind() == ConversationRowKind.TURN_HEADER)
                .count());
        Assert.assertTrue(projection.rows().stream()
                .allMatch(row -> "req-1".equals(row.getTurnId())));
    }

    @Test
    public void liveFrameDoesNotOverwriteColdTurnHeaderOrUserInput() {
        SessionProjection projection = SessionProjection.rebuild(
                "session-1",
                List.of(
                        row("turn:req-1:header", ConversationRowKind.TURN_HEADER,
                                "req-1", 1L, Map.of("title", "写个文件")),
                        row("turn:req-1", ConversationRowKind.USER_INPUT,
                                "req-1", 2L, Map.of("text", "写个文件"))
                ),
                false,
                ConversationRowStatus.COMPLETED,
                "req-1");
        ConversationLiveProjector projector =
                new ConversationLiveProjector("session-1", projection);

        List<ConversationDelta> deltas = projector.onFrame(
                frame("req-1", 3, "agent_stream", "hello", false, "running", ""));

        Assert.assertTrue(deltas.stream().anyMatch(delta ->
                ConversationDelta.OP_UPSERT_ROW.equals(delta.getOp())
                        && delta.getRow() != null
                        && delta.getRow().getKind() == ConversationRowKind.ASSISTANT_TEXT));
        Assert.assertEquals(ConversationRowStatus.RUNNING, projection.status());
        Assert.assertEquals("写个文件",
                projection.row("turn:req-1:header").getPayload().get("title"));
        Assert.assertEquals("写个文件",
                projection.row("turn:req-1").getPayload().get("text"));
    }

    @Test
    public void liveWakeFrameAdvancesSessionStatusAndLatestRun() {
        SessionProjection projection = SessionProjection.rebuild(
                "session-1", List.of(), false, ConversationRowStatus.CANCELLED, "req-old");
        ConversationLiveProjector projector =
                new ConversationLiveProjector("session-1", projection);

        List<ConversationDelta> deltas = projector.onFrame(
                AgentSessionStreamFrame.builder()
                        .runId("wake-1")
                        .packageType("run_wake")
                        .resultMap(Map.of("triggerSource", "user_inbox"))
                        .build());

        Assert.assertEquals(ConversationRowStatus.RUNNING, projection.status());
        Assert.assertEquals("wake-1", projection.snapshot().getLatestRequestId());
        Assert.assertTrue(deltas.stream()
                .anyMatch(delta -> ConversationDelta.OP_UPDATE_STATE.equals(delta.getOp())));
    }

    @Test
    public void liveResumeAfterColdSnapshotKeepsTheSameTurn() {
        SessionProjection projection = SessionProjection.rebuild(
                "session-1",
                List.of(
                        row("turn:req-1:header", ConversationRowKind.TURN_HEADER,
                                "req-1", 1L, Map.of("title", "写个文件")),
                        row("turn:req-1", ConversationRowKind.USER_INPUT,
                                "req-1", 2L, Map.of("text", "写个文件")),
                        row("llm:1", ConversationRowKind.ASSISTANT_TEXT,
                                "req-1", 3L, Map.of("text", "第一轮完成"))
                ),
                false,
                ConversationRowStatus.COMPLETED,
                "req-1");
        ConversationLiveProjector projector =
                new ConversationLiveProjector("session-1", projection);

        projector.onFrame(frame("resume_1", 4, "agent_stream", "续跑", false, "running", ""));

        long headers = projection.rows().stream()
                .filter(row -> row.getKind() == ConversationRowKind.TURN_HEADER)
                .count();
        long inputs = projection.rows().stream()
                .filter(row -> row.getKind() == ConversationRowKind.USER_INPUT)
                .count();
        Assert.assertEquals(1, headers);
        Assert.assertEquals(1, inputs);
        Assert.assertTrue(projection.rows().stream()
                .allMatch(row -> "req-1".equals(row.getTurnId())));
    }

    @Test
    public void liveAndColdAgreeOnAssistantRows() {
        Fixture fixture = new Fixture();
        fixture.projector.onFrame(
                frame("req-1", 1, "agent_stream", "hello ", false, "running", "写个文件"));
        fixture.projector.onFrame(
                frame("req-1", 2, "agent_stream", "world", false, "running", "写个文件"));
        fixture.projector.onFrame(
                frame("req-1", 3, "result", "hello world", true, "success", "写个文件"));

        DialogueRunView run = DialogueRunView.builder()
                .id(1L)
                .requestId("req-1")
                .sessionId("session-1")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .queryText("写个文件")
                .startedAt(LocalDateTime.of(2026, 12, 8, 10, 0))
                .finishedAt(LocalDateTime.of(2026, 12, 8, 10, 1))
                .build();
        List<ConversationRow> cold = ConversationRowNormalizer.normalize(
                ConversationRowMapper.mapRun("req-1", run, List.of(
                        item("llm:1", "agent_stream", "hello world"),
                        item("run:req-1:final", "result", "hello world")
                )));

        List<ConversationRow> liveAssistant = fixture.projection.rows().stream()
                .filter(row -> row.getKind() == ConversationRowKind.ASSISTANT_TEXT)
                .toList();

        Assert.assertEquals(1, cold.size());
        Assert.assertEquals(1, liveAssistant.size());
        Assert.assertEquals(cold.get(0).getRowId(), liveAssistant.get(0).getRowId());
        Assert.assertEquals(cold.get(0).getPayload().get("text"),
                liveAssistant.get(0).getPayload().get("text"));
    }

    @Test
    public void streamingToolDeltasKeepOneCardAndMergeIntoCanonicalTool() {
        Fixture fixture = new Fixture();

        fixture.projector.onFrame(toolFrame(
                "req-1", 1, "tool_call_delta",
                Map.of(
                        "streamToolKey", "stream:abc",
                        "toolName", "Bash",
                        "argumentsRaw", "{\"command\":\"l",
                        "argsStreaming", true
                ),
                "running", "写个文件"));

        Assert.assertNotNull(fixture.projection.row("tool:stream:abc"));
        Assert.assertEquals(1, toolRows(fixture));

        fixture.projector.onFrame(toolFrame(
                "req-1", 2, "tool_call_delta",
                Map.of(
                        "streamToolKey", "stream:abc",
                        "toolName", "Bash",
                        "argumentsRaw", "{\"command\":\"ls\"}",
                        "argsStreaming", true
                ),
                "running", "写个文件"));

        Assert.assertEquals(1, toolRows(fixture));
        Assert.assertEquals("{\"command\":\"ls\"}",
                fixture.projection.row("tool:stream:abc").getPayload().get("inputText"));

        fixture.projector.onFrame(toolFrame(
                "req-1", 3, "tool_call",
                Map.of(
                        "toolCallId", "call-1",
                        "streamToolKey", "stream:abc",
                        "toolName", "Bash"
                ),
                "running", "写个文件"));

        Assert.assertNull(fixture.projection.row("tool:stream:abc"));
        Assert.assertNotNull(fixture.projection.row("tool:call-1"));
        Assert.assertEquals(1, toolRows(fixture));
        Assert.assertEquals("{\"command\":\"ls\"}",
                fixture.projection.row("tool:call-1").getPayload().get("inputText"));

        fixture.projector.onFrame(toolFrame(
                "req-1", 4, "tool_result",
                Map.of(
                        "toolCallId", "call-1",
                        "toolName", "Bash",
                        "toolResult", "ok"
                ),
                "success", "写个文件"));

        Assert.assertEquals(1, toolRows(fixture));
        Assert.assertEquals(ConversationRowStatus.COMPLETED,
                fixture.projection.row("tool:call-1").getStatus());
        Assert.assertEquals("Bash",
                fixture.projection.row("tool:call-1").getPayload().get("toolName"));
    }

    /**
     * MCP 卡片由 ToolCall 包装帧和真实 MCP 帧拼成：服务可读名只在首帧的 input 元数据里，
     * 终态帧只带原始参数。合并后必须按合并事实重投影 display，否则卡片头会退回归一化片段。
     */
    @Test
    public void mcpCardKeepsReadableServerNameAcrossTerminalFrame() {
        Fixture fixture = new Fixture();

        fixture.projector.onFrame(toolFrame(
                "req-1", 1, "tool_call",
                Map.of(
                        "toolCallId", "call-1",
                        "streamToolKey", "stream:mcp",
                        "toolName", "mcp__sjxj4dp__maps_weather",
                        "input", Map.of(
                                "city", "北京",
                                "__mcpServerName", "高德地图",
                                "__toolDescription", "查询城市天气"
                        )
                ),
                "running", "查天气"));

        fixture.projector.onFrame(toolFrame(
                "req-1", 2, "tool_result",
                Map.of(
                        "toolCallId", "call-1",
                        "toolName", "mcp__sjxj4dp__maps_weather",
                        "input", Map.of("city", "北京"),
                        "toolResult", "晴"
                ),
                "success", "查天气"));

        Map<String, Object> payload = fixture.projection.row("tool:call-1").getPayload();
        Map<?, ?> input = (Map<?, ?>) payload.get("input");
        Assert.assertEquals("北京", input.get("city"));
        Map<?, ?> output = (Map<?, ?>) payload.get("output");
        ToolDisplay.Mcp display = (ToolDisplay.Mcp) output.get("display");
        Assert.assertEquals("高德地图", display.serverName());
        Assert.assertEquals("maps_weather", display.toolName());
        Assert.assertEquals(Map.of("city", "北京"), display.parameters());
    }

    @Test
    public void planApprovalHitlReplacesRunningExitPlanModeToolRow() {
        Fixture fixture = new Fixture();

        fixture.projector.onFrame(toolFrame(
                "req-1", 1, "tool_call",
                Map.of(
                        "toolCallId", "call-plan-1",
                        "streamToolKey", "call-plan-1",
                        "toolName", "ExitPlanMode",
                        "input", Map.of("plan", "## Plan A")
                ),
                "running", "写个计划"));

        Assert.assertEquals(1, toolRows(fixture));
        Assert.assertNotNull(fixture.projection.row("tool:call-plan-1"));

        fixture.projector.onFrame(toolFrame(
                "req-1", 2, "plan_approval",
                Map.of(
                        "approvalId", "pa-1",
                        "toolCallId", "call-plan-1",
                        "planContent", "## Plan A",
                        "planFilePath", ".cute/plan.md",
                        "status", "pending"
                ),
                "waiting_input", "写个计划"));

        Assert.assertEquals(0, toolRows(fixture));
        Assert.assertNull(fixture.projection.row("tool:call-plan-1"));
        ConversationRow hitl = fixture.projection.row("hitl:pa-1");
        Assert.assertNotNull(hitl);
        Assert.assertEquals("plan_approval", hitl.getPayload().get("interactionType"));
        Assert.assertEquals("call-plan-1", hitl.getPayload().get("toolCallId"));
        Assert.assertEquals("## Plan A", hitl.getPayload().get("planContent"));
    }

    @Test
    public void desktopControlHitlReplacesRunningRequestDesktopControlToolRow() {
        Fixture fixture = new Fixture();

        fixture.projector.onFrame(toolFrame(
                "req-1", 1, "tool_call",
                Map.of(
                        "toolCallId", "call-desktop-1",
                        "streamToolKey", "call-desktop-1",
                        "toolName", "RequestDesktopControl",
                        "input", Map.of("reason", "请登录桌面")
                ),
                "running", "需要我操作桌面"));

        Assert.assertEquals(1, toolRows(fixture));
        Assert.assertNotNull(fixture.projection.row("tool:call-desktop-1"));

        fixture.projector.onFrame(toolFrame(
                "req-1", 2, "desktop_control",
                Map.of(
                        "controlId", "dc-1",
                        "toolCallId", "call-desktop-1",
                        "reason", "请登录桌面",
                        "streamUrl", "https://desktop.test/vnc.html",
                        "status", "pending"
                ),
                "waiting_input", "需要我操作桌面"));

        Assert.assertEquals(0, toolRows(fixture));
        Assert.assertNull(fixture.projection.row("tool:call-desktop-1"));
        ConversationRow hitl = fixture.projection.row("hitl:dc-1");
        Assert.assertNotNull(hitl);
        Assert.assertEquals("desktop_control", hitl.getPayload().get("interactionType"));
        Assert.assertEquals("call-desktop-1", hitl.getPayload().get("toolCallId"));
        Assert.assertEquals("请登录桌面", hitl.getPayload().get("reason"));
    }

    private long toolRows(Fixture fixture) {
        return fixture.projection.rows().stream()
                .filter(row -> row.getKind() == ConversationRowKind.TOOL_CALL)
                .count();
    }

    private long subagentRows(Fixture fixture) {
        return fixture.projection.rows().stream()
                .filter(row -> row.getKind() == ConversationRowKind.SUBAGENT)
                .count();
    }

    private AgentSessionStreamFrame toolFrame(String runId,
                                              long eventSeq,
                                              String messageType,
                                              Map<String, Object> stagePayload,
                                              String status,
                                              String query) {
        Map<String, Object> eventData = new LinkedHashMap<>(stagePayload);
        eventData.put("agentType", "main");
        eventData.put("messageType", messageType);

        Map<String, Object> resultMap = new LinkedHashMap<>();
        resultMap.put("eventData", eventData);
        return AgentSessionStreamFrame.builder()
                .runId(runId)
                .eventSeq(eventSeq)
                .status(status)
                .finished(false)
                .query(query)
                .packageType("result")
                .resultMap(resultMap)
                .build();
    }

    private AgentSessionStreamFrame frame(String runId,
                                          long eventSeq,
                                          String messageType,
                                          String text,
                                          boolean finished,
                                          String status,
                                          String query) {
        return frame(runId, eventSeq, messageType, text, finished, status, query, false);
    }

    private AgentSessionStreamFrame frame(String runId,
                                          long eventSeq,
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
        Map<String, Object> eventData = new LinkedHashMap<>();
        eventData.putAll(task);
        Map<String, Object> resultMap = new LinkedHashMap<>();
        resultMap.put("eventData", eventData);
        return AgentSessionStreamFrame.builder()
                .runId(runId)
                .eventSeq(eventSeq)
                .status(status)
                .finished(finished)
                .query(query)
                .packageType("result")
                .resultMap(resultMap)
                .build();
    }

    private TimelineItemView item(String itemId, String messageType, String text) {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("messageType", messageType);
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

    private ConversationRow row(String rowId,
                                ConversationRowKind kind,
                                String turnId,
                                long orderKey,
                                Map<String, Object> payload) {
        return ConversationRow.builder()
                .protocolVersion(ConversationRow.PROTOCOL_VERSION)
                .rowId(rowId)
                .entityId(rowId)
                .sessionId("session-1")
                .runId(turnId)
                .turnId(turnId)
                .kind(kind)
                .status(ConversationRowStatus.COMPLETED)
                .orderKey(orderKey)
                .createdAt("2026-12-08T10:00:00Z")
                .updatedAt("2026-12-08T10:00:00Z")
                .payload(new LinkedHashMap<>(payload))
                .build();
    }


    @Test
    public void toolInputIncrementalBandwidthIsLinearFor2000LineWrite()
            throws Exception {
        Fixture fixture = new Fixture();
        com.fasterxml.jackson.databind.ObjectMapper mapper =
                new com.fasterxml.jackson.databind.ObjectMapper();
        StringBuilder raw = new StringBuilder(
                "{\"file_path\":\"big.ts\",\"content\":\"");
        String previousStable = "";
        long incrementalBytes = 0;
        long upsertBytes = 0;
        int appendFrames = 0;
        for (int chunk = 0; chunk < 20; chunk++) {
            for (int i = 0; i < 100; i++) {
                raw.append("line-").append(chunk * 100 + i).append("\\n");
            }
            if (chunk == 19) {
                raw.append("\"}");
            }
            org.wwz.ai.domain.agent.runtime.llm.ToolArgumentPreviewSanitizer.Preview
                    preview = org.wwz.ai.domain.agent.runtime.llm
                    .ToolArgumentPreviewSanitizer.preview("write", raw.toString());
            String stable = preview.stableText();
            Map<String, Object> stage = new LinkedHashMap<>();
            stage.put("streamToolKey", "stream:big");
            stage.put("toolName", "Write");
            stage.put("argumentsRaw", preview.text());
            stage.put("argsStreaming", true);
            stage.put("truncated", preview.truncated());
            stage.put("argumentsLength", preview.argumentsLength());
            stage.put("argumentsBodyLength", preview.bodyLength());
            stage.put("argumentsLineCount", preview.bodyLineCount());
            stage.put("argumentsDeltaReset", !stable.startsWith(previousStable));
            stage.put("argumentsDeltaFrom", previousStable.length());
            stage.put("argumentsStableLength", stable.length());
            if (stable.startsWith(previousStable)) {
                stage.put("argumentsDelta",
                        stable.substring(previousStable.length()));
            }
            previousStable = stable;
            List<ConversationDelta> deltas = fixture.projector.onFrame(toolFrame(
                    "req-1", chunk + 1, "tool_call_delta", stage,
                    "running", "write big file"));
            for (ConversationDelta delta : ConversationDeltaCoalescer.coalesce(deltas)) {
                if (ConversationDelta.FIELD_INPUT_TEXT.equals(delta.getField())) {
                    appendFrames++;
                }
                incrementalBytes += mapper.writeValueAsBytes(delta).length;
            }
            // 改前口径：每帧整行 upsert 带头尾窗口全文。
            ConversationRow row = fixture.projection.row("tool:stream:big");
            upsertBytes += mapper.writeValueAsBytes(ConversationDelta.builder()
                    .op(ConversationDelta.OP_UPSERT_ROW).row(row).build()).length;
        }
        long fileBytes = raw.toString().getBytes(
                java.nio.charset.StandardCharsets.UTF_8).length;
        System.out.println("[tool-input-bandwidth] fileBytes=" + fileBytes
                + " incrementalBytes=" + incrementalBytes
                + " upsertWindowBytes=" + upsertBytes
                + " appendFrames=" + appendFrames);
        Assert.assertEquals(19, appendFrames);
        Assert.assertTrue("incremental " + incrementalBytes
                        + " should stay same order as file " + fileBytes,
                incrementalBytes < fileBytes * 2);
        Assert.assertTrue("incremental " + incrementalBytes
                        + " should beat window upsert " + upsertBytes,
                incrementalBytes * 2 < upsertBytes);
        ConversationRow row = fixture.projection.row("tool:stream:big");
        Assert.assertEquals(2000, row.getPayload().get("inputLineCount"));
        Assert.assertTrue(String.valueOf(row.getPayload().get("inputText"))
                .length() <= 4096);
    }

    private static final class Fixture {

        private final SessionProjection projection = SessionProjection.rebuild(
                "session-1", List.of(), false, ConversationRowStatus.RUNNING, null);
        private final ConversationLiveProjector projector =
                new ConversationLiveProjector("session-1", projection);
    }
}
