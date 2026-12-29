package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.model.ArtifactRecordCommand;
import org.wwz.ai.domain.agent.ledger.model.ConversationSessionCursor;
import org.wwz.ai.domain.agent.ledger.model.ArtifactView;
import org.wwz.ai.domain.agent.ledger.model.ConversationHistoryDetail;
import org.wwz.ai.domain.agent.ledger.model.ConversationRunReplay;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunStartRecord;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.ExecutionRunDetail;
import org.wwz.ai.domain.agent.ledger.model.LlmInvocationFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.LlmInvocationStartRecord;
import org.wwz.ai.domain.agent.ledger.model.LlmInvocationView;
import org.wwz.ai.domain.agent.ledger.model.RunCursor;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationBatchStartRecord;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationView;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.FileToolOutput;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.ToolFileRef;
import org.wwz.ai.application.agent.conversation.ConversationRowMapper;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 执行账本查询服务测试。
 */
public class ExecutionLedgerQueryServiceTest {

    @Test
    public void shouldQueryRunDetailRecentToolsAndRecentSessionRuns() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        seedRun(ctx, "req-query-001", "session-query-001", "user-query-001", "file_tool", 1, "report-1.md");
        seedRun(ctx, "req-query-002", "session-query-001", "user-query-001", "file_tool", 2, "report-2.md");

        ExecutionRunDetail detail = ctx.queryService.queryRunDetail("req-query-001");
        Assert.assertNotNull(detail);
        Assert.assertEquals("req-query-001", detail.getRun().getRequestId());
        Assert.assertEquals(1, detail.getToolInvocations().size());
        Assert.assertEquals(1, detail.getArtifacts().size());
        Assert.assertNull(detail.getToolInvocations().get(0).getStructuredOutput());
        Assert.assertEquals("report-1.md", detail.getArtifacts().get(0).getFileName());
        Assert.assertEquals("req-query-001", detail.getArtifacts().get(0).getRequestId());

        List<ToolInvocationView> recentTools = ctx.queryService.queryRecentToolInvocations(
                "user-query-001", "file_tool", 100);
        Assert.assertEquals(2, recentTools.size());
        Assert.assertEquals("req-query-002", recentTools.get(0).getRequestId());
        Assert.assertEquals(Integer.valueOf(1), recentTools.get(0).getArtifactCount());
        Assert.assertNull(recentTools.get(0).getStructuredOutput());
        // 越权路径：其他用户按同一工具名查询必须查不到任何记录。
        Assert.assertTrue(ctx.queryService.queryRecentToolInvocations("user-other", "file_tool", 100).isEmpty());

        var recentRuns = ctx.queryService.queryRecentSessionRuns("session-query-001", 10);
        Assert.assertEquals(2, recentRuns.size());
        Assert.assertEquals("req-query-002", recentRuns.get(0).getRequestId());
        Assert.assertEquals(1, recentRuns.get(0).getArtifactSummaries().size());
        Assert.assertEquals("report-2.md", recentRuns.get(0).getArtifactSummaries().get(0).getFileName());

        var orderedRuns = ctx.queryService.querySessionRuns("session-query-001");
        Assert.assertEquals(2, orderedRuns.size());
        Assert.assertEquals("req-query-001", orderedRuns.get(0).getRequestId());
        Assert.assertEquals("req-query-002", orderedRuns.get(1).getRequestId());

        var sessionView = ctx.queryService.querySession("session-query-001");
        Assert.assertNotNull(sessionView);
        Assert.assertEquals("seed:req-query-002", sessionView.getLatestQueryText());
        Assert.assertEquals(Integer.valueOf(2), sessionView.getRunCount());

        var recentSessions = ctx.queryService.queryRecentSessions(20);
        Assert.assertEquals(1, recentSessions.size());
        Assert.assertEquals("session-query-001", recentSessions.get(0).getSessionId());
    }

    @Test
    public void shouldPageSessionRunsAndClampPageSize() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        seedRun(ctx, "req-page-001", "session-page-001", "user-page-001", "file_tool", 1, "report-1.md");
        seedRun(ctx, "req-page-002", "session-page-001", "user-page-001", "file_tool", 2, "report-2.md");

        var firstPage = ctx.queryService.querySessionRuns("session-page-001", -10, 1_000);
        Assert.assertEquals(2, firstPage.size());
        Assert.assertEquals("req-page-001", firstPage.get(0).getRequestId());

        var secondPage = ctx.queryService.querySessionRuns("session-page-001", 1, 1);
        Assert.assertEquals(1, secondPage.size());
        Assert.assertEquals("req-page-002", secondPage.get(0).getRequestId());
    }

    @Test
    public void shouldKeepFailedRetiredToolExplainableWithObservation() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        LocalDateTime now = LocalDateTime.now();
        Long runId = ctx.recorder.createRun(DialogueRunStartRecord.builder()
                .runUid("req-query-failed-001")
                .requestId("req-query-failed-001")
                .sessionId("session-query-failed-001")
                .entryAgent(ExecutionLedgerConstants.ENTRY_AGENT_REACT)
                .queryText("seed:req-query-failed-001")
                .startedAt(now)
                .build());

        Long toolInvocationId = ctx.recorder.createToolInvocations(ToolInvocationBatchStartRecord.builder()
                .runId(runId)
                .requestId("req-query-failed-001")
                .llmInvocationId(901L)
                .agentName("react")
                .stepNo(1)
                .items(List.of(ToolInvocationBatchStartRecord.Item.builder()
                        .toolCallId("tool-call-failed-001")
                        .dispatchIndex(1)
                        .toolName("file_tool")
                        .toolProvider(ExecutionLedgerConstants.TOOL_PROVIDER_LOCAL)
                        .inputJson("{\"dispatch\":1}")
                        .startedAt(now.plusSeconds(1))
                        .build()))
                .build())
                .get("tool-call-failed-001");
        ctx.recorder.finishToolInvocation(ToolInvocationFinishRecord.builder()
                .toolInvocationId(toolInvocationId)
                .runId(runId)
                .requestId("req-query-failed-001")
                .sessionId("session-query-failed-001")
                .toolCallId("tool-call-failed-001")
                .toolName("file_tool")
                .status(ExecutionLedgerConstants.STATUS_FAILED)
                .modelContentJson(ModelContent.text("上游报告文件生成超时").toJson())
                .errorMsg("timeout")
                .structuredOutput(FileToolOutput.builder()
                        .command("upload")
                        .fileRefs(List.of())
                        .build())
                .finishedAt(now.plusSeconds(2))
                .build());

        ExecutionRunDetail detail = ctx.queryService.queryRunDetail("req-query-failed-001");
        ToolInvocationView toolInvocation = detail.getToolInvocations().get(0);
        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_FAILED), toolInvocation.getStatus());
        Assert.assertEquals("timeout", toolInvocation.getErrorMsg());
        Assert.assertEquals("上游报告文件生成超时", toolInvocation.resolveModelContentText());
        Assert.assertNull(toolInvocation.getStructuredOutput());
    }

    @Test
    public void shouldBuildConversationHistoryWithSummaryFallback() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        seedRun(ctx, "req-history-001", "session-history-001", "user-history-001", "file_tool", 1, "report-1.md");
        seedRun(ctx, "req-history-002", "session-history-001", "user-history-001", "read_tool", 2, "report-2.md");

        ConversationHistoryDetail detail = ctx.replayService.queryConversationHistory("session-history-001");

        Assert.assertNotNull(detail);
        Assert.assertEquals("session-history-001", detail.getSessionId());
        Assert.assertEquals(2, detail.getRuns().size());
        Assert.assertEquals("req-history-001", detail.getRuns().get(0).getRequestId());
        Assert.assertEquals("req-history-002", detail.getRuns().get(1).getRequestId());
        Assert.assertFalse(detail.getRuns().get(0).getReplayFrames().isEmpty());
        Assert.assertFalse(detail.getRuns().get(1).getReplayFrames().isEmpty());
    }

    @Test
    public void shouldBatchLedgerFactsAndRichOutputsForConversationHistory() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        seedRun(ctx, "req-batch-history-001", "session-batch-history-001", "user-batch-001", "deep_search", 1, "report-1.md");
        seedRun(ctx, "req-batch-history-002", "session-batch-history-001", "user-batch-001", "file_tool", 2, "report-2.md");
        seedRun(ctx, "req-batch-history-003", "session-batch-history-001", "user-batch-001", "read_tool", 3, "report-3.md");
        int queryRunByRequestIdBefore = ctx.store.queryRunByRequestIdCount;
        int queryLlmByRunIdBefore = ctx.store.queryLlmByRunIdCount;
        int queryToolByRunIdBefore = ctx.store.queryToolByRunIdCount;
        int queryArtifactsByRunIdBefore = ctx.store.queryArtifactsByRunIdCount;
        int readToolOutputByInvocationIdBefore = ctx.store.readToolOutputByInvocationIdCount;

        ConversationHistoryDetail detail = ctx.replayService.queryConversationHistory("session-batch-history-001");

        Assert.assertEquals(3, detail.getRuns().size());
        Assert.assertEquals(queryRunByRequestIdBefore, ctx.store.queryRunByRequestIdCount);
        Assert.assertEquals(queryLlmByRunIdBefore, ctx.store.queryLlmByRunIdCount);
        Assert.assertEquals(1, ctx.store.queryLlmByRunIdsCount);
        Assert.assertEquals(queryToolByRunIdBefore, ctx.store.queryToolByRunIdCount);
        Assert.assertEquals(1, ctx.store.queryToolByRunIdsCount);
        Assert.assertEquals(queryArtifactsByRunIdBefore, ctx.store.queryArtifactsByRunIdCount);
        Assert.assertEquals(1, ctx.store.queryArtifactsByRunIdsCount);
        Assert.assertEquals(readToolOutputByInvocationIdBefore, ctx.store.readToolOutputByInvocationIdCount);
        Assert.assertEquals(1, ctx.store.readToolOutputByInvocationIdsCount);
    }

    @Test
    public void shouldLoadOnlyRowFactsForConversationProjection() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        seedRun(ctx, "req-row-facts-001", "session-row-facts-001", "user-row-facts-001", "file_tool", 1, "report-1.md");
        seedRun(ctx, "req-row-facts-002", "session-row-facts-001", "user-row-facts-001", "file_tool", 2, "report-2.md");
        List<DialogueRunView> runs = ctx.queryService.querySessionRuns("session-row-facts-001");

        int llmByRunIdBefore = ctx.store.queryLlmByRunIdCount;
        int llmByRunIdsBefore = ctx.store.queryLlmByRunIdsCount;
        int toolByRunIdBefore = ctx.store.queryToolByRunIdCount;
        int toolByRunIdsBefore = ctx.store.queryToolByRunIdsCount;
        int artifactsByRunIdBefore = ctx.store.queryArtifactsByRunIdCount;
        int artifactsByRunIdsBefore = ctx.store.queryArtifactsByRunIdsCount;
        int compactionBefore = ctx.store.queryCompactionByRequestIdsCount;
        int memoryBefore = ctx.store.queryMemoryForkByRequestIdsCount;
        int conversationBefore = ctx.store.queryConversationBySessionIdsCount;

        List<ExecutionRunDetail> details = ctx.queryService.queryRunFactsForRows(runs);

        Assert.assertEquals(2, details.size());
        Assert.assertEquals(1, details.get(0).getToolInvocations().size());
        Assert.assertEquals(1, details.get(0).getArtifacts().size());
        Assert.assertEquals(llmByRunIdBefore, ctx.store.queryLlmByRunIdCount);
        Assert.assertEquals(llmByRunIdsBefore + 1, ctx.store.queryLlmByRunIdsCount);
        Assert.assertEquals(toolByRunIdBefore, ctx.store.queryToolByRunIdCount);
        Assert.assertEquals(toolByRunIdsBefore + 1, ctx.store.queryToolByRunIdsCount);
        Assert.assertEquals(artifactsByRunIdBefore, ctx.store.queryArtifactsByRunIdCount);
        Assert.assertEquals(artifactsByRunIdsBefore, ctx.store.queryArtifactsByRunIdsCount);
        Assert.assertEquals(compactionBefore, ctx.store.queryCompactionByRequestIdsCount);
        Assert.assertEquals(memoryBefore, ctx.store.queryMemoryForkByRequestIdsCount);
        Assert.assertEquals(conversationBefore, ctx.store.queryConversationBySessionIdsCount);
    }

    @Test
    public void batchRowReplaysMatchPerRunReplay() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        seedRun(ctx, "req-row-replay-001", "session-row-replay-001", "user-row-replay-001", "file_tool", 1, "report-1.md");
        seedRun(ctx, "req-row-replay-002", "session-row-replay-001", "user-row-replay-001", "file_tool", 2, "report-2.md");
        List<DialogueRunView> runs = ctx.queryService.querySessionRuns("session-row-replay-001");

        Map<String, ConversationRunReplay> batch =
                ctx.replayService.queryRunReplaysForRows(runs);

        for (DialogueRunView run : runs) {
            ConversationRunReplay single = ctx.replayService.queryRunReplay(run.getRequestId());
            Assert.assertNotNull(batch.get(run.getRequestId()));
            Assert.assertEquals(
                    ConversationRowMapper.mapRun(
                            run.getRequestId(), run, single.getTimelineItems()),
                    ConversationRowMapper.mapRun(
                            run.getRequestId(),
                            run,
                            batch.get(run.getRequestId()).getTimelineItems())
            );
        }
    }

    @Test
    public void shouldRestoreLatestContextUsageFromLlmLedger() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        LocalDateTime now = LocalDateTime.now();
        Long runId = ctx.recorder.createRun(DialogueRunStartRecord.builder()
                .runUid("req-context-history-001")
                .requestId("req-context-history-001")
                .sessionId("session-context-history-001")
                .entryAgent(ExecutionLedgerConstants.ENTRY_AGENT_REACT)
                .queryText("恢复上下文")
                .startedAt(now)
                .build());
        Long invocationId = ctx.recorder.createLlmInvocation(LlmInvocationStartRecord.builder()
                .runId(runId)
                .requestId("req-context-history-001")
                .invocationSeq(1)
                .agentName("react")
                .callKind("askTool")
                .streaming(false)
                .modelName("test-model")
                .estTotalTokens(12800)
                .estSystemTokens(1200)
                .estMessageTokens(9000)
                .estToolTokens(2600)
                .startedAt(now)
                .build());
        ctx.recorder.finishLlmInvocation(LlmInvocationFinishRecord.builder()
                .llmInvocationId(invocationId)
                .requestId("req-context-history-001")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .promptTokens(13100)
                .completionTokens(700)
                .totalTokens(13800)
                .finishedAt(now.plusSeconds(1))
                .build());

        ConversationHistoryDetail detail = ctx.replayService.queryConversationHistory("session-context-history-001");

        Assert.assertNotNull(detail.getRuns().get(0).getContextUsage());
        Assert.assertEquals(1200, detail.getRuns().get(0).getContextUsage().getSys());
        Assert.assertEquals(2600, detail.getRuns().get(0).getContextUsage().getTools());
        Assert.assertEquals(9000, detail.getRuns().get(0).getContextUsage().getHistory());
        Assert.assertEquals(13800, detail.getRuns().get(0).getContextUsage().getUsed());
        Assert.assertEquals("measured", detail.getRuns().get(0).getContextUsage().getSource());
    }

    @Test
    public void shouldExposeAllLlmUsageAndPromptShapeFacts() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx =
                ExecutionLedgerFixtureFactory.newLedgerTestContext();
        LocalDateTime now = LocalDateTime.now();
        Long runId = ctx.recorder.createRun(DialogueRunStartRecord.builder()
                .runUid("req-llm-facts-001")
                .requestId("req-llm-facts-001")
                .sessionId("session-llm-facts-001")
                .entryAgent(ExecutionLedgerConstants.ENTRY_AGENT_REACT)
                .queryText("导出 LLM 事实")
                .startedAt(now)
                .build());

        Long valuedId = ctx.recorder.createLlmInvocation(LlmInvocationStartRecord.builder()
                .runId(runId)
                .requestId("req-llm-facts-001")
                .invocationSeq(1)
                .agentName("react")
                .callKind("askTool")
                .streaming(true)
                .modelName("test-model")
                .systemFingerprint("sha256:system")
                .estTotalTokens(110)
                .estSystemTokens(20)
                .estMessageTokens(70)
                .estToolTokens(20)
                .messageCount(4)
                .toolCount(2)
                .cacheStatus("OK")
                .cacheRiskFlags("none")
                .startedAt(now)
                .build());
        ctx.recorder.finishLlmInvocation(LlmInvocationFinishRecord.builder()
                .llmInvocationId(valuedId)
                .requestId("req-llm-facts-001")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .promptTokens(100)
                .completionTokens(20)
                .totalTokens(120)
                .cachedPromptTokens(0)
                .promptTextTokens(90)
                .promptAudioTokens(1)
                .promptImageTokens(9)
                .completionTextTokens(15)
                .completionAudioTokens(2)
                .reasoningTokens(3)
                .cacheStatus("OK")
                .cacheRiskFlags("none")
                .finishedAt(now.plusSeconds(1))
                .build());

        Long missingId = ctx.recorder.createLlmInvocation(LlmInvocationStartRecord.builder()
                .runId(runId)
                .requestId("req-llm-facts-001")
                .invocationSeq(2)
                .agentName("react")
                .callKind("askTool")
                .streaming(false)
                .modelName("test-model")
                .startedAt(now.plusSeconds(2))
                .build());
        ctx.recorder.finishLlmInvocation(LlmInvocationFinishRecord.builder()
                .llmInvocationId(missingId)
                .requestId("req-llm-facts-001")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .promptTokens(50)
                .completionTokens(10)
                .totalTokens(60)
                .finishedAt(now.plusSeconds(3))
                .build());

        Long mixedId = ctx.recorder.createLlmInvocation(LlmInvocationStartRecord.builder()
                .runId(runId)
                .requestId("req-llm-facts-001")
                .invocationSeq(3)
                .agentName("react")
                .callKind("askTool")
                .streaming(false)
                .modelName("test-model")
                .estTotalTokens(500)
                .messageCount(0)
                .toolCount(0)
                .cacheStatus("UNKNOWN")
                .startedAt(now.plusSeconds(4))
                .build());
        ctx.recorder.finishLlmInvocation(LlmInvocationFinishRecord.builder()
                .llmInvocationId(mixedId)
                .requestId("req-llm-facts-001")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .promptTokens(200)
                .completionTokens(30)
                .totalTokens(230)
                .reasoningTokens(30)
                .cacheStatus("UNKNOWN")
                .finishedAt(now.plusSeconds(5))
                .build());

        List<LlmInvocationView> views =
                ctx.queryService.queryRunDetail("req-llm-facts-001").getLlmInvocations();
        LlmInvocationView valued = views.get(0);
        LlmInvocationView missing = views.get(1);
        LlmInvocationView mixed = views.get(2);

        Assert.assertEquals(Integer.valueOf(0), valued.getCachedPromptTokens());
        Assert.assertEquals(Integer.valueOf(90), valued.getPromptTextTokens());
        Assert.assertEquals(Integer.valueOf(1), valued.getPromptAudioTokens());
        Assert.assertEquals(Integer.valueOf(9), valued.getPromptImageTokens());
        Assert.assertEquals(Integer.valueOf(15), valued.getCompletionTextTokens());
        Assert.assertEquals(Integer.valueOf(2), valued.getCompletionAudioTokens());
        Assert.assertEquals(Integer.valueOf(3), valued.getReasoningTokens());
        Assert.assertEquals("sha256:system", valued.getSystemFingerprint());
        Assert.assertEquals(Integer.valueOf(110), valued.getEstTotalTokens());
        Assert.assertEquals(Integer.valueOf(20), valued.getEstSystemTokens());
        Assert.assertEquals(Integer.valueOf(70), valued.getEstMessageTokens());
        Assert.assertEquals(Integer.valueOf(20), valued.getEstToolTokens());
        Assert.assertEquals(Integer.valueOf(4), valued.getMessageCount());
        Assert.assertEquals(Integer.valueOf(2), valued.getToolCount());
        Assert.assertEquals("OK", valued.getCacheStatus());
        Assert.assertEquals("none", valued.getCacheRiskFlags());

        Assert.assertNull(missing.getCachedPromptTokens());
        Assert.assertNull(missing.getSystemFingerprint());
        Assert.assertNull(missing.getEstTotalTokens());
        Assert.assertNull(missing.getMessageCount());
        Assert.assertNull(missing.getCacheStatus());

        Assert.assertNull(mixed.getCachedPromptTokens());
        Assert.assertEquals(Integer.valueOf(500), mixed.getEstTotalTokens());
        Assert.assertEquals(Integer.valueOf(0), mixed.getMessageCount());
        Assert.assertEquals(Integer.valueOf(0), mixed.getToolCount());
        Assert.assertEquals("UNKNOWN", mixed.getCacheStatus());
        Assert.assertEquals(Integer.valueOf(30), mixed.getReasoningTokens());
    }

    @Test
    public void shouldNormalizeRecentSessionLimitToTwentyAndKeepLatestOrder() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        for (int index = 1; index <= 25; index += 1) {
            seedRun(
                    ctx,
                    String.format("req-session-limit-%03d", index),
                    String.format("session-limit-%03d", index),
                    String.format("user-limit-%03d", index),
                    "file_tool",
                    index,
                    "report-limit-" + index + ".md"
            );
        }

        var recentSessions = ctx.queryService.queryRecentSessions(0);

        Assert.assertEquals(20, recentSessions.size());
        Assert.assertEquals("session-limit-025", recentSessions.get(0).getSessionId());
        Assert.assertEquals("session-limit-006", recentSessions.get(19).getSessionId());
        Assert.assertEquals("seed:req-session-limit-025", recentSessions.get(0).getLatestQueryText());
        Assert.assertEquals(Integer.valueOf(1), recentSessions.get(0).getRunCount());
    }

    @Test
    public void shouldFilterSessionQueriesByUserIdOwnership() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        seedRun(ctx, "req-user-001", "session-user-001", "user-001", "file_tool", 1, "user-001.md");
        seedRun(ctx, "req-user-002", "session-user-002", "user-002", "file_tool", 2, "user-002.md");

        Assert.assertNotNull(ctx.queryService.querySession("user-001", "session-user-001"));
        Assert.assertNull(ctx.queryService.querySession("user-002", "session-user-001"));

        List<?> userOneSessions = ctx.queryService.queryRecentSessions("user-001", 20);
        List<?> userTwoSessions = ctx.queryService.queryRecentSessions("user-002", 20);

        Assert.assertEquals(1, userOneSessions.size());
        Assert.assertEquals(1, userTwoSessions.size());
        Assert.assertEquals("session-user-001", ctx.queryService.queryRecentSessions("user-001", 20).get(0).getSessionId());
        Assert.assertEquals("session-user-002", ctx.queryService.queryRecentSessions("user-002", 20).get(0).getSessionId());
        Assert.assertTrue(ctx.queryService.queryRecentSessions("user-003", 20).isEmpty());
    }

    @Test
    public void shouldPageRecentSessionsAcrossEqualAndNullActivityValues() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        LocalDateTime sharedActivity = LocalDateTime.of(2026, 6, 1, 10, 0, 0);
        for (int index = 1; index <= 13; index += 1) {
            String sessionId = String.format("session-page-%03d", index);
            seedRun(
                    ctx,
                    String.format("req-page-%03d", index),
                    sessionId,
                    "user-page",
                    "file_tool",
                    index,
                    "page-" + index + ".md"
            );
            var session = ctx.store.sessions.values().stream()
                    .filter(item -> sessionId.equals(item.getSessionId()))
                    .findFirst()
                    .orElseThrow();
            session.setLastActiveAt(index <= 7 ? sharedActivity : null);
            if (index == 6) {
                session.setDeleted(1);
            }
        }
        seedRun(
                ctx,
                "req-page-outsider",
                "session-page-outsider",
                "user-other",
                "file_tool",
                14,
                "outsider.md"
        );

        List<String> sessionIds = new java.util.ArrayList<>();
        ConversationSessionCursor cursor = null;
        boolean hasMore;
        do {
            var page = ctx.queryService.queryRecentSessions("user-page", cursor, 3);
            sessionIds.addAll(page.getSessions().stream()
                    .map(session -> session.getSessionId())
                    .toList());
            hasMore = page.isHasMore();
            cursor = hasMore ? ConversationSessionCursor.decode(page.getNextCursor()) : null;
            if (hasMore) {
                Assert.assertNotNull(page.getNextCursor());
            } else {
                Assert.assertNull(page.getNextCursor());
            }
        } while (hasMore);

        List<String> expected = new java.util.ArrayList<>();
        for (int index = 7; index >= 1; index -= 1) {
            if (index != 6) {
                expected.add(String.format("session-page-%03d", index));
            }
        }
        for (int index = 13; index >= 8; index -= 1) {
            expected.add(String.format("session-page-%03d", index));
        }
        Assert.assertEquals(expected, sessionIds);
    }

    @Test
    public void shouldSearchRecentSessionsByTitleAndQueryAcrossAllPages() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        seedRun(ctx, "req-search-001", "session-search-001", "user-search", "file_tool", 1, "old-1.md");
        seedRun(ctx, "req-search-002", "session-search-002", "user-search", "file_tool", 2, "old-2.md");
        seedRun(ctx, "req-search-other", "session-search-other", "user-other", "file_tool", 3, "other.md");

        var oldSession = sessionInStore(ctx, "session-search-001");
        oldSession.setTitle("这是 121 验收测试 v3");
        var querySession = sessionInStore(ctx, "session-search-002");
        querySession.setTitle("普通会话");
        querySession.setLatestQueryText("AGENT 树测试");

        List<String> titleMatches = ctx.queryService.searchRecentSessions("user-search", "121", 10)
                .stream()
                .map(session -> session.getSessionId())
                .toList();
        List<String> queryMatches = ctx.queryService.searchRecentSessions("user-search", "agent", 10)
                .stream()
                .map(session -> session.getSessionId())
                .toList();

        Assert.assertEquals(List.of("session-search-001"), titleMatches);
        Assert.assertEquals(List.of("session-search-002"), queryMatches);
        Assert.assertTrue(ctx.queryService.searchRecentSessions("user-other", "121", 10).isEmpty());
    }

    @Test
    public void shouldTreatLikeWildcardsAsLiteralsWhenSearchingSessions() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        seedRun(ctx, "req-search-like-001", "session-search-like-001", "user-search", "file_tool", 1, "like-1.md");
        seedRun(ctx, "req-search-like-002", "session-search-like-002", "user-search", "file_tool", 2, "like-2.md");
        seedRun(ctx, "req-search-like-003", "session-search-like-003", "user-search", "file_tool", 3, "like-3.md");

        sessionInStore(ctx, "session-search-like-001").setTitle("折扣 100% 完成");
        sessionInStore(ctx, "session-search-like-002").setTitle("a_b 测试");
        sessionInStore(ctx, "session-search-like-003").setTitle("感叹!用户");

        Assert.assertEquals(List.of("session-search-like-001"),
                ctx.queryService.searchRecentSessions("user-search", "%", 10).stream()
                        .map(session -> session.getSessionId()).toList());
        Assert.assertEquals(List.of("session-search-like-002"),
                ctx.queryService.searchRecentSessions("user-search", "_", 10).stream()
                        .map(session -> session.getSessionId()).toList());
        Assert.assertEquals(List.of("session-search-like-003"),
                ctx.queryService.searchRecentSessions("user-search", "!", 10).stream()
                        .map(session -> session.getSessionId()).toList());
    }

    @Test
    public void shouldQueryVisibleInputAndOutputArtifactsBySessionWithoutLoadingReplayFacts() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        seedRun(ctx, "req-files-001", "session-files-001", "user-files-001", "file_tool", 1, "report-1.md");
        seedRun(ctx, "req-files-002", "session-files-001", "user-files-001", "file_tool", 2, "report-2.md");

        Long firstRunId = ctx.store.runs.values().stream()
                .filter(run -> "session-files-001".equals(run.getSessionId()))
                .findFirst()
                .orElseThrow()
                .getId();
        ctx.recorder.recordArtifacts(List.of(
                ArtifactRecordCommand.builder()
                        .runId(firstRunId)
                        .requestId("req-files-001")
                        .artifactRole(ExecutionLedgerConstants.ARTIFACT_ROLE_INPUT)
                        .visibility(ExecutionLedgerConstants.VISIBILITY_VISIBLE)
                        .sourceType(ExecutionLedgerConstants.SOURCE_TYPE_USER_UPLOAD)
                        .fileName("input.csv")
                        .storageKey("workspace/input.csv")
                        .downloadUrl("https://files.test/download/input.csv")
                        .previewUrl("https://files.test/preview/input.csv")
                        .metadataJson("{\"relativePath\":\"uploads/input.csv\"}")
                        .build(),
                ArtifactRecordCommand.builder()
                        .runId(firstRunId)
                        .requestId("req-files-001")
                        .artifactRole(ExecutionLedgerConstants.ARTIFACT_ROLE_OUTPUT)
                        .visibility(ExecutionLedgerConstants.VISIBILITY_INTERNAL)
                        .sourceType(ExecutionLedgerConstants.SOURCE_TYPE_TOOL_OUTPUT)
                        .fileName("internal.md")
                        .storageKey("workspace/internal.md")
                        .build(),
                ArtifactRecordCommand.builder()
                        .runId(firstRunId)
                        .requestId("req-files-001")
                        .artifactRole(ExecutionLedgerConstants.ARTIFACT_ROLE_OUTPUT)
                        .visibility(ExecutionLedgerConstants.VISIBILITY_VISIBLE)
                        .sourceType(ExecutionLedgerConstants.SOURCE_TYPE_TOOL_OUTPUT)
                        .fileName("deleted.md")
                        .storageKey("workspace/deleted.md")
                        .build()
        ));
        ctx.store.artifacts.values().stream()
                .filter(artifact -> "deleted.md".equals(artifact.getFileName()))
                .findFirst()
                .orElseThrow()
                .setDeleted(1);

        List<ArtifactView> artifacts = ctx.queryService.querySessionArtifacts("session-files-001");

        Assert.assertEquals(3, artifacts.size());
        Assert.assertEquals("report-1.md", artifacts.get(0).getFileName());
        Assert.assertEquals("report-2.md", artifacts.get(1).getFileName());
        Assert.assertEquals("input.csv", artifacts.get(2).getFileName());
        Assert.assertEquals(1, ctx.store.queryArtifactsBySessionIdCount);
        Assert.assertEquals(0, ctx.store.queryLlmByRunIdsCount);
        Assert.assertEquals(0, ctx.store.queryToolByRunIdsCount);
        Assert.assertEquals(0, ctx.store.readToolOutputByInvocationIdsCount);
    }

    @Test
    public void shouldDedupeSessionArtifactsByRelativePathKeepingLatest() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        seedRun(ctx, "req-dedupe-001", "session-dedupe-001", "user-dedupe-001", "workspace_write", 1, "seed.md");
        Long runId = ctx.store.runs.values().stream()
                .filter(run -> "session-dedupe-001".equals(run.getSessionId()))
                .findFirst().orElseThrow().getId();
        // 同一文件 write 后 edit 各登记一条：relativePath 相同、预览票不同。
        ctx.recorder.recordArtifacts(List.of(
                ArtifactRecordCommand.builder()
                        .runId(runId).requestId("req-dedupe-001")
                        .artifactRole(ExecutionLedgerConstants.ARTIFACT_ROLE_OUTPUT)
                        .visibility(ExecutionLedgerConstants.VISIBILITY_VISIBLE)
                        .sourceType(ExecutionLedgerConstants.SOURCE_TYPE_TOOL_OUTPUT)
                        .toolCallId("call-write")
                        .sourceName("workspace_write").fileName("report.md")
                        .storageKey("workspace/report.md")
                        .previewUrl("/content?path=workspace/report.md&ticket=old")
                        .downloadUrl("/content?path=workspace/report.md&ticket=old")
                        .fileSize(10L)
                        .metadataJson("{\"relativePath\":\"workspace/report.md\"}")
                        .build(),
                ArtifactRecordCommand.builder()
                        .runId(runId).requestId("req-dedupe-001")
                        .artifactRole(ExecutionLedgerConstants.ARTIFACT_ROLE_OUTPUT)
                        .visibility(ExecutionLedgerConstants.VISIBILITY_VISIBLE)
                        .sourceType(ExecutionLedgerConstants.SOURCE_TYPE_TOOL_OUTPUT)
                        .toolCallId("call-edit")
                        .sourceName("workspace_edit").fileName("report.md")
                        .storageKey("workspace/report.md")
                        .previewUrl("/content?path=workspace/report.md&ticket=new")
                        .downloadUrl("/content?path=workspace/report.md&ticket=new")
                        .fileSize(20L)
                        .metadataJson("{\"relativePath\":\"workspace/report.md\"}")
                        .build()));

        List<ArtifactView> reports = ctx.queryService.querySessionArtifacts("session-dedupe-001")
                .stream().filter(a -> "report.md".equals(a.getFileName())).toList();

        Assert.assertEquals(1, reports.size());
        Assert.assertTrue(reports.get(0).getPreviewUrl().contains("ticket=new"));
        Assert.assertEquals(Long.valueOf(20L), reports.get(0).getFileSize());
    }

    @Test
    public void shouldExposeVisibleSubagentArtifactsThroughParentSessionLineage() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        SubagentLedgerFixture fixture = seedSubagentArtifact(ctx, true);
        ctx.store.sessions.values().removeIf(session -> fixture.childSessionId.equals(session.getSessionId()));

        ctx.recorder.recordArtifacts(List.of(
                ArtifactRecordCommand.builder()
                        .runId(fixture.childRunId)
                        .requestId(fixture.childRequestId)
                        .toolInvocationId(fixture.childToolInvocationId)
                        .toolCallId("call-child-internal")
                        .artifactRole(ExecutionLedgerConstants.ARTIFACT_ROLE_OUTPUT)
                        .visibility(ExecutionLedgerConstants.VISIBILITY_INTERNAL)
                        .sourceType(ExecutionLedgerConstants.SOURCE_TYPE_TOOL_OUTPUT)
                        .fileName("internal.md")
                        .storageKey("workspace/internal.md")
                        .build()
        ));

        List<ArtifactView> artifacts = ctx.queryService.querySessionArtifacts(fixture.parentSessionId);

        Assert.assertEquals(1, artifacts.size());
        Assert.assertTrue(artifacts.get(0).getMetadataJson().contains("async-html/agent-report.html"));
        Assert.assertEquals("agent-report.html", artifacts.get(0).getFileName());
    }

    @Test
    public void shouldExposeChildSessionArtifactsWhenToolCallLineageIsUnavailable() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        SubagentLedgerFixture fixture = seedSubagentArtifact(ctx, true);
        ctx.store.toolInvocations.get(fixture.childToolInvocationId).setParentToolCallId(null);

        List<ArtifactView> artifacts = ctx.queryService.querySessionArtifacts(fixture.parentSessionId);

        Assert.assertEquals(1, artifacts.size());
        Assert.assertEquals("agent-report.html", artifacts.get(0).getFileName());
    }

    @Test
    public void shouldFoldCrossRunSubagentArtifactToParentInvocationForSingleAndBatchReplay() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        SubagentLedgerFixture fixture = seedSubagentArtifact(ctx, true);

        ExecutionRunDetail single = ctx.queryService.queryRunDetail(fixture.parentRequestId);
        Assert.assertEquals(1, single.getArtifacts().size());
        Assert.assertEquals(fixture.parentRunId, single.getArtifacts().get(0).getRunId());
        Assert.assertEquals(fixture.parentRequestId, single.getArtifacts().get(0).getRequestId());
        Assert.assertEquals(fixture.parentToolInvocationId, single.getArtifacts().get(0).getToolInvocationId());

        var parentRun = ctx.queryService.querySessionRuns(fixture.parentSessionId, 0, 20).get(0);
        ExecutionRunDetail batch = ctx.queryService.queryRunDetails(List.of(parentRun)).get(0);
        Assert.assertEquals(1, batch.getArtifacts().size());
        Assert.assertEquals(fixture.parentRunId, batch.getArtifacts().get(0).getRunId());
        Assert.assertEquals(fixture.parentToolInvocationId, batch.getArtifacts().get(0).getToolInvocationId());
    }

    @Test
    public void shouldNotDuplicateSameRunSubagentArtifactDuringFold() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        SubagentLedgerFixture fixture = seedSubagentArtifact(ctx, false);

        ExecutionRunDetail detail = ctx.queryService.queryRunDetail(fixture.parentRequestId);

        Assert.assertEquals(1, detail.getArtifacts().size());
        Assert.assertEquals(1, detail.getToolInvocations().stream()
                .filter(tool -> fixture.childToolInvocationId.equals(tool.getId()))
                .findFirst()
                .orElseThrow()
                .getArtifactCount()
                .intValue());
    }

    private SubagentLedgerFixture seedSubagentArtifact(
            ExecutionLedgerFixtureFactory.LedgerTestContext ctx,
            boolean separateRun
    ) {
        LocalDateTime now = LocalDateTime.now();
        String parentSessionId = "session-subagent-lineage";
        String parentRequestId = "req-subagent-lineage";
        Long parentRunId = ctx.recorder.createRun(DialogueRunStartRecord.builder()
                .runUid(parentRequestId)
                .requestId(parentRequestId)
                .sessionId(parentSessionId)
                .userId("user-lineage")
                .entryAgent(ExecutionLedgerConstants.ENTRY_AGENT_REACT)
                .queryText("生成子 Agent 文件")
                .startedAt(now)
                .build());
        Long parentToolInvocationId = ctx.recorder.createToolInvocations(ToolInvocationBatchStartRecord.builder()
                .runId(parentRunId)
                .requestId(parentRequestId)
                .llmInvocationId(9001L)
                .agentName("react")
                .stepNo(1)
                .items(List.of(ToolInvocationBatchStartRecord.Item.builder()
                        .toolCallId("call-parent")
                        .dispatchIndex(1)
                        .toolName("Agent")
                        .toolProvider(ExecutionLedgerConstants.TOOL_PROVIDER_LOCAL)
                        .inputJson("{}")
                        .startedAt(now)
                        .build()))
                .build())
                .get("call-parent");

        String childSessionId = "sub_agent-lineage";
        String childRequestId = "sub:agent-lineage:request";
        Long childRunId = separateRun
                ? ctx.recorder.createRun(DialogueRunStartRecord.builder()
                .runUid(childRequestId)
                .requestId(childRequestId)
                .sessionId(childSessionId)
                .userId("user-lineage")
                .entryAgent(ExecutionLedgerConstants.ENTRY_AGENT_SUBAGENT)
                .queryText("子 Agent 生成文件")
                .startedAt(now.plusSeconds(1))
                .build())
                : parentRunId;
        if (separateRun) {
            ctx.store.sessions.values().stream()
                    .filter(session -> childSessionId.equals(session.getSessionId()))
                    .findFirst()
                    .orElseThrow()
                    .setParentSessionId(parentSessionId);
        }

        Long childToolInvocationId = ctx.recorder.createToolInvocations(ToolInvocationBatchStartRecord.builder()
                .runId(childRunId)
                .requestId(separateRun ? childRequestId : parentRequestId)
                .llmInvocationId(9002L)
                .agentName("subagent:research")
                .stepNo(1)
                .items(List.of(ToolInvocationBatchStartRecord.Item.builder()
                        .toolCallId("call-child")
                        .parentToolCallId("call-parent")
                        .subAgentId("agent-lineage")
                        .subAgentType("research")
                        .dispatchIndex(1)
                        .toolName("workspace_write")
                        .toolProvider(ExecutionLedgerConstants.TOOL_PROVIDER_LOCAL)
                        .inputJson("{}")
                        .startedAt(now.plusSeconds(2))
                        .build()))
                .build())
                .get("call-child");

        ctx.recorder.recordArtifacts(List.of(
                ArtifactRecordCommand.builder()
                        .runId(childRunId)
                        .requestId(separateRun ? childRequestId : parentRequestId)
                        .toolInvocationId(childToolInvocationId)
                        .toolCallId("call-child")
                        .artifactRole(ExecutionLedgerConstants.ARTIFACT_ROLE_OUTPUT)
                        .visibility(ExecutionLedgerConstants.VISIBILITY_VISIBLE)
                        .sourceType(ExecutionLedgerConstants.SOURCE_TYPE_TOOL_OUTPUT)
                        .sourceName("workspace_write")
                        .fileName("agent-report.html")
                        .storageKey("workspace/agent-report.html")
                        .downloadUrl("https://files.test/agent-report.html")
                        .previewUrl("https://files.test/agent-report.html")
                        .metadataJson("{\"relativePath\":\"async-html/agent-report.html\"}")
                        .build()
        ));
        return new SubagentLedgerFixture(
                parentSessionId,
                parentRequestId,
                childSessionId,
                childRequestId,
                parentRunId,
                childRunId,
                parentToolInvocationId,
                childToolInvocationId
        );
    }

    private static final class SubagentLedgerFixture {
        private final String parentSessionId;
        private final String parentRequestId;
        private final String childSessionId;
        private final String childRequestId;
        private final Long parentRunId;
        private final Long childRunId;
        private final Long parentToolInvocationId;
        private final Long childToolInvocationId;

        private SubagentLedgerFixture(String parentSessionId,
                                      String parentRequestId,
                                      String childSessionId,
                                      String childRequestId,
                                      Long parentRunId,
                                      Long childRunId,
                                      Long parentToolInvocationId,
                                      Long childToolInvocationId) {
            this.parentSessionId = parentSessionId;
            this.parentRequestId = parentRequestId;
            this.childSessionId = childSessionId;
            this.childRequestId = childRequestId;
            this.parentRunId = parentRunId;
            this.childRunId = childRunId;
            this.parentToolInvocationId = parentToolInvocationId;
            this.childToolInvocationId = childToolInvocationId;
        }
    }

    /**
     * 越权回归：同一份 requestId/sessionId，非 owner 通过带 userId 的读契约必须拿不到数据。
     */
    @Test
    public void scopedReadsRejectForeignUser() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        seedRun(ctx, "req-sec-001", "session-sec-001", "user-a", "file_tool", 1, "a.md");

        Assert.assertNotNull(ctx.queryService.queryRunDetail("user-a", "req-sec-001"));
        Assert.assertNull("外部用户不得读取他人 run 详情",
                ctx.queryService.queryRunDetail("user-b", "req-sec-001"));
        Assert.assertNotNull(ctx.queryService.queryRunSummary("user-a", "req-sec-001"));
        Assert.assertNull("外部用户不得读取他人 run 摘要",
                ctx.queryService.queryRunSummary("user-b", "req-sec-001"));
        Assert.assertEquals(1, ctx.queryService.querySessionArtifacts("user-a", "session-sec-001").size());
        Assert.assertTrue("外部用户不得读取他人会话产物",
                ctx.queryService.querySessionArtifacts("user-b", "session-sec-001").isEmpty());
        Assert.assertNotNull(ctx.queryService.querySessionHistorySummary("user-a", "session-sec-001"));
        Assert.assertNull("外部用户不得读取他人会话摘要",
                ctx.queryService.querySessionHistorySummary("user-b", "session-sec-001"));
        Assert.assertFalse(ctx.queryService.querySessionTree("user-a", "session-sec-001", 10).isEmpty());
        Assert.assertTrue("外部用户不得读取他人会话树",
                ctx.queryService.querySessionTree("user-b", "session-sec-001", 10).isEmpty());
        Assert.assertEquals(1, ctx.queryService.queryRecentSessionRuns("user-a", "session-sec-001", 10).size());
        Assert.assertTrue("外部用户不得读取他人最近 run",
                ctx.queryService.queryRecentSessionRuns("user-b", "session-sec-001", 10).isEmpty());
    }

    /**
     * keyset cursor 未签名：换一个会话使用同一 cursor 必须被拒绝，不能静默跳页。
     */
    @Test(expected = IllegalArgumentException.class)
    public void cursorBoundToSessionIsEnforced() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        seedRun(ctx, "req-cursor-001", "session-cursor-a", "user-a", "file_tool", 1, "a.md");
        seedRun(ctx, "req-cursor-002", "session-cursor-b", "user-a", "file_tool", 1, "b.md");

        DialogueRunView first = ctx.queryService.querySessionRuns("session-cursor-a", 0, 10).get(0);
        RunCursor cursor = RunCursor.from(first);

        ctx.queryService.querySessionRuns("session-cursor-b", cursor, 10);
    }

    private void seedRun(ExecutionLedgerFixtureFactory.LedgerTestContext ctx,
                         String requestId,
                         String sessionId,
                         String userId,
                         String toolName,
                         int dispatchIndex,
                         String fileName) {
        LocalDateTime now = LocalDateTime.now().plusSeconds(dispatchIndex);
        Long runId = ctx.recorder.createRun(DialogueRunStartRecord.builder()
                .runUid(requestId)
                .requestId(requestId)
                .sessionId(sessionId)
                .userId(userId)
                .entryAgent(ExecutionLedgerConstants.ENTRY_AGENT_REACT)
                .queryText("seed:" + requestId)
                .startedAt(now)
                .build());

        Map<String, Long> toolIds = ctx.recorder.createToolInvocations(ToolInvocationBatchStartRecord.builder()
                .runId(runId)
                .requestId(requestId)
                .llmInvocationId(100L + dispatchIndex)
                .agentName("react")
                .stepNo(dispatchIndex)
                .items(List.of(ToolInvocationBatchStartRecord.Item.builder()
                        .toolCallId("tool-call-" + dispatchIndex)
                        .dispatchIndex(dispatchIndex)
                        .toolName(toolName)
                        .toolProvider(ExecutionLedgerConstants.TOOL_PROVIDER_LOCAL)
                        .inputJson("{\"dispatch\":" + dispatchIndex + "}")
                        .startedAt(now.plusSeconds(1))
                        .build()))
                .build());
        Long toolInvocationId = toolIds.get("tool-call-" + dispatchIndex);
        ctx.recorder.finishToolInvocation(ToolInvocationFinishRecord.builder()
                .toolInvocationId(toolInvocationId)
                .runId(runId)
                .requestId(requestId)
                .sessionId(sessionId)
                .toolCallId("tool-call-" + dispatchIndex)
                .toolName(toolName)
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .modelContentJson(ModelContent.text("done").toJson())
                .structuredOutput(FileToolOutput.builder()
                        .command("upload")
                        .primaryFileName(fileName)
                        .fileRefs(List.of(ToolFileRef.builder()
                                .fileName(fileName)
                                .ossUrl("oss://" + fileName)
                                .downloadUrl("oss://" + fileName)
                                .previewUrl("oss://" + fileName)
                                .build()))
                        .build())
                .finishedAt(now.plusSeconds(2))
                .build());
        ctx.recorder.recordArtifacts(List.of(ArtifactRecordCommand.builder()
                .runId(runId)
                .requestId(requestId)
                .toolInvocationId(toolInvocationId)
                .toolCallId("tool-call-" + dispatchIndex)
                .artifactRole(ExecutionLedgerConstants.ARTIFACT_ROLE_OUTPUT)
                .visibility(ExecutionLedgerConstants.VISIBILITY_VISIBLE)
                .sourceType(ExecutionLedgerConstants.SOURCE_TYPE_TOOL_OUTPUT)
                .sourceName(toolName)
                .fileName(fileName)
                .storageKey("oss://" + fileName)
                .downloadUrl("oss://" + fileName)
                .previewUrl("oss://" + fileName)
                .build()));
        ctx.recorder.finishRun(DialogueRunFinishRecord.builder()
                .runId(runId)
                .requestId(requestId)
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .finalSummaryText("summary:" + requestId)
                .finishedAt(now.plusSeconds(3))
                .build());
    }

    private DialogueSession sessionInStore(ExecutionLedgerFixtureFactory.LedgerTestContext ctx,
                                           String sessionId) {
        return ctx.store.sessions.values().stream()
                .filter(session -> sessionId.equals(session.getSessionId()))
                .findFirst()
                .orElseThrow();
    }
}
