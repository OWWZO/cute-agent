package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.model.ArtifactRecordCommand;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunStartRecord;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.LlmInvocationFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.LlmInvocationStartRecord;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationBatchStartRecord;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationFinishRecord;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 单会话上下文记忆服务测试。
 */
public class SessionContextMemoryServiceTest {

    @Test
    public void shouldQueryToolInvocationsByLlmInvocationIdsInStableOrder() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        Long runId = createRun(ctx, "req-memory-order-001", "session-memory-order-001", LocalDateTime.of(2026, 5, 4, 10, 0));
        Long llmInvocationId1 = createLlmInvocation(ctx, runId, "req-memory-order-001", 1, "第一轮思考", LocalDateTime.of(2026, 5, 4, 10, 1));
        Long llmInvocationId2 = createLlmInvocation(ctx, runId, "req-memory-order-001", 2, "第二轮思考", LocalDateTime.of(2026, 5, 4, 10, 2));

        createToolInvocations(ctx, runId, "req-memory-order-001", "session-memory-order-001", llmInvocationId2,
                List.of(toolSeed("tool-call-3", 2, "file_tool", "{\"k\":3}", "obs-3", List.of())),
                LocalDateTime.of(2026, 5, 4, 10, 3));
        createToolInvocations(ctx, runId, "req-memory-order-001", "session-memory-order-001", llmInvocationId1,
                List.of(
                        toolSeed("tool-call-2", 2, "search_tool", "{\"k\":2}", "obs-2", List.of()),
                        toolSeed("tool-call-1", 1, "search_tool", "{\"k\":1}", "obs-1", List.of())
                ),
                LocalDateTime.of(2026, 5, 4, 10, 4));

        var invocations = ctx.toolDao.queryByLlmInvocationIds(List.of(llmInvocationId2, llmInvocationId1));

        Assert.assertEquals(3, invocations.size());
        Assert.assertEquals(llmInvocationId1, invocations.get(0).getLlmInvocationId());
        Assert.assertEquals(Integer.valueOf(1), invocations.get(0).getDispatchIndex());
        Assert.assertEquals("tool-call-1", invocations.get(0).getToolCallId());
        Assert.assertEquals(llmInvocationId1, invocations.get(1).getLlmInvocationId());
        Assert.assertEquals(Integer.valueOf(2), invocations.get(1).getDispatchIndex());
        Assert.assertEquals("tool-call-2", invocations.get(1).getToolCallId());
        Assert.assertEquals(llmInvocationId2, invocations.get(2).getLlmInvocationId());
        Assert.assertEquals("tool-call-3", invocations.get(2).getToolCallId());
    }

    private Long createRun(ExecutionLedgerFixtureFactory.LedgerTestContext ctx,
                           String requestId,
                           String sessionId,
                           LocalDateTime startedAt) {
        Long runId = ctx.recorder.createRun(DialogueRunStartRecord.builder()
                .runUid(requestId)
                .requestId(requestId)
                .sessionId(sessionId)
                .entryAgent(ExecutionLedgerConstants.ENTRY_AGENT_REACT)
                .queryText("query:" + requestId)
                .startedAt(startedAt)
                .build());
        return runId;
    }

    private Long createLlmInvocation(ExecutionLedgerFixtureFactory.LedgerTestContext ctx,
                                     Long runId,
                                     String requestId,
                                     int invocationSeq,
                                     String responseText,
                                     LocalDateTime startedAt) {
        Long llmInvocationId = ctx.recorder.createLlmInvocation(LlmInvocationStartRecord.builder()
                .runId(runId)
                .requestId(requestId)
                .invocationSeq(invocationSeq)
                .agentName("react")
                .stepNo(invocationSeq)
                .callKind(ExecutionLedgerConstants.CALL_KIND_ASK_TOOL)
                .streaming(false)
                .modelName("test-model")
                .startedAt(startedAt)
                .build());
        ctx.recorder.finishLlmInvocation(LlmInvocationFinishRecord.builder()
                .llmInvocationId(llmInvocationId)
                .requestId(requestId)
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .responseText(responseText)
                .toolCallCount(0)
                .promptTokens(10)
                .completionTokens(20)
                .totalTokens(30)
                .finishReason("stop")
                .finishedAt(startedAt.plusSeconds(1))
                .build());
        return llmInvocationId;
    }

    private void createToolInvocations(ExecutionLedgerFixtureFactory.LedgerTestContext ctx,
                                       Long runId,
                                       String requestId,
                                       String sessionId,
                                       Long llmInvocationId,
                                       List<ToolSeed> toolSeeds,
                                       LocalDateTime startedAt) {
        if (toolSeeds == null || toolSeeds.isEmpty()) {
            return;
        }
        List<ToolInvocationBatchStartRecord.Item> items = new ArrayList<>();
        for (ToolSeed toolSeed : toolSeeds) {
            items.add(ToolInvocationBatchStartRecord.Item.builder()
                    .toolCallId(toolSeed.toolCallId)
                    .dispatchIndex(toolSeed.dispatchIndex)
                    .toolName(toolSeed.toolName)
                    .toolProvider(ExecutionLedgerConstants.TOOL_PROVIDER_LOCAL)
                    .inputJson(toolSeed.inputJson)
                    .startedAt(startedAt.plusSeconds(toolSeed.dispatchIndex))
                    .build());
        }
        Map<String, Long> toolInvocationIds = ctx.recorder.createToolInvocations(ToolInvocationBatchStartRecord.builder()
                .runId(runId)
                .requestId(requestId)
                .llmInvocationId(llmInvocationId)
                .agentName("react")
                .stepNo(1)
                .items(items)
                .build());
        for (ToolSeed toolSeed : toolSeeds) {
            Long toolInvocationId = toolInvocationIds.get(toolSeed.toolCallId);
            ctx.recorder.finishToolInvocation(ToolInvocationFinishRecord.builder()
                    .toolInvocationId(toolInvocationId)
                    .runId(runId)
                    .requestId(requestId)
                    .sessionId(sessionId)
                    .toolCallId(toolSeed.toolCallId)
                    .toolName(toolSeed.toolName)
                    .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                    .modelContentJson(ModelContent.text(toolSeed.modelContentText).toJson())
                    .finishedAt(startedAt.plusSeconds(20L + toolSeed.dispatchIndex))
                    .build());
            if (toolSeed.files.isEmpty()) {
                continue;
            }
            List<ArtifactRecordCommand> artifactRecords = new ArrayList<>();
            for (FileSeed file : toolSeed.files) {
                artifactRecords.add(ArtifactRecordCommand.builder()
                        .runId(runId)
                        .requestId(requestId)
                        .toolInvocationId(toolInvocationId)
                        .toolCallId(toolSeed.toolCallId)
                        .artifactRole(ExecutionLedgerConstants.ARTIFACT_ROLE_OUTPUT)
                        .visibility(ExecutionLedgerConstants.VISIBILITY_VISIBLE)
                        .sourceType(ExecutionLedgerConstants.SOURCE_TYPE_TOOL_OUTPUT)
                        .sourceName(toolSeed.toolName)
                        .fileName(file.fileName)
                        .storageKey(file.storageKey)
                        .downloadUrl(file.downloadUrl)
                        .previewUrl(file.previewUrl)
                        .mimeType(file.mimeType)
                        .fileSize(file.fileSize)
                        .build());
            }
            ctx.recorder.recordArtifacts(artifactRecords);
        }
    }

    private record ToolSeed(String toolCallId,
                             int dispatchIndex,
                             String toolName,
                             String inputJson,
                             String modelContentText,
                             List<FileSeed> files) {
    }

    private record FileSeed(String fileName,
                             String mimeType,
                             Long fileSize,
                             String storageKey,
                             String downloadUrl,
                             String previewUrl) {
    }

    private ToolSeed toolSeed(String toolCallId,
                              int dispatchIndex,
                              String toolName,
                              String inputJson,
                              String modelContentText,
                              List<FileSeed> files) {
        return new ToolSeed(toolCallId, dispatchIndex, toolName, inputJson, modelContentText, files);
    }
}
