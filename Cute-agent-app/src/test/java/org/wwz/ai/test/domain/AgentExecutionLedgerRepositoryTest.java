package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.entity.ArtifactRecord;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.ledger.model.ArtifactRecordCommand;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunStartRecord;
import org.wwz.ai.domain.agent.ledger.model.DialogueSessionUpsertRecord;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.LlmInvocationFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.LlmInvocationStartRecord;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationBatchStartRecord;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.FileToolOutput;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.ToolFileRef;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.ToolOutputPersistCommand;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineItem;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 执行账本仓储回归测试。
 */
public class AgentExecutionLedgerRepositoryTest {

    @Test
    public void shouldCreateAndFinishLedgerWithDuplicateArtifactsIgnored() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        LocalDateTime now = LocalDateTime.now();

        Long runId = ctx.recorder.createRun(DialogueRunStartRecord.builder()
                .runUid("req-ledger-001")
                .requestId("req-ledger-001")
                .sessionId("session-ledger-001")
                .entryAgent(ExecutionLedgerConstants.ENTRY_AGENT_REACT)
                .queryText("验证完整账本")
                .startedAt(now)
                .build());
        Assert.assertNotNull(runId);

        Long llmInvocationId = ctx.recorder.createLlmInvocation(LlmInvocationStartRecord.builder()
                .runId(runId)
                .requestId("req-ledger-001")
                .invocationSeq(1)
                .agentName("react")
                .stepNo(1)
                .callKind(ExecutionLedgerConstants.CALL_KIND_ASK_TOOL)
                .streaming(false)
                .modelName("test-model")
                .startedAt(now.plusSeconds(1))
                .build());
        Assert.assertNotNull(llmInvocationId);

        ctx.recorder.finishLlmInvocation(LlmInvocationFinishRecord.builder()
                .llmInvocationId(llmInvocationId)
                .requestId("req-ledger-001")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .responseText("准备调用 file_tool")
                .toolCallCount(1)
                .promptTokens(10)
                .completionTokens(20)
                .totalTokens(30)
                .finishReason("tool_calls")
                .finishedAt(now.plusSeconds(2))
                .build());

        Map<String, Long> toolInvocationIds = ctx.recorder.createToolInvocations(ToolInvocationBatchStartRecord.builder()
                .runId(runId)
                .requestId("req-ledger-001")
                .llmInvocationId(llmInvocationId)
                .agentName("react")
                .stepNo(1)
                .items(List.of(ToolInvocationBatchStartRecord.Item.builder()
                        .toolCallId("tool-call-001")
                        .dispatchIndex(1)
                        .toolName("file_tool")
                        .toolProvider(ExecutionLedgerConstants.TOOL_PROVIDER_LOCAL)
                        .inputJson("{\"path\":\"report.md\"}")
                        .startedAt(now.plusSeconds(2))
                        .build()))
                .build());
        Assert.assertEquals(1, toolInvocationIds.size());

        Long toolInvocationId = toolInvocationIds.get("tool-call-001");
        ctx.recorder.finishToolInvocation(ToolInvocationFinishRecord.builder()
                .toolInvocationId(toolInvocationId)
                .runId(runId)
                .requestId("req-ledger-001")
                .sessionId("session-ledger-001")
                .toolCallId("tool-call-001")
                .toolName("file_tool")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .modelContentJson(ModelContent.text("生成 report.md").toJson())
                .structuredOutput(FileToolOutput.builder()
                        .command("upload")
                        .primaryFileName("report.md")
                        .fileRefs(List.of(ToolFileRef.builder()
                                .fileName("report.md")
                                .ossUrl("oss://report.md")
                                .downloadUrl("oss://report.md")
                                .previewUrl("oss://report.md")
                                .build()))
                        .build())
                .finishedAt(now.plusSeconds(3))
                .build());

        ctx.recorder.recordArtifacts(List.of(
                ArtifactRecordCommand.builder()
                        .runId(runId)
                        .requestId("req-ledger-001")
                        .toolInvocationId(toolInvocationId)
                        .toolCallId("tool-call-001")
                        .artifactRole(ExecutionLedgerConstants.ARTIFACT_ROLE_OUTPUT)
                        .visibility(ExecutionLedgerConstants.VISIBILITY_VISIBLE)
                        .sourceType(ExecutionLedgerConstants.SOURCE_TYPE_TOOL_OUTPUT)
                        .sourceName("file_tool")
                        .fileName("report.md")
                        .storageKey("oss://report.md")
                        .downloadUrl("oss://report.md")
                        .previewUrl("oss://report.md")
                        .metadataJson("{\"kind\":\"report\"}")
                        .build(),
                ArtifactRecordCommand.builder()
                        .runId(runId)
                        .requestId("req-ledger-001")
                        .toolInvocationId(toolInvocationId)
                        .toolCallId("tool-call-001")
                        .artifactRole(ExecutionLedgerConstants.ARTIFACT_ROLE_OUTPUT)
                        .visibility(ExecutionLedgerConstants.VISIBILITY_VISIBLE)
                        .sourceType(ExecutionLedgerConstants.SOURCE_TYPE_TOOL_OUTPUT)
                        .sourceName("file_tool")
                        .fileName("report.md")
                        .storageKey("oss://report.md")
                        .downloadUrl("oss://report.md")
                        .previewUrl("oss://report.md")
                        .metadataJson("{\"kind\":\"report\"}")
                        .build()));

        ctx.recorder.finishRun(DialogueRunFinishRecord.builder()
                .runId(runId)
                .requestId("req-ledger-001")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .finalSummaryText("报告生成完成")
                .finishedAt(now.plusSeconds(4))
                .build());

        DialogueRun run = ctx.runDao.queryByRequestId("req-ledger-001");
        Assert.assertEquals(Integer.valueOf(1), run.getLlmCallCount());
        Assert.assertEquals(Integer.valueOf(1), run.getToolCallCount());
        Assert.assertEquals(Integer.valueOf(1), run.getArtifactCount());
        Assert.assertEquals(Integer.valueOf(10), run.getPromptTokensTotal());
        Assert.assertEquals(Integer.valueOf(20), run.getCompletionTokensTotal());
        Assert.assertEquals(Integer.valueOf(30), run.getTotalTokensTotal());
        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_SUCCESS), run.getStatus());

        List<ArtifactRecord> artifacts = ctx.artifactDao.queryByRunId(runId);
        Assert.assertEquals(1, artifacts.size());
        Assert.assertEquals("req-ledger-001", artifacts.get(0).getRequestId());
        Assert.assertEquals(Long.valueOf(toolInvocationId), artifacts.get(0).getToolInvocationId());
        Assert.assertTrue(ctx.toolOutputReader.readByInvocationId("file_tool", toolInvocationId).isEmpty());
    }

    @Test
    public void canonicalTimelineMustKeepOneArtifactPerLedgerArtifactUnderItsTool() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx =
                ExecutionLedgerFixtureFactory.newLedgerTestContext();
        LocalDateTime now = LocalDateTime.now();
        Long runId = ctx.recorder.createRun(DialogueRunStartRecord.builder()
                .runUid("req-ledger-timeline-001")
                .requestId("req-ledger-timeline-001")
                .sessionId("session-ledger-timeline-001")
                .entryAgent(ExecutionLedgerConstants.ENTRY_AGENT_REACT)
                .queryText("验证 canonical timeline")
                .startedAt(now)
                .build());
        Map<String, Long> toolIds = ctx.recorder.createToolInvocations(
                ToolInvocationBatchStartRecord.builder()
                        .runId(runId)
                        .requestId("req-ledger-timeline-001")
                        .sessionId("session-ledger-timeline-001")
                        .items(List.of(ToolInvocationBatchStartRecord.Item.builder()
                                .toolCallId("tool-call-timeline-001")
                                .dispatchIndex(1)
                                .toolName("file_tool")
                                .toolProvider(ExecutionLedgerConstants.TOOL_PROVIDER_LOCAL)
                                .inputJson("{\"path\":\"timeline.md\"}")
                                .startedAt(now)
                                .build()))
                        .build());
        Long toolInvocationId = toolIds.get("tool-call-timeline-001");
        ctx.recorder.finishToolInvocation(ToolInvocationFinishRecord.builder()
                .toolInvocationId(toolInvocationId)
                .runId(runId)
                .requestId("req-ledger-timeline-001")
                .sessionId("session-ledger-timeline-001")
                .toolCallId("tool-call-timeline-001")
                .toolName("file_tool")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .modelContentJson(ModelContent.text("生成 timeline.md").toJson())
                .finishedAt(now.plusSeconds(1))
                .build());
        ctx.recorder.recordArtifacts(List.of(ArtifactRecordCommand.builder()
                .runId(runId)
                .requestId("req-ledger-timeline-001")
                .toolInvocationId(toolInvocationId)
                .toolCallId("tool-call-timeline-001")
                .artifactRole(ExecutionLedgerConstants.ARTIFACT_ROLE_OUTPUT)
                .visibility(ExecutionLedgerConstants.VISIBILITY_VISIBLE)
                .sourceType(ExecutionLedgerConstants.SOURCE_TYPE_TOOL_OUTPUT)
                .sourceName("file_tool")
                .fileName("timeline.md")
                .storageKey("oss://timeline.md")
                .downloadUrl("oss://timeline.md")
                .previewUrl("oss://timeline.md")
                .build()));
        ctx.recorder.finishRun(DialogueRunFinishRecord.builder()
                .runId(runId)
                .requestId("req-ledger-timeline-001")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .finalSummaryText("时间线验证完成")
                .finishedAt(now.plusSeconds(2))
                .build());

        List<ArtifactRecord> artifacts = ctx.artifactDao.queryByRunId(runId);
        List<TimelineItem> timelineItems =
                ctx.timelineItemRepository.queryByRunIds(List.of("req-ledger-timeline-001"));
        List<TimelineItem> artifactItems = timelineItems.stream()
                .filter(item -> "ARTIFACT".equals(item.getKind()))
                .toList();
        Assert.assertEquals(1, artifacts.size());
        Assert.assertEquals(artifacts.size(), artifactItems.size());
        TimelineItem artifactItem = artifactItems.get(0);
        Assert.assertEquals("tool:tool-call-timeline-001", artifactItem.getParentItemId());
        Assert.assertEquals(Long.valueOf(artifacts.get(0).getId()), artifactItem.getArtifactId());
        Assert.assertEquals(Long.valueOf(toolInvocationId), artifactItem.getToolInvocationId());
        Assert.assertEquals(1, timelineItems.stream()
                .filter(item -> "FINAL".equals(item.getPhase()))
                .count());
        Assert.assertTrue(timelineItems.stream()
                .noneMatch(item -> item.getItemId().startsWith("item:")
                        || item.getItemId().matches("artifact:[0-9a-f-]{20,}")));
    }

    @Test
    public void shouldPreserveSessionHeadForEmptyContinuationRun() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        String sessionId = "session-plan-resume-001";
        LocalDateTime now = LocalDateTime.now();

        Long sourceRunId = ctx.recorder.createRun(DialogueRunStartRecord.builder()
                .runUid("req-plan-source-001")
                .requestId("req-plan-source-001")
                .sessionId(sessionId)
                .entryAgent(ExecutionLedgerConstants.ENTRY_AGENT_PLAN_SOLVE)
                .queryText("请先制定一份项目调研计划")
                .startedAt(now)
                .build());
        ctx.recorder.finishRun(DialogueRunFinishRecord.builder()
                .runId(sourceRunId)
                .requestId("req-plan-source-001")
                .status(ExecutionLedgerConstants.STATUS_WAITING_INPUT)
                .finishedAt(now.plusSeconds(1))
                .build());

        Long resumeRunId = ctx.recorder.createRun(DialogueRunStartRecord.builder()
                .runUid("resume-plan-001")
                .requestId("resume-plan-001")
                .sessionId(sessionId)
                .entryAgent(ExecutionLedgerConstants.ENTRY_AGENT_PLAN_SOLVE)
                .queryText("")
                .startedAt(now.plusSeconds(2))
                .build());

        Assert.assertEquals("请先制定一份项目调研计划",
                ctx.sessionDao.queryBySessionId(sessionId).getTitle());
        Assert.assertEquals("请先制定一份项目调研计划",
                ctx.sessionDao.queryBySessionId(sessionId).getLatestQueryText());

        ctx.recorder.finishRun(DialogueRunFinishRecord.builder()
                .runId(resumeRunId)
                .requestId("resume-plan-001")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .finalSummaryText("计划执行完成")
                .finishedAt(now.plusSeconds(3))
                .build());

        Assert.assertEquals("请先制定一份项目调研计划",
                ctx.sessionDao.queryBySessionId(sessionId).getTitle());
        Assert.assertEquals("请先制定一份项目调研计划",
                ctx.sessionDao.queryBySessionId(sessionId).getLatestQueryText());
    }

    @Test
    public void shouldNotLetBackgroundWakeOverwriteSessionHead() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        String sessionId = "session-background-wake-001";
        LocalDateTime now = LocalDateTime.now();

        Long userRunId = ctx.recorder.createRun(DialogueRunStartRecord.builder()
                .runUid("req-background-wake-user")
                .requestId("req-background-wake-user")
                .sessionId(sessionId)
                .entryAgent(ExecutionLedgerConstants.ENTRY_AGENT_PLAN_SOLVE)
                .queryText("请帮我调研上海天气")
                .startedAt(now)
                .build());
        ctx.recorder.finishRun(DialogueRunFinishRecord.builder()
                .runId(userRunId)
                .requestId("req-background-wake-user")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .finishedAt(now.plusSeconds(1))
                .build());

        Long wakeRunId = ctx.recorder.createRun(DialogueRunStartRecord.builder()
                .runUid("req-background-wake-auto")
                .requestId("req-background-wake-auto")
                .sessionId(sessionId)
                .entryAgent(ExecutionLedgerConstants.ENTRY_AGENT_PLAN_SOLVE)
                .triggerSource(ExecutionLedgerConstants.TRIGGER_SOURCE_BACKGROUND_TASK)
                .queryText(ExecutionLedgerConstants.BACKGROUND_WAKE_DISPLAY_QUERY)
                .startedAt(now.plusSeconds(2))
                .build());
        ctx.recorder.finishRun(DialogueRunFinishRecord.builder()
                .runId(wakeRunId)
                .requestId("req-background-wake-auto")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .finishedAt(now.plusSeconds(3))
                .build());

        Assert.assertEquals("请帮我调研上海天气",
                ctx.sessionDao.queryBySessionId(sessionId).getTitle());
        Assert.assertEquals("请帮我调研上海天气",
                ctx.sessionDao.queryBySessionId(sessionId).getLatestQueryText());

        DialogueSession legacy = ctx.sessionDao.queryBySessionId(sessionId);
        ctx.sessionDao.upsertSession(DialogueSessionUpsertRecord.builder()
                .sessionId(sessionId)
                .userId(legacy.getUserId())
                .title(ExecutionLedgerConstants.BACKGROUND_WAKE_DISPLAY_QUERY)
                .status(legacy.getStatus())
                .latestRequestId(legacy.getLatestRequestId())
                .latestQueryText(legacy.getLatestQueryText())
                .latestSummaryText(legacy.getLatestSummaryText())
                .runCount(legacy.getRunCount())
                .finishedRunCount(legacy.getFinishedRunCount())
                .failedRunCount(legacy.getFailedRunCount())
                .startedAt(legacy.getStartedAt())
                .lastActiveAt(legacy.getLastActiveAt())
                .build());

        Assert.assertEquals("请帮我调研上海天气",
                ctx.queryService.querySession(sessionId).getTitle());
    }

    @Test
    public void shouldRecoverLegacyDefaultSessionTitleFromRunQuery() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        String sessionId = "session-legacy-title-001";
        LocalDateTime now = LocalDateTime.now();
        Long runId = ctx.recorder.createRun(DialogueRunStartRecord.builder()
                .runUid("req-legacy-title-001")
                .requestId("req-legacy-title-001")
                .sessionId(sessionId)
                .entryAgent(ExecutionLedgerConstants.ENTRY_AGENT_PLAN_SOLVE)
                .queryText("恢复被旧续跑逻辑覆盖的标题")
                .startedAt(now)
                .build());
        ctx.recorder.finishRun(DialogueRunFinishRecord.builder()
                .runId(runId)
                .requestId("req-legacy-title-001")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .finalSummaryText("完成")
                .finishedAt(now.plusSeconds(1))
                .build());

        var session = ctx.sessionDao.queryBySessionId(sessionId);
        ctx.sessionDao.upsertSession(DialogueSessionUpsertRecord.builder()
                .sessionId(sessionId)
                .userId(session.getUserId())
                .title("新对话")
                .status(session.getStatus())
                .latestRequestId(session.getLatestRequestId())
                .latestQueryText("")
                .latestSummaryText(session.getLatestSummaryText())
                .runCount(session.getRunCount())
                .finishedRunCount(session.getFinishedRunCount())
                .failedRunCount(session.getFailedRunCount())
                .startedAt(session.getStartedAt())
                .lastActiveAt(session.getLastActiveAt())
                .build());

        Assert.assertEquals("恢复被旧续跑逻辑覆盖的标题",
                ctx.queryService.querySession(sessionId).getTitle());
        Assert.assertEquals("恢复被旧续跑逻辑覆盖的标题",
                ctx.queryService.querySession(sessionId).getLatestQueryText());
        Assert.assertEquals("恢复被旧续跑逻辑覆盖的标题",
                ctx.queryService.queryRecentSessions(20).get(0).getTitle());
        Assert.assertEquals("恢复被旧续跑逻辑覆盖的标题",
                ctx.queryService.queryRecentSessions(20).get(0).getLatestQueryText());
    }

    @Test
    public void shouldNotLetLateUpsertOverwriteCustomOrNewerTitle() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        LocalDateTime now = LocalDateTime.now();

        String customSessionId = "session-title-custom-guard";
        ctx.sessionDao.upsertSession(DialogueSessionUpsertRecord.builder()
                .sessionId(customSessionId)
                .userId("user-1")
                .title("首轮问题")
                .titleSource("first_input")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .runCount(1)
                .lastActiveAt(now)
                .build());
        ctx.sessionDao.updateSessionCustomTitle(customSessionId, "我起的名字");
        ctx.sessionDao.upsertSession(DialogueSessionUpsertRecord.builder()
                .sessionId(customSessionId)
                .userId("user-1")
                .title("迟到覆盖")
                .titleSource("custom")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .runCount(1)
                .lastActiveAt(now.minusMinutes(5))
                .build());

        Assert.assertEquals("我起的名字",
                ctx.sessionDao.queryBySessionId(customSessionId).getTitle());

        String generatedSessionId = "session-title-generated-guard";
        ctx.sessionDao.upsertSession(DialogueSessionUpsertRecord.builder()
                .sessionId(generatedSessionId)
                .userId("user-1")
                .title("首轮问题")
                .titleSource("first_input")
                .latestRequestId("req-1")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .runCount(1)
                .lastActiveAt(now)
                .build());
        Assert.assertEquals(1, ctx.sessionDao.updateSessionGeneratedTitle(
                generatedSessionId, "req-1", "AI 标题", now));
        ctx.sessionDao.upsertSession(DialogueSessionUpsertRecord.builder()
                .sessionId(generatedSessionId)
                .userId("user-1")
                .title("迟到的旧标题")
                .titleSource("generated")
                .latestRequestId("req-1")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .runCount(1)
                .lastActiveAt(now.minusMinutes(5))
                .build());

        Assert.assertEquals("AI 标题",
                ctx.sessionDao.queryBySessionId(generatedSessionId).getTitle());
    }

    @Test
    public void shouldKeepInputArtifactWithoutToolInvocationWhenRunFails() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        Long runId = ctx.recorder.createRun(DialogueRunStartRecord.builder()
                .runUid("req-ledger-002")
                .requestId("req-ledger-002")
                .sessionId("session-ledger-002")
                .entryAgent(ExecutionLedgerConstants.ENTRY_AGENT_PLAN_SOLVE)
                .queryText("验证失败账本")
                .startedAt(LocalDateTime.now())
                .build());

        ctx.recorder.recordArtifacts(List.of(ArtifactRecordCommand.builder()
                .runId(runId)
                .requestId("req-ledger-002")
                .artifactRole(ExecutionLedgerConstants.ARTIFACT_ROLE_INPUT)
                .visibility(ExecutionLedgerConstants.VISIBILITY_VISIBLE)
                .sourceType(ExecutionLedgerConstants.SOURCE_TYPE_USER_UPLOAD)
                .sourceName(ExecutionLedgerConstants.SOURCE_TYPE_USER_UPLOAD)
                .fileName("input.xlsx")
                .storageKey("resource://input.xlsx")
                .downloadUrl("resource://input.xlsx")
                .previewUrl("resource://input.xlsx")
                .mimeType("application/vnd.ms-excel")
                .build()));

        ctx.recorder.finishRun(DialogueRunFinishRecord.builder()
                .runId(runId)
                .requestId("req-ledger-002")
                .status(ExecutionLedgerConstants.STATUS_FAILED)
                .errorCode("PLAN_FAILED")
                .errorMsg("planner exception")
                .finishedAt(LocalDateTime.now().plusSeconds(1))
                .build());

        DialogueRun run = ctx.runDao.queryByRequestId("req-ledger-002");
        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_FAILED), run.getStatus());
        Assert.assertEquals("PLAN_FAILED", run.getErrorCode());

        List<ArtifactRecord> artifacts = ctx.artifactDao.queryByRunId(runId);
        Assert.assertEquals(1, artifacts.size());
        Assert.assertEquals("req-ledger-002", artifacts.get(0).getRequestId());
        Assert.assertNull(artifacts.get(0).getToolInvocationId());
        Assert.assertEquals(ExecutionLedgerConstants.ARTIFACT_ROLE_INPUT, artifacts.get(0).getArtifactRole());
    }

    @Test
    public void shouldSkipDirectRetiredToolOutputWithoutLedgerRun() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        ctx.toolOutputWriter.write(ToolOutputPersistCommand.builder()
                .requestId("req-direct-ledger-001")
                .requestSource(ExecutionLedgerConstants.REQUEST_SOURCE_AGENT)
                .toolCallId("tool-call-direct-ledger-001")
                .toolName("report_tool")
                .status(ExecutionLedgerConstants.STATUS_FAILED)
                .errorMsg("direct timeout")
                .structuredOutput(null)
                .build());

        Assert.assertNull(ctx.runDao.queryByRequestId("req-direct-ledger-001"));
        Assert.assertTrue(ctx.toolOutputReader
                .readDirect("req-direct-ledger-001", "tool-call-direct-ledger-001")
                .isEmpty());
    }

    @Test
    public void shouldCountRunAndFinishExactlyOnceAndKeepTerminalStatus() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        String sessionId = "session-count-once-001";
        String requestId = "req-count-once-001";
        LocalDateTime now = LocalDateTime.now();
        Long runId = ctx.recorder.createRun(DialogueRunStartRecord.builder()
                .runUid(requestId)
                .requestId(requestId)
                .sessionId(sessionId)
                .entryAgent(ExecutionLedgerConstants.ENTRY_AGENT_REACT)
                .queryText("验证会话计数只累加一次")
                .startedAt(now)
                .build());

        // 首次 run：run_count 由数据库原子 +1
        var started = ctx.sessionDao.queryBySessionId(sessionId);
        Assert.assertEquals(Integer.valueOf(1), started.getRunCount());
        Assert.assertEquals(Integer.valueOf(0), started.getFinishedRunCount());
        Assert.assertEquals(Integer.valueOf(0), started.getFailedRunCount());

        // 中间态 WAITING_INPUT：既不算完成也不算失败
        ctx.recorder.finishRun(DialogueRunFinishRecord.builder()
                .runId(runId)
                .requestId(requestId)
                .status(ExecutionLedgerConstants.STATUS_WAITING_INPUT)
                .finishedAt(now.plusSeconds(1))
                .build());
        var waiting = ctx.sessionDao.queryBySessionId(sessionId);
        Assert.assertEquals(Integer.valueOf(0), waiting.getFinishedRunCount());
        Assert.assertEquals(Integer.valueOf(0), waiting.getFailedRunCount());

        // 首次进入终态：完成数 +1
        ctx.recorder.finishRun(DialogueRunFinishRecord.builder()
                .runId(runId)
                .requestId(requestId)
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .finalSummaryText("完成")
                .finishedAt(now.plusSeconds(2))
                .build());
        var finished = ctx.sessionDao.queryBySessionId(sessionId);
        Assert.assertEquals(Integer.valueOf(1), finished.getRunCount());
        Assert.assertEquals(Integer.valueOf(1), finished.getFinishedRunCount());
        Assert.assertEquals(Integer.valueOf(0), finished.getFailedRunCount());

        // 陈旧/重复回调：不得重复累加计数，也不得覆盖已成终态的 run 与会话状态
        ctx.recorder.finishRun(DialogueRunFinishRecord.builder()
                .runId(runId)
                .requestId(requestId)
                .status(ExecutionLedgerConstants.STATUS_FAILED)
                .errorMsg("迟到的失败回调")
                .finishedAt(now.plusSeconds(3))
                .build());
        var stale = ctx.sessionDao.queryBySessionId(sessionId);
        Assert.assertEquals(Integer.valueOf(1), stale.getFinishedRunCount());
        Assert.assertEquals(Integer.valueOf(0), stale.getFailedRunCount());
        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_SUCCESS), stale.getStatus());
        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_SUCCESS),
                ctx.runDao.queryByRequestId(requestId).getStatus());
    }
}
