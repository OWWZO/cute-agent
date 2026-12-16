package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.application.agent.conversation.ConversationSnapshot;
import org.wwz.ai.application.agent.conversation.SessionProjectionService;
import org.wwz.ai.application.agent.stream.AgentSessionEventBus;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunStartRecord;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.LlmInvocationFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.LlmInvocationStartRecord;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationBatchStartRecord;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationFinishRecord;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 主 run 有完整轨迹、随后插入后台结果 run 时，冷/热会话投影都必须保留主轮最终答复和工具轨迹，
 * 不能因为新 run 到来把主轮替换成空“工作中”。
 */
public class AgentRunIdentitySessionProjectionRegressionTest {

    @Test
    public void mainRunTrajectorySurvivesBackgroundResultRunInColdAndLiveProjection() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx =
                ExecutionLedgerFixtureFactory.newLedgerTestContext();
        String sessionId = "session-run-identity-projection";
        String mainRequestId = "req-main-projection";
        String backgroundRequestId = "req-background-projection";
        LocalDateTime now = LocalDateTime.now().withNano(0);

        Long mainRunId = ctx.recorder.createRun(DialogueRunStartRecord.builder()
                .runUid(mainRequestId)
                .requestId(mainRequestId)
                .turnId(mainRequestId)
                .sessionId(sessionId)
                .userId("user-test")
                .entryAgent(ExecutionLedgerConstants.ENTRY_AGENT_REACT)
                .triggerSource(ExecutionLedgerConstants.TRIGGER_SOURCE_USER)
                .queryText("主 Agent 派发任务")
                .startedAt(now)
                .build());
        Assert.assertNotNull(mainRunId);

        Long llmInvocationId = ctx.recorder.createLlmInvocation(LlmInvocationStartRecord.builder()
                .runId(mainRunId)
                .requestId(mainRequestId)
                .invocationSeq(1)
                .agentName("react")
                .stepNo(1)
                .callKind(ExecutionLedgerConstants.CALL_KIND_ASK_TOOL)
                .streaming(false)
                .modelName("test-model")
                .startedAt(now.plusSeconds(1))
                .build());
        Assert.assertNotNull(llmInvocationId);
        Map<String, Long> toolIds = ctx.recorder.createToolInvocations(
                ToolInvocationBatchStartRecord.builder()
                        .runId(mainRunId)
                        .requestId(mainRequestId)
                        .llmInvocationId(llmInvocationId)
                        .agentName("react")
                        .stepNo(1)
                        .items(List.of(ToolInvocationBatchStartRecord.Item.builder()
                                .toolCallId("main-tool-call")
                                .dispatchIndex(1)
                                .toolName("bash")
                                .toolProvider(ExecutionLedgerConstants.TOOL_PROVIDER_LOCAL)
                                .inputJson("{\"command\":\"echo main\"}")
                                .startedAt(now.plusSeconds(2))
                                .build()))
                        .build());
        Long toolInvocationId = toolIds.get("main-tool-call");
        Assert.assertNotNull(toolInvocationId);
        ctx.recorder.finishToolInvocation(ToolInvocationFinishRecord.builder()
                .toolInvocationId(toolInvocationId)
                .runId(mainRunId)
                .requestId(mainRequestId)
                .sessionId(sessionId)
                .toolCallId("main-tool-call")
                .toolName("bash")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .modelContentJson(ModelContent.text("main tool done").toJson())
                .finishedAt(now.plusSeconds(3))
                .build());
        ctx.recorder.finishLlmInvocation(LlmInvocationFinishRecord.builder()
                .llmInvocationId(llmInvocationId)
                .requestId(mainRequestId)
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .responseText("main llm done")
                .toolCallCount(1)
                .finishedAt(now.plusSeconds(3))
                .build());
        ctx.recorder.finishRun(DialogueRunFinishRecord.builder()
                .runId(mainRunId)
                .requestId(mainRequestId)
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .finalSummaryText("主轮最终答复")
                .finishedAt(now.plusSeconds(4))
                .build());

        SessionProjectionService liveService = new SessionProjectionService(
                ctx.queryService,
                ctx.replayService,
                Mockito.mock(AgentSessionEventBus.class));
        liveService.ensureLive(sessionId);
        assertMainTurnVisible(liveService.querySnapshot(sessionId, 8), mainRequestId);

        Long backgroundRunId = ctx.recorder.createRun(DialogueRunStartRecord.builder()
                .runUid(backgroundRequestId)
                .requestId(backgroundRequestId)
                .turnId(backgroundRequestId)
                .sessionId(sessionId)
                .userId("user-test")
                .entryAgent(ExecutionLedgerConstants.ENTRY_AGENT_REACT)
                .triggerSource(ExecutionLedgerConstants.TRIGGER_SOURCE_BACKGROUND_TASK)
                .turnOrigin("backgroundResult")
                .queryText(ExecutionLedgerConstants.BACKGROUND_WAKE_DISPLAY_QUERY)
                .startedAt(now.plusSeconds(5))
                .build());
        Assert.assertNotNull(backgroundRunId);
        ctx.recorder.finishRun(DialogueRunFinishRecord.builder()
                .runId(backgroundRunId)
                .requestId(backgroundRequestId)
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .finalSummaryText("后台结果答复")
                .finishedAt(now.plusSeconds(6))
                .build());

        liveService.resync(sessionId);
        ConversationSnapshot live = liveService.querySnapshot(sessionId, 8);
        assertMainTurnVisible(live, mainRequestId);
        Assert.assertTrue("后台结果轮必须作为独立轮次展示",
                hasHeader(live.getRows(), backgroundRequestId));

        SessionProjectionService coldService = new SessionProjectionService(
                ctx.queryService,
                ctx.replayService,
                Mockito.mock(AgentSessionEventBus.class));
        ConversationSnapshot cold = coldService.querySnapshot(sessionId, 8);
        assertMainTurnVisible(cold, mainRequestId);
        Assert.assertTrue("冷回放也必须保留后台结果轮",
                hasHeader(cold.getRows(), backgroundRequestId));
    }

    private static void assertMainTurnVisible(ConversationSnapshot snapshot, String mainRequestId) {
        Assert.assertNotNull(snapshot);
        List<ConversationRow> rows = snapshot.getRows();
        Assert.assertTrue("主轮最终答复不能丢失",
                rows.stream().anyMatch(row -> row.getKind() == ConversationRowKind.ASSISTANT_TEXT
                        && String.valueOf(row.getPayload().get("text")).contains("主轮最终答复")));
        Assert.assertTrue("主轮工具卡不能丢失",
                rows.stream().anyMatch(row -> row.getKind() == ConversationRowKind.TOOL_CALL
                        && mainRequestId.equals(row.getRunId())));
        ConversationRow header = rows.stream()
                .filter(row -> row.getKind() == ConversationRowKind.TURN_HEADER)
                .filter(row -> ((List<?>) row.getPayload().get("runIds")).contains(mainRequestId))
                .findFirst()
                .orElse(null);
        Assert.assertNotNull("主轮轮次头必须存在", header);
        Assert.assertEquals("主轮不能停在运行中",
                ConversationRowStatus.COMPLETED.wireValue(), header.getPayload().get("state"));
    }

    private static boolean hasHeader(List<ConversationRow> rows, String requestId) {
        return rows.stream()
                .filter(row -> row.getKind() == ConversationRowKind.TURN_HEADER)
                .anyMatch(row -> ((List<?>) row.getPayload().get("runIds")).contains(requestId));
    }
}
