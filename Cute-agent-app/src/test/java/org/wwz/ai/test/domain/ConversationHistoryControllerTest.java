package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.domain.agent.ledger.model.ArtifactRecordCommand;
import org.wwz.ai.domain.agent.ledger.model.DialogueSessionUpsertRecord;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunStartRecord;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationBatchStartRecord;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.FileToolOutput;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.ToolFileRef;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.ToolStructuredOutput;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineItemView;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.trigger.http.agent.AgentConversationHistoryController;
import org.wwz.ai.trigger.http.agent.vo.ArtifactReferenceRespVO;
import org.wwz.ai.trigger.http.agent.vo.ConversationHistoryPageRespVO;
import org.wwz.ai.trigger.http.agent.vo.ConversationRunReplayRespVO;
import org.wwz.ai.trigger.http.agent.vo.ConversationSessionRespVO;
import org.wwz.ai.trigger.http.agent.vo.ConversationSessionPageRespVO;
import org.wwz.ai.trigger.http.agent.vo.ConversationSessionStatusRespVO;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.application.agent.authorization.SessionOwnershipDeniedException;
import org.wwz.ai.application.agent.conversation.SessionTitleApplicationService;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerQueryService;
import org.wwz.ai.trigger.http.agent.vo.RenameSessionReqVO;
import org.wwz.ai.trigger.http.agent.vo.RenameSessionRespVO;
import org.wwz.ai.types.agent.user.UserRequestContext;
import org.wwz.ai.types.enums.ResponseCode;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 会话历史接口回归测试。
 */
public class ConversationHistoryControllerTest {

    @Before
    public void bindUser() {
        UserRequestContext.bind("user-test");
    }

    @After
    public void clearUser() {
        UserRequestContext.clear();
    }

    @Test
    public void shouldReturnSessionSummaryPageWithoutReplayFrames() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        seedRun(ctx, "req-history-001", "session-history-001", "file_tool",
                "先分析项目风险", LocalDateTime.of(2026, 5, 2, 10, 0, 0),
                ExecutionLedgerConstants.STATUS_SUCCESS, "summary:req-history-001", "report-1.md");
        seedRun(ctx, "req-history-002", "session-history-001", "read_tool",
                "继续补充方案", LocalDateTime.of(2026, 5, 2, 10, 5, 0),
                ExecutionLedgerConstants.STATUS_FAILED, "summary:req-history-002", null);

        AgentConversationHistoryController controller = new AgentConversationHistoryController();
        ReflectionTestUtils.setField(controller, "executionLedgerQueryService", ctx.queryService);
        ReflectionTestUtils.setField(controller, "conversationHistoryReplayService", ctx.replayService);
        ReflectionTestUtils.setField(controller, "conversationSessionAuthorizationService",
                Mockito.mock(ConversationSessionAuthorizationService.class));

        int artifactQueriesBefore = ctx.store.queryArtifactsByRunIdsCount;
        int toolQueriesBefore = ctx.store.queryToolByRunIdsCount;
        int llmQueriesBefore = ctx.store.queryLlmByRunIdsCount;
        int richOutputQueriesBefore = ctx.store.readToolOutputByInvocationIdsCount;
        Response<ConversationHistoryPageRespVO> response = controller.detail("session-history-001", 20, null);

        Assert.assertEquals(ResponseCode.SUCCESS.getCode(), response.getCode());
        Assert.assertNotNull(response.getData());
        ConversationHistoryPageRespVO detail = response.getData();
        Assert.assertEquals("session-history-001", detail.getSessionId());
        Assert.assertEquals("FAILED", detail.getStatus());
        Assert.assertEquals(Integer.valueOf(2), detail.getRunCount());
        Assert.assertEquals(Integer.valueOf(1), detail.getFinishedRunCount());
        Assert.assertEquals(Integer.valueOf(1), detail.getFailedRunCount());
        Assert.assertEquals(2, detail.getRuns().size());
        Assert.assertEquals("先分析项目风险", detail.getRuns().get(0).getQueryPreview());
        Assert.assertEquals("summary:req-history-002", detail.getRuns().get(1).getFinalSummaryPreview());
        Assert.assertTrue(detail.getRuns().get(0).getHasReplay());
        Assert.assertFalse(detail.isHasMore());
        Assert.assertEquals(artifactQueriesBefore, ctx.store.queryArtifactsByRunIdsCount);
        Assert.assertEquals(toolQueriesBefore, ctx.store.queryToolByRunIdsCount);
        Assert.assertEquals(llmQueriesBefore, ctx.store.queryLlmByRunIdsCount);
        Assert.assertEquals(richOutputQueriesBefore, ctx.store.readToolOutputByInvocationIdsCount);
    }

    @Test
    public void shouldReturnFullFinalSummaryWithPreviewOnSessionHistoryPage() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        String fullSummary = "中秋最好的团圆是回家（约".repeat(25) + "全文末尾";
        seedRun(ctx, "req-full-summary-001", "session-full-summary-001", "read_tool",
                "读取完整终答", LocalDateTime.of(2026, 5, 2, 10, 0, 0),
                ExecutionLedgerConstants.STATUS_SUCCESS, fullSummary, null);

        AgentConversationHistoryController controller = new AgentConversationHistoryController();
        ReflectionTestUtils.setField(controller, "executionLedgerQueryService", ctx.queryService);
        ReflectionTestUtils.setField(controller, "conversationHistoryReplayService", ctx.replayService);
        ReflectionTestUtils.setField(controller, "conversationSessionAuthorizationService",
                Mockito.mock(ConversationSessionAuthorizationService.class));

        Response<ConversationHistoryPageRespVO> response = controller.detail(
                "session-full-summary-001", 20, null);

        Assert.assertEquals(ResponseCode.SUCCESS.getCode(), response.getCode());
        Assert.assertNotNull(response.getData());
        String preview = response.getData().getRuns().get(0).getFinalSummaryPreview();
        Assert.assertTrue(preview.length() < fullSummary.length());
        Assert.assertEquals(fullSummary, response.getData().getRuns().get(0).getFinalSummaryText());
    }

    @Test
    public void shouldReturnVisibleInputAndOutputFilesAcrossSessionRuns() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        seedRun(ctx, "req-files-001", "session-files-001", "file_tool",
                "第一轮生成文件", LocalDateTime.of(2026, 5, 2, 10, 0, 0),
                ExecutionLedgerConstants.STATUS_SUCCESS, "summary:req-files-001", "report-1.md");
        seedRun(ctx, "req-files-002", "session-files-001", "file_tool",
                "第二轮生成文件", LocalDateTime.of(2026, 5, 2, 10, 5, 0),
                ExecutionLedgerConstants.STATUS_SUCCESS, "summary:req-files-002", "report-2.md");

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
                        .downloadUrl("https://file.example.com/download/input.csv")
                        .previewUrl("https://file.example.com/preview/input.csv")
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
                .filter(artifact -> "report-1.md".equals(artifact.getFileName()))
                .findFirst()
                .orElseThrow()
                .setMetadataJson("{\"relativePath\":\"reports/report-1.md\"}");
        ctx.store.artifacts.values().stream()
                .filter(artifact -> "deleted.md".equals(artifact.getFileName()))
                .findFirst()
                .orElseThrow()
                .setDeleted(1);

        AgentConversationHistoryController controller = new AgentConversationHistoryController();
        ReflectionTestUtils.setField(controller, "executionLedgerQueryService", ctx.queryService);
        ReflectionTestUtils.setField(controller, "conversationHistoryReplayService", ctx.replayService);
        ReflectionTestUtils.setField(controller, "conversationSessionAuthorizationService",
                Mockito.mock(ConversationSessionAuthorizationService.class));

        Response<List<ArtifactReferenceRespVO>> response = controller.files("session-files-001");

        Assert.assertEquals(ResponseCode.SUCCESS.getCode(), response.getCode());
        Assert.assertNotNull(response.getData());
        Assert.assertEquals(3, response.getData().size());
        ArtifactReferenceRespVO report = response.getData().stream()
                .filter(file -> "report-1.md".equals(file.getDisplayName()))
                .findFirst()
                .orElseThrow();
        Assert.assertEquals("reports/report-1.md", report.getRelativePath());
        Assert.assertEquals("oss://report-1.md", report.getResourceKey());
        Assert.assertEquals("https://file.example.com/preview/report-1.md", report.getPreviewUrl());
        Assert.assertEquals("https://file.example.com/download/report-1.md", report.getDownloadUrl());

        ArtifactReferenceRespVO input = response.getData().stream()
                .filter(file -> "input.csv".equals(file.getDisplayName()))
                .findFirst()
                .orElseThrow();
        Assert.assertEquals("uploads/input.csv", input.getRelativePath());
        Assert.assertEquals("workspace/input.csv", input.getResourceKey());
        Assert.assertEquals(1, ctx.store.queryArtifactsBySessionIdCount);
        Assert.assertEquals(0, ctx.store.queryLlmByRunIdsCount);
        Assert.assertEquals(0, ctx.store.queryToolByRunIdsCount);
        Assert.assertEquals(0, ctx.store.readToolOutputByInvocationIdsCount);
    }

    @Test
    public void shouldReplayOneRunOnlyAfterSessionOwnershipLookup() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        seedRun(ctx, "req-replay-001", "session-replay-001", "file_tool",
                "单 run 回放", LocalDateTime.of(2026, 5, 2, 10, 0, 0),
                ExecutionLedgerConstants.STATUS_SUCCESS, "summary:req-replay-001", "report-replay.md");

        AgentConversationHistoryController controller = new AgentConversationHistoryController();
        ReflectionTestUtils.setField(controller, "executionLedgerQueryService", ctx.queryService);
        ReflectionTestUtils.setField(controller, "conversationHistoryReplayService", ctx.replayService);
        ReflectionTestUtils.setField(controller, "conversationSessionAuthorizationService",
                Mockito.mock(ConversationSessionAuthorizationService.class));

        Response<ConversationRunReplayRespVO> response = controller.replay("req-replay-001");

        Assert.assertEquals(ResponseCode.SUCCESS.getCode(), response.getCode());
        Assert.assertNotNull(response.getData());
        List<TimelineItemView> timelineItems = response.getData().getTimelineItems();
        Assert.assertFalse(timelineItems.isEmpty());
        Assert.assertTrue(response.getData().getReplayFrames().isEmpty());
        Map<String, Object> finalEventData = eventData(timelineItems.get(timelineItems.size() - 1));
        Assert.assertEquals("result", finalEventData.get("messageType"));
        Assert.assertEquals("summary:req-replay-001", finalEventData.get("result"));
    }

    @Test
    public void shouldRejectRunReplayBeforeLoadingLedgerFactsWhenOwnershipFails() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        seedRun(ctx, "req-owned-001", "session-owned-001", "file_tool",
                "private run", LocalDateTime.of(2026, 5, 2, 10, 0, 0),
                ExecutionLedgerConstants.STATUS_SUCCESS, "summary:req-owned-001", "private.md");

        // 归属失败现在内聚在读契约里：非 owner 查 run 摘要返回 null。
        ExecutionLedgerQueryService deniedQueryService = Mockito.spy(ctx.queryService);
        Mockito.doReturn(null).when(deniedQueryService).queryRunSummary("user-test", "req-owned-001");
        AgentConversationHistoryController controller = new AgentConversationHistoryController();
        ReflectionTestUtils.setField(controller, "executionLedgerQueryService", deniedQueryService);
        ReflectionTestUtils.setField(controller, "conversationHistoryReplayService", ctx.replayService);

        int llmQueriesBefore = ctx.store.queryLlmByRunIdCount;
        int toolQueriesBefore = ctx.store.queryToolByRunIdCount;
        int artifactQueriesBefore = ctx.store.queryArtifactsByRunIdCount;
        Response<ConversationRunReplayRespVO> response = controller.replay("req-owned-001");

        Assert.assertEquals(ResponseCode.RUN_PENDING.getCode(), response.getCode());
        Assert.assertEquals(llmQueriesBefore, ctx.store.queryLlmByRunIdCount);
        Assert.assertEquals(toolQueriesBefore, ctx.store.queryToolByRunIdCount);
        Assert.assertEquals(artifactQueriesBefore, ctx.store.queryArtifactsByRunIdCount);
    }

    @Test
    public void shouldRejectSessionFilesBeforeLoadingArtifactsWhenOwnershipFails() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        seedRun(ctx, "req-files-owned-001", "session-files-owned-001", "file_tool",
                "private files", LocalDateTime.of(2026, 5, 2, 10, 0, 0),
                ExecutionLedgerConstants.STATUS_SUCCESS, "summary:req-files-owned-001", "private.md");

        ConversationSessionAuthorizationService ownership =
                Mockito.mock(ConversationSessionAuthorizationService.class);
        Mockito.doThrow(new RuntimeException("denied"))
                .when(ownership)
                .ensureExistingSessionAccessible("user-test", "session-files-owned-001");
        AgentConversationHistoryController controller = new AgentConversationHistoryController();
        ReflectionTestUtils.setField(controller, "executionLedgerQueryService", ctx.queryService);
        ReflectionTestUtils.setField(controller, "conversationHistoryReplayService", ctx.replayService);
        ReflectionTestUtils.setField(controller, "conversationSessionAuthorizationService", ownership);

        int artifactQueriesBefore = ctx.store.queryArtifactsBySessionIdCount;
        Response<List<ArtifactReferenceRespVO>> response = controller.files("session-files-owned-001");

        Assert.assertEquals(ResponseCode.UN_ERROR.getCode(), response.getCode());
        Assert.assertEquals(artifactQueriesBefore, ctx.store.queryArtifactsBySessionIdCount);
    }

    @Test
    public void shouldPageHistoryWithKeysetCursorAndRejectCrossSessionCursor() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        seedRun(ctx, "req-cursor-001", "session-cursor-001", "read_tool",
                "cursor first", LocalDateTime.of(2026, 5, 2, 10, 0, 0),
                ExecutionLedgerConstants.STATUS_SUCCESS, "summary:req-cursor-001", null);
        seedRun(ctx, "req-cursor-002", "session-cursor-001", "read_tool",
                "cursor second", LocalDateTime.of(2026, 5, 2, 10, 1, 0),
                ExecutionLedgerConstants.STATUS_WAITING_INPUT, "summary:req-cursor-002", null);
        seedRun(ctx, "req-cursor-other", "session-cursor-other", "read_tool",
                "other session", LocalDateTime.of(2026, 5, 2, 10, 2, 0),
                ExecutionLedgerConstants.STATUS_STOPPED, "summary:req-cursor-other", null);

        AgentConversationHistoryController controller = new AgentConversationHistoryController();
        ReflectionTestUtils.setField(controller, "executionLedgerQueryService", ctx.queryService);
        ReflectionTestUtils.setField(controller, "conversationHistoryReplayService", ctx.replayService);
        ReflectionTestUtils.setField(controller, "conversationSessionAuthorizationService",
                Mockito.mock(ConversationSessionAuthorizationService.class));

        Response<ConversationHistoryPageRespVO> first = controller.detail("session-cursor-001", 1, null);
        Assert.assertEquals(ResponseCode.SUCCESS.getCode(), first.getCode());
        Assert.assertEquals(1, first.getData().getRuns().size());
        Assert.assertTrue(first.getData().isHasMore());
        Assert.assertNotNull(first.getData().getNextCursor());

        Response<ConversationHistoryPageRespVO> second = controller.detail(
                "session-cursor-001", 1, first.getData().getNextCursor());
        Assert.assertEquals(ResponseCode.SUCCESS.getCode(), second.getCode());
        Assert.assertEquals("req-cursor-002", second.getData().getRuns().get(0).getRequestId());
        Assert.assertFalse(second.getData().isHasMore());

        Response<ConversationHistoryPageRespVO> crossSession = controller.detail(
                "session-cursor-other", 1, first.getData().getNextCursor());
        Assert.assertEquals(ResponseCode.UN_ERROR.getCode(), crossSession.getCode());
    }

    @Test
    public void shouldReturnRecentSessionsOrderedByLastActiveAt() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        seedRun(ctx, "req-list-001", "session-list-001", "file_tool",
                "第一个会话", LocalDateTime.of(2026, 5, 2, 9, 0, 0),
                ExecutionLedgerConstants.STATUS_SUCCESS, "summary:req-list-001", "report-list-001.md");
        seedRun(ctx, "req-list-002", "session-list-002", "read_tool",
                "第二个会话", LocalDateTime.of(2026, 5, 2, 9, 30, 0),
                ExecutionLedgerConstants.STATUS_FAILED, "summary:req-list-002", null);

        AgentConversationHistoryController controller = new AgentConversationHistoryController();
        ReflectionTestUtils.setField(controller, "executionLedgerQueryService", ctx.queryService);
        ReflectionTestUtils.setField(controller, "conversationHistoryReplayService", ctx.replayService);
        ReflectionTestUtils.setField(controller, "conversationSessionAuthorizationService",
                Mockito.mock(ConversationSessionAuthorizationService.class));

        Response<ConversationSessionPageRespVO> response = controller.list(1, null, null);

        Assert.assertEquals(ResponseCode.SUCCESS.getCode(), response.getCode());
        Assert.assertNotNull(response.getData());
        Assert.assertEquals(1, response.getData().getSessions().size());
        Assert.assertTrue(response.getData().isHasMore());
        Assert.assertNotNull(response.getData().getNextCursor());
        Assert.assertEquals("session-list-002", response.getData().getSessions().get(0).getSessionId());
        Assert.assertEquals("FAILED", response.getData().getSessions().get(0).getStatus());
        Assert.assertEquals("第二个会话", response.getData().getSessions().get(0).getLatestQueryText());

        Response<ConversationSessionPageRespVO> secondPage = controller.list(
                1,
                response.getData().getNextCursor(),
                null
        );
        Assert.assertEquals(ResponseCode.SUCCESS.getCode(), secondPage.getCode());
        Assert.assertFalse(secondPage.getData().isHasMore());
        Assert.assertEquals("session-list-001", secondPage.getData().getSessions().get(0).getSessionId());
        Assert.assertEquals("SUCCESS", secondPage.getData().getSessions().get(0).getStatus());
    }

    @Test
    public void shouldExposeChannelIdentityOnSessionList() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        ctx.store.bindingOwners.put(12L, "user-test");
        seedChannelSession(ctx, "qq_c2c_openid-abcd", 12L, "req-qq-list-001",
                ExecutionLedgerConstants.STATUS_SUCCESS);

        AgentConversationHistoryController controller = new AgentConversationHistoryController();
        ReflectionTestUtils.setField(controller, "executionLedgerQueryService", ctx.queryService);
        ReflectionTestUtils.setField(controller, "conversationHistoryReplayService", ctx.replayService);
        ReflectionTestUtils.setField(controller, "conversationSessionAuthorizationService",
                Mockito.mock(ConversationSessionAuthorizationService.class));

        Response<ConversationSessionPageRespVO> response = controller.list(null, null, null);

        Assert.assertEquals(ResponseCode.SUCCESS.getCode(), response.getCode());
        Assert.assertEquals(1, response.getData().getSessions().size());
        ConversationSessionRespVO session = response.getData().getSessions().get(0);
        Assert.assertEquals("qq_c2c_openid-abcd", session.getSessionId());
        Assert.assertEquals(Long.valueOf(12L), session.getBindingId());
        Assert.assertEquals("C2C", session.getChannelChatType());
        Assert.assertEquals("访客 a1b2", session.getVisitorLabel());
    }

    @Test
    public void shouldExposeSessionStatusForChannelWatcher() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        ctx.store.bindingOwners.put(12L, "user-test");
        seedChannelSession(ctx, "qq_group_group-lead-member-a", 12L, "req-qq-status-001",
                ExecutionLedgerConstants.STATUS_RUNNING);

        AgentConversationHistoryController controller = new AgentConversationHistoryController();
        ReflectionTestUtils.setField(controller, "executionLedgerQueryService", ctx.queryService);
        ReflectionTestUtils.setField(controller, "conversationHistoryReplayService", ctx.replayService);
        ReflectionTestUtils.setField(controller, "conversationSessionAuthorizationService",
                Mockito.mock(ConversationSessionAuthorizationService.class));

        Response<ConversationSessionStatusRespVO> response =
                controller.status("qq_group_group-lead-member-a");

        Assert.assertEquals(ResponseCode.SUCCESS.getCode(), response.getCode());
        Assert.assertEquals("RUNNING", response.getData().getStatus());
        Assert.assertEquals("req-qq-status-001", response.getData().getLatestRequestId());
        Assert.assertEquals(Long.valueOf(12L), response.getData().getBindingId());
    }

    @Test
    public void shouldRestoreReactSessionModeFromHistoryDetail() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        String fileName = "react-history-report.html";
        seedRun(
                ctx,
                "req-react-structured-001",
                "session-react-structured-001",
                ExecutionLedgerConstants.ENTRY_AGENT_REACT,
                "report_tool",
                "帮我输出网页报告",
                LocalDateTime.of(2026, 5, 2, 11, 0, 0),
                ExecutionLedgerConstants.STATUS_SUCCESS,
                "summary:req-react-structured-001",
                null,
                fileName
        );

        AgentConversationHistoryController controller = new AgentConversationHistoryController();
        ReflectionTestUtils.setField(controller, "executionLedgerQueryService", ctx.queryService);
        ReflectionTestUtils.setField(controller, "conversationHistoryReplayService", ctx.replayService);
        ReflectionTestUtils.setField(controller, "conversationSessionAuthorizationService",
                Mockito.mock(ConversationSessionAuthorizationService.class));

        Response<ConversationHistoryPageRespVO> response = controller.detail("session-react-structured-001", 20, null);

        Assert.assertEquals(ResponseCode.SUCCESS.getCode(), response.getCode());
        Assert.assertNotNull(response.getData());
        Assert.assertEquals("normal", response.getData().getCollaborationMode());
    }

    @Test
    public void shouldRestorePlanSolveHistoryMode() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        String fileName = "plan-solve-history-report.html";
        seedRun(
                ctx,
                "req-plan-solve-001",
                "session-plan-solve-001",
                ExecutionLedgerConstants.ENTRY_AGENT_PLAN_SOLVE,
                "report_tool",
                "帮我做深度研究并输出网页报告",
                LocalDateTime.of(2026, 5, 2, 11, 30, 0),
                ExecutionLedgerConstants.STATUS_SUCCESS,
                "summary:req-plan-solve-001",
                null,
                fileName
        );

        AgentConversationHistoryController controller = new AgentConversationHistoryController();
        ReflectionTestUtils.setField(controller, "executionLedgerQueryService", ctx.queryService);
        ReflectionTestUtils.setField(controller, "conversationHistoryReplayService", ctx.replayService);
        ReflectionTestUtils.setField(controller, "conversationSessionAuthorizationService",
                Mockito.mock(ConversationSessionAuthorizationService.class));

        Response<ConversationHistoryPageRespVO> response = controller.detail("session-plan-solve-001", 20, null);

        Assert.assertEquals(ResponseCode.SUCCESS.getCode(), response.getCode());
        Assert.assertNotNull(response.getData());
        Assert.assertEquals("cluster", response.getData().getCollaborationMode());
    }

    @Test
    public void shouldDefaultRecentSessionPageToTenAndKeepSummaryOutOfListPayload() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        for (int index = 1; index <= 25; index += 1) {
            seedRun(
                    ctx,
                    String.format("req-limit-%03d", index),
                    String.format("session-limit-%03d", index),
                    index % 2 == 0 ? "file_tool" : "read_tool",
                    String.format("最近会话 %03d", index),
                    LocalDateTime.of(2026, 5, 2, 8, 0, 0).plusMinutes(index),
                    index % 3 == 0 ? ExecutionLedgerConstants.STATUS_FAILED : ExecutionLedgerConstants.STATUS_SUCCESS,
                    "summary-body-" + index,
                    index % 2 == 0 ? "report-limit-" + index + ".md" : null
            );
        }

        AgentConversationHistoryController controller = new AgentConversationHistoryController();
        ReflectionTestUtils.setField(controller, "executionLedgerQueryService", ctx.queryService);
        ReflectionTestUtils.setField(controller, "conversationHistoryReplayService", ctx.replayService);
        ReflectionTestUtils.setField(controller, "conversationSessionAuthorizationService",
                Mockito.mock(ConversationSessionAuthorizationService.class));

        Response<ConversationSessionPageRespVO> response = controller.list(null, null, null);

        Assert.assertEquals(ResponseCode.SUCCESS.getCode(), response.getCode());
        Assert.assertNotNull(response.getData());
        Assert.assertEquals(10, response.getData().getSessions().size());
        Assert.assertTrue(response.getData().isHasMore());
        Assert.assertNotNull(response.getData().getNextCursor());
        Assert.assertEquals("session-limit-025", response.getData().getSessions().get(0).getSessionId());
        Assert.assertEquals("最近会话 025", response.getData().getSessions().get(0).getLatestQueryText());
        Assert.assertEquals("session-limit-016", response.getData().getSessions().get(9).getSessionId());
    }

    @Test
    public void shouldSearchRecentSessionsWithQueryParameter() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        seedRun(ctx, "req-query-001", "session-query-001", "read_tool",
                "关键词会话", LocalDateTime.of(2026, 5, 2, 8, 0, 0),
                ExecutionLedgerConstants.STATUS_SUCCESS, "summary-1", null);
        seedRun(ctx, "req-query-002", "session-query-002", "read_tool",
                "其他会话", LocalDateTime.of(2026, 5, 2, 9, 0, 0),
                ExecutionLedgerConstants.STATUS_SUCCESS, "summary-2", null);

        AgentConversationHistoryController controller = new AgentConversationHistoryController();
        ReflectionTestUtils.setField(controller, "executionLedgerQueryService", ctx.queryService);
        ReflectionTestUtils.setField(controller, "conversationHistoryReplayService", ctx.replayService);
        ReflectionTestUtils.setField(controller, "conversationSessionAuthorizationService",
                Mockito.mock(ConversationSessionAuthorizationService.class));

        Response<ConversationSessionPageRespVO> response = controller.list(10, null, "关键词");

        Assert.assertEquals(ResponseCode.SUCCESS.getCode(), response.getCode());
        Assert.assertEquals(1, response.getData().getSessions().size());
        Assert.assertEquals("session-query-001", response.getData().getSessions().get(0).getSessionId());
        Assert.assertFalse(response.getData().isHasMore());
        Assert.assertNull(response.getData().getNextCursor());
    }

    @Test
    public void shouldReturnForbiddenWhenRenameDeniedByOwnership() {
        AgentConversationHistoryController controller = new AgentConversationHistoryController();
        SessionTitleApplicationService titleService = Mockito.mock(SessionTitleApplicationService.class);
        Mockito.when(titleService.rename("user-test", "session-rename", "新标题"))
                .thenThrow(new SessionOwnershipDeniedException("无权访问该会话"));
        ReflectionTestUtils.setField(controller, "sessionTitleApplicationService", titleService);

        Response<RenameSessionRespVO> response = controller.rename(
                "session-rename", RenameSessionReqVO.builder().title("新标题").build());

        Assert.assertEquals(ResponseCode.FORBIDDEN.getCode(), response.getCode());
        Assert.assertEquals("无权访问该会话", response.getInfo());
    }

    @Test
    public void shouldHideInternalRenameFailureDetails() {
        AgentConversationHistoryController controller = new AgentConversationHistoryController();
        SessionTitleApplicationService titleService = Mockito.mock(SessionTitleApplicationService.class);
        Mockito.when(titleService.rename("user-test", "session-rename", "新标题"))
                .thenThrow(new IllegalStateException("database password leaked"));
        ReflectionTestUtils.setField(controller, "sessionTitleApplicationService", titleService);

        Response<RenameSessionRespVO> response = controller.rename(
                "session-rename", RenameSessionReqVO.builder().title("新标题").build());

        Assert.assertEquals(ResponseCode.UN_ERROR.getCode(), response.getCode());
        Assert.assertEquals("操作失败，请稍后重试", response.getInfo());
    }

    @Test
    public void shouldExposeMissingArtifactReasonAndStoppedRunStatus() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        seedRun(ctx, "req-history-stop-001", "session-history-stop-001", "file_tool",
                "停止前先生成文件", LocalDateTime.of(2026, 5, 2, 12, 0, 0),
                ExecutionLedgerConstants.STATUS_STOPPED, "summary:req-history-stop-001", "stopped-report.md");

        AgentConversationHistoryController controller = new AgentConversationHistoryController();
        ReflectionTestUtils.setField(controller, "executionLedgerQueryService", ctx.queryService);
        ReflectionTestUtils.setField(controller, "conversationHistoryReplayService", ctx.replayService);
        ReflectionTestUtils.setField(controller, "conversationSessionAuthorizationService",
                Mockito.mock(ConversationSessionAuthorizationService.class));

        Response<ConversationHistoryPageRespVO> response = controller.detail("session-history-stop-001", 20, null);

        Assert.assertEquals(ResponseCode.SUCCESS.getCode(), response.getCode());
        Assert.assertNotNull(response.getData());
        Assert.assertEquals("STOPPED", response.getData().getStatus());
        Assert.assertEquals("STOPPED", response.getData().getRuns().get(0).getStatus());

        Response<ConversationRunReplayRespVO> replayResponse = controller.replay("req-history-stop-001");
        Assert.assertEquals(ResponseCode.SUCCESS.getCode(), replayResponse.getCode());
        List<TimelineItemView> timelineItems = replayResponse.getData().getTimelineItems();
        Assert.assertFalse(timelineItems.isEmpty());
        Map<String, Object> firstEventData = eventData(timelineItems.get(0));
        Assert.assertTrue(firstEventData.containsKey("artifactRefs"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> artifactRefs = (List<Map<String, Object>>) firstEventData.get("artifactRefs");
        Assert.assertEquals(1, artifactRefs.size());
        Assert.assertEquals(Boolean.FALSE, artifactRefs.get(0).get("missing"));
    }

    @Test
    public void shouldReturnNullDetailWhenSessionMissing() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        AgentConversationHistoryController controller = new AgentConversationHistoryController();
        ReflectionTestUtils.setField(controller, "executionLedgerQueryService", ctx.queryService);
        ReflectionTestUtils.setField(controller, "conversationHistoryReplayService", ctx.replayService);
        ReflectionTestUtils.setField(controller, "conversationSessionAuthorizationService",
                Mockito.mock(ConversationSessionAuthorizationService.class));

        Response<ConversationHistoryPageRespVO> response = controller.detail("session-missing-001", 20, null);

        Assert.assertEquals(ResponseCode.SUCCESS.getCode(), response.getCode());
        Assert.assertNull(response.getData());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> eventData(TimelineItemView item) {
        return (Map<String, Object>) item.getPayload().get("eventData");
    }

    private void seedChannelSession(ExecutionLedgerFixtureFactory.LedgerTestContext ctx,
                                    String sessionId,
                                    Long bindingId,
                                    String requestId,
                                    Integer status) {
        LocalDateTime now = LocalDateTime.of(2026, 5, 2, 13, 0, 0);
        ctx.writeRepository.upsertSession(DialogueSessionUpsertRecord.builder()
                .sessionId(sessionId)
                .userId("ch_" + bindingId + "_a1b2c3d4e5f6a7b8")
                .bindingId(bindingId)
                .title("QQ 会话")
                .status(status)
                .latestRequestId(requestId)
                .latestQueryText("帮我看下今天的日程")
                .runCount(1)
                .finishedRunCount(0)
                .failedRunCount(0)
                .startedAt(now)
                .lastActiveAt(now)
                .build());
    }

    private void seedRun(ExecutionLedgerFixtureFactory.LedgerTestContext ctx,
                         String requestId,
                         String sessionId,
                         String toolName,
                         String queryText,
                         LocalDateTime startedAt,
                         Integer runStatus,
                         String finalSummaryText,
                         String fileName) {
        ToolStructuredOutput structuredOutput = "file_tool".equals(toolName)
                ? FileToolOutput.builder()
                .command("upload")
                .primaryFileName(fileName)
                .fileRefs(fileName == null ? List.of() : List.of(buildFileRef(fileName)))
                .build()
                : null;
        seedRun(
                ctx,
                requestId,
                sessionId,
                ExecutionLedgerConstants.ENTRY_AGENT_REACT,
                toolName,
                queryText,
                startedAt,
                runStatus,
                finalSummaryText,
                structuredOutput,
                fileName
        );
    }

    private void seedRun(ExecutionLedgerFixtureFactory.LedgerTestContext ctx,
                         String requestId,
                         String sessionId,
                         String entryAgent,
                         String toolName,
                         String queryText,
                         LocalDateTime startedAt,
                         Integer runStatus,
                         String finalSummaryText,
                         ToolStructuredOutput structuredOutput,
                         String fileName) {
        Long runId = ctx.recorder.createRun(DialogueRunStartRecord.builder()
                .runUid(requestId)
                .requestId(requestId)
                .sessionId(sessionId)
                .userId("user-test")
                .entryAgent(entryAgent)
                .queryText(queryText)
                .startedAt(startedAt)
                .build());

        Map<String, Long> toolIds = ctx.recorder.createToolInvocations(ToolInvocationBatchStartRecord.builder()
                .runId(runId)
                .requestId(requestId)
                .llmInvocationId(Math.abs((long) requestId.hashCode()))
                .agentName("react")
                .stepNo(1)
                .items(List.of(ToolInvocationBatchStartRecord.Item.builder()
                        .toolCallId(requestId + "-tool-1")
                        .dispatchIndex(1)
                        .toolName(toolName)
                        .toolProvider(ExecutionLedgerConstants.TOOL_PROVIDER_LOCAL)
                        .inputJson("{\"requestId\":\"" + requestId + "\"}")
                        .startedAt(startedAt.plusSeconds(1))
                        .build()))
                .build());
        Long toolInvocationId = toolIds.get(requestId + "-tool-1");
        ctx.recorder.finishToolInvocation(ToolInvocationFinishRecord.builder()
                .toolInvocationId(toolInvocationId)
                .runId(runId)
                .requestId(requestId)
                .sessionId(sessionId)
                .toolCallId(requestId + "-tool-1")
                .toolName(toolName)
                .status(runStatus)
                .modelContentJson(ModelContent.text(
                        runStatus != null && runStatus == ExecutionLedgerConstants.STATUS_SUCCESS ? "done" : "failed"
                ).toJson())
                .errorMsg(runStatus != null && runStatus == ExecutionLedgerConstants.STATUS_SUCCESS ? null : "tool_failed")
                .structuredOutput(structuredOutput)
                .finishedAt(startedAt.plusSeconds(2))
                .build());

        if (fileName != null) {
            ctx.recorder.recordArtifacts(List.of(ArtifactRecordCommand.builder()
                    .runId(runId)
                    .requestId(requestId)
                    .toolInvocationId(toolInvocationId)
                    .toolCallId(requestId + "-tool-1")
                    .artifactRole(ExecutionLedgerConstants.ARTIFACT_ROLE_OUTPUT)
                    .visibility(ExecutionLedgerConstants.VISIBILITY_VISIBLE)
                    .sourceType(ExecutionLedgerConstants.SOURCE_TYPE_TOOL_OUTPUT)
                    .sourceName(toolName)
                    .fileName(fileName)
                    .storageKey("oss://" + fileName)
                    .downloadUrl("https://file.example.com/download/" + fileName)
                    .previewUrl("https://file.example.com/preview/" + fileName)
                    .build()));
        }

        ctx.recorder.finishRun(DialogueRunFinishRecord.builder()
                .runId(runId)
                .requestId(requestId)
                .status(runStatus)
                .finalSummaryText(finalSummaryText)
                .errorMsg(runStatus != null && runStatus == ExecutionLedgerConstants.STATUS_SUCCESS ? null : "run_failed")
                .finishedAt(startedAt.plusSeconds(3))
                .build());
    }

    private ToolFileRef buildFileRef(String fileName) {
        return ToolFileRef.builder()
                .fileName(fileName)
                .ossUrl("oss://" + fileName)
                .downloadUrl("https://file.example.com/download/" + fileName)
                .previewUrl("https://file.example.com/preview/" + fileName)
                .build();
    }

}
