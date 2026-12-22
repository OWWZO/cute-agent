package org.wwz.ai.application.agent.conversation;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;
import org.wwz.ai.domain.agent.ledger.model.SubagentDirectoryEntry;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class SessionProjectionTest {

    @Test
    public void upsertAddsRowAndSnapshotIsSorted() {
        SessionProjection projection = empty();

        projection.upsert(row("b", ConversationRowKind.ASSISTANT_TEXT, 20, "b"));
        projection.upsert(row("a", ConversationRowKind.ASSISTANT_TEXT, 10, "a"));

        ConversationSnapshot snapshot = projection.snapshot();
        Assert.assertEquals(2, snapshot.getRows().size());
        Assert.assertEquals("a", snapshot.getRows().get(0).getRowId());
        Assert.assertEquals("b", snapshot.getRows().get(1).getRowId());
    }

    @Test
    public void appendTextAddsToExistingAssistantRow() {
        SessionProjection projection = empty();
        projection.upsert(row("llm:1", ConversationRowKind.ASSISTANT_TEXT, 10, "hello "));

        List<ConversationDelta> deltas = projection.appendText("llm:1", "world");

        Assert.assertEquals(1, deltas.size());
        Assert.assertEquals(ConversationDelta.OP_APPEND_TEXT, deltas.get(0).getOp());
        Assert.assertEquals("world", deltas.get(0).getText());
        Assert.assertEquals("hello world", projection.row("llm:1").getPayload().get("text"));
    }

    @Test
    public void terminalStatusIsNotReopened() {
        SessionProjection projection = empty();
        projection.upsert(row("tool:1", ConversationRowKind.TOOL_CALL, 10, null,
                ConversationRowStatus.COMPLETED));

        projection.upsert(row("tool:1", ConversationRowKind.TOOL_CALL, 10, null,
                ConversationRowStatus.RUNNING));

        Assert.assertEquals(ConversationRowStatus.COMPLETED,
                projection.row("tool:1").getStatus());
    }

    @Test
    public void staleRunningHeaderDoesNotOverwriteTerminalHeader() {
        SessionProjection projection = empty();
        Map<String, Object> terminal = new LinkedHashMap<>();
        terminal.put("state", "FAILED");
        terminal.put("status", "FAILED");
        terminal.put("runOutcome", "failed");
        terminal.put("closed", true);
        terminal.put("runIds", List.of("req-1"));
        terminal.put("workSegments", List.of(Map.of(
                "runId", "req-1", "state", "FAILED")));
        projection.upsert(rowWithPayload("turn:req-1:header",
                ConversationRowKind.TURN_HEADER, 10,
                ConversationRowStatus.FAILED, terminal));

        Map<String, Object> stale = new LinkedHashMap<>();
        stale.put("state", "RUNNING");
        stale.put("status", "RUNNING");
        stale.put("runOutcome", "running");
        stale.put("closed", false);
        stale.put("runIds", List.of("req-1"));
        stale.put("workSegments", List.of(Map.of(
                "runId", "req-1", "state", "RUNNING")));
        projection.upsert(rowWithPayload("turn:req-1:header",
                ConversationRowKind.TURN_HEADER, 10,
                ConversationRowStatus.RUNNING, stale));

        ConversationRow header = projection.row("turn:req-1:header");
        Assert.assertEquals(ConversationRowStatus.FAILED, header.getStatus());
        Assert.assertEquals("FAILED", header.getPayload().get("state"));
        Assert.assertEquals("failed", header.getPayload().get("runOutcome"));
        Assert.assertEquals(Boolean.TRUE, header.getPayload().get("closed"));

        // 字段级 patch 同样不能用同 run 的 RUNNING 覆盖终态。
        projection.updatePayload("turn:req-1:header", stale);
        Assert.assertEquals("FAILED",
                projection.row("turn:req-1:header").getPayload().get("state"));

        // 续跑重开：末段是新 runId，放行。
        Map<String, Object> reopen = new LinkedHashMap<>(stale);
        reopen.put("workSegments", List.of(
                Map.of("runId", "req-1", "state", "FAILED"),
                Map.of("runId", "resume_1", "state", "RUNNING")));
        projection.updatePayload("turn:req-1:header", reopen);
        Assert.assertEquals("RUNNING",
                projection.row("turn:req-1:header").getPayload().get("state"));
    }

    @Test
    public void queueChangesEmitStateWithoutTouchingRows() {
        SessionProjection projection = empty();
        projection.upsert(row("llm:1", ConversationRowKind.ASSISTANT_TEXT, 10, "hello"));
        long before = projection.snapshot().getSeq();

        List<ConversationDelta> deltas = projection.setQueue(List.of(
                ConversationSessionState.QueueItem.builder()
                        .itemId("7")
                        .clientMessageId("client-7")
                        .state("PENDING")
                        .preview("排队消息")
                        .canCancel(true)
                        .build()));

        Assert.assertEquals(1, deltas.size());
        Assert.assertEquals(ConversationDelta.OP_UPDATE_STATE, deltas.get(0).getOp());
        Assert.assertEquals(1, deltas.get(0).getState().getQueue().getItems().size());
        Assert.assertEquals(before, projection.snapshot().getSeq());
        Assert.assertEquals(1, projection.snapshot().getRows().size());

        Assert.assertTrue(projection.setQueue(List.of(
                ConversationSessionState.QueueItem.builder()
                        .itemId("7")
                        .clientMessageId("client-7")
                        .state("PENDING")
                        .preview("排队消息")
                        .canCancel(true)
                        .build())).isEmpty());
    }

    @Test
    public void contextUsageChangesEmitStateWithoutTouchingRows() {
        SessionProjection projection = empty();
        projection.upsert(row("llm:1", ConversationRowKind.ASSISTANT_TEXT, 10, "hello"));
        long before = projection.snapshot().getSeq();

        List<ConversationDelta> deltas = projection.setContextUsage(
                ConversationSessionState.ContextUsage.builder()
                        .max(1_000_000)
                        .used(50_046)
                        .promptTokens(50_046)
                        .sys(12_000)
                        .tools(3_000)
                        .history(35_046)
                        .source("measured")
                        .build());

        Assert.assertEquals(1, deltas.size());
        Assert.assertEquals(ConversationDelta.OP_UPDATE_STATE, deltas.get(0).getOp());
        Assert.assertEquals(Integer.valueOf(50_046),
                deltas.get(0).getState().getContextUsage().getUsed());
        Assert.assertEquals(before, projection.snapshot().getSeq());
        Assert.assertEquals(1, projection.snapshot().getRows().size());
        Assert.assertTrue(projection.setContextUsage(
                ConversationSessionState.ContextUsage.builder()
                        .max(1_000_000)
                        .used(50_046)
                        .promptTokens(50_046)
                        .sys(12_000)
                        .tools(3_000)
                        .history(35_046)
                        .source("measured")
                        .build()).isEmpty());
    }

    @Test
    public void snapshotAndStateSyncKeepContextUsage() {
        ConversationSessionState.ContextUsage usage =
                ConversationSessionState.ContextUsage.builder()
                        .max(1_000_000)
                        .used(50_046)
                        .promptTokens(50_046)
                        .source("measured")
                        .build();
        SessionProjection projection = SessionProjection.rebuild(
                "session-1",
                List.of(),
                false,
                ConversationRowStatus.RUNNING,
                "req-1",
                null,
                List.of(),
                usage);

        Assert.assertEquals(usage, projection.snapshot().getState().getContextUsage());

        List<ConversationDelta> deltas = projection.upsert(row(
                "turn:req-1:header",
                ConversationRowKind.TURN_HEADER,
                10,
                null,
                ConversationRowStatus.COMPLETED));
        List<ConversationDelta> stateDeltas = projection.syncState(deltas);

        Assert.assertEquals(1, stateDeltas.size());
        Assert.assertEquals(usage, stateDeltas.get(0).getState().getContextUsage());
        Assert.assertEquals(usage, projection.snapshot().getState().getContextUsage());
    }

    @Test
    public void toolStreamDraftIsAbsorbedIntoCanonicalToolRow() {
        SessionProjection projection = empty();
        projection.upsert(toolRow("tool:stream:abc", null, "stream:abc",
                "{\"command\":\"l", ConversationRowStatus.RUNNING, "Bash"));

        List<ConversationDelta> deltas = projection.upsert(
                toolRow("tool:call-1", "call-1", "stream:abc",
                        "{\"command\":\"ls\"}", ConversationRowStatus.RUNNING, null));

        Assert.assertTrue(deltas.stream()
                .anyMatch(delta -> ConversationDelta.OP_REMOVE_ROW.equals(delta.getOp())
                        && "tool:stream:abc".equals(delta.getRowId())));
        Assert.assertNull(projection.row("tool:stream:abc"));
        ConversationRow canonical = projection.row("tool:call-1");
        Assert.assertNotNull(canonical);
        Assert.assertEquals("Bash", canonical.getPayload().get("toolName"));
        Assert.assertEquals("{\"command\":\"ls\"}", canonical.getPayload().get("argumentsText"));
    }

    @Test
    public void completedToolKeepsIdentityWhenLateDeltaArrives() {
        SessionProjection projection = empty();
        projection.upsert(toolRow("tool:call-1", "call-1", null,
                "{\"command\":\"ls\"}", ConversationRowStatus.COMPLETED, "Bash"));

        projection.upsert(toolRow("tool:call-1", "call-1", null,
                "{\"command\":\"ls -al\"}", ConversationRowStatus.RUNNING, null));

        ConversationRow row = projection.row("tool:call-1");
        Assert.assertEquals(ConversationRowStatus.COMPLETED, row.getStatus());
        Assert.assertEquals("Bash", row.getPayload().get("toolName"));
        Assert.assertEquals("{\"command\":\"ls -al\"}", row.getPayload().get("argumentsText"));
    }

    @Test
    public void canonicalToolRowIsNotRemovedWhenStreamKeyEqualsToolCallId() {
        SessionProjection projection = empty();
        projection.upsert(toolRow("tool:call-1", "call-1", "call-1",
                "{\"command\":\"ls\"}", ConversationRowStatus.RUNNING, "Bash"));

        List<ConversationDelta> deltas = projection.upsert(
                toolRow("tool:call-1", "call-1", "call-1",
                        "{\"command\":\"ls -al\"}", ConversationRowStatus.RUNNING, null));

        Assert.assertFalse(deltas.stream()
                .anyMatch(delta -> ConversationDelta.OP_REMOVE_ROW.equals(delta.getOp())));
        Assert.assertNotNull(projection.row("tool:call-1"));
        Assert.assertEquals("{\"command\":\"ls -al\"}",
                projection.row("tool:call-1").getPayload().get("argumentsText"));
    }

    @Test
    public void terminalDraftStatusSurvivesCanonicalAbsorption() {
        SessionProjection projection = empty();
        projection.upsert(toolRow("tool:stream:abc", null, "stream:abc",
                "{\"command\":\"ls\"}", ConversationRowStatus.COMPLETED, "Bash"));

        projection.upsert(toolRow("tool:call-1", "call-1", "stream:abc",
                "{\"command\":\"ls\"}", ConversationRowStatus.RUNNING, null));

        Assert.assertNull(projection.row("tool:stream:abc"));
        Assert.assertEquals(ConversationRowStatus.COMPLETED,
                projection.row("tool:call-1").getStatus());
    }

    @Test
    public void finalAnswerRemovesDuplicatedAssistantRow() {
        SessionProjection projection = empty();
        projection.upsert(row("llm:1", ConversationRowKind.ASSISTANT_TEXT, 10, "done"));

        List<ConversationDelta> deltas = projection.upsert(
                row("run:req-1:final", ConversationRowKind.ASSISTANT_TEXT, 11, "done"));

        Assert.assertTrue(deltas.stream()
                .anyMatch(delta -> ConversationDelta.OP_REMOVE_ROW.equals(delta.getOp())
                        && "llm:1".equals(delta.getRowId())));
        Assert.assertNull(projection.row("llm:1"));
        Assert.assertNotNull(projection.row("run:req-1:final"));
    }

    @Test
    public void canonicalSubagentRowRemovesPromotedDispatchRow() {
        SessionProjection projection = empty();
        projection.upsert(subagent("tool:call-1", "sub_1"));

        projection.upsert(subagent("subagent:sub_1", "sub_1"));

        Assert.assertNull(projection.row("tool:call-1"));
        Assert.assertNotNull(projection.row("subagent:sub_1"));
    }

    @Test
    public void promotedDispatchRowIsSkippedWhenCanonicalExists() {
        SessionProjection projection = empty();
        projection.upsert(subagent("subagent:sub_1", "sub_1"));

        projection.upsert(subagent("tool:call-1", "sub_1"));

        Assert.assertNull(projection.row("tool:call-1"));
        Assert.assertEquals(1, projection.snapshot().getRows().size());
    }

    @Test
    public void seqIncrementsPerDelta() {
        SessionProjection projection = empty();
        long before = projection.seq();

        Assert.assertEquals(before + 1, projection.nextSeq());
        Assert.assertEquals(before + 2, projection.nextSeq());
        Assert.assertEquals(before + 2, projection.snapshot().getSeq());
    }

    @Test
    public void toolRowUpgradesToSubagentWhenIdentityArrivesLater() {
        SessionProjection projection = empty();
        projection.upsert(row("tool:call-1", ConversationRowKind.TOOL_CALL, 10, null,
                ConversationRowStatus.RUNNING));

        projection.upsert(subagent("tool:call-1", "sub_1"));

        ConversationRow row = projection.row("tool:call-1");
        Assert.assertEquals(ConversationRowKind.SUBAGENT, row.getKind());
        Assert.assertEquals("sub_1", row.getPayload().get("childSessionId"));
    }

    @Test
    public void canonicalFinalRowAbsorbsPromotedIdentityByToolCallId() {
        SessionProjection projection = empty();
        projection.upsert(subagentWithTool("tool:call-message-1", "call-1", "sub_1"));

        projection.upsert(subagentWithTool("subagent:call-1:final", "call-1", null));

        Assert.assertNull(projection.row("tool:call-message-1"));
        ConversationRow canonical = projection.row("subagent:call-1:final");
        Assert.assertNotNull(canonical);
        Assert.assertEquals("sub_1", canonical.getPayload().get("childSessionId"));
        Assert.assertEquals(1, projection.snapshot().getRows().size());
    }

    @Test
    public void promotedRowArrivingAfterCanonicalOnlyMergesIdentity() {
        SessionProjection projection = empty();
        projection.upsert(subagentWithTool("subagent:call-1:final", "call-1", null));

        projection.upsert(subagentWithTool("tool:call-message-1", "call-1", "sub_1"));

        Assert.assertNull(projection.row("tool:call-message-1"));
        Assert.assertEquals("sub_1",
                projection.row("subagent:call-1:final").getPayload().get("childSessionId"));
        Assert.assertEquals(1, projection.snapshot().getRows().size());
    }

    @Test
    public void subagentProgressPatchesExistingDispatchRow() {
        SessionProjection projection = empty();
        projection.upsert(subagentWithTool("subagent:call-1", "call-1", "sub_1"));

        Map<String, Object> progress = new LinkedHashMap<>();
        progress.put("parentToolUseId", "call-1");
        progress.put("kind", "line");
        progress.put("text", "已读取 3 个文件");
        progress.put("phase", "working");
        progress.put("elapsedMs", 1200);

        List<ConversationDelta> deltas = projection.applySubAgentProgress(progress);

        Assert.assertEquals(1, deltas.size());
        Assert.assertEquals(ConversationDelta.OP_UPSERT_ROW, deltas.get(0).getOp());
        ConversationRow row = projection.row("subagent:call-1");
        Assert.assertEquals("working", row.getPayload().get("subAgentPhase"));
        Assert.assertEquals(1200L, row.getPayload().get("subAgentElapsedMs"));
        List<?> lines = (List<?>) row.getPayload().get("subAgentProgressLines");
        Assert.assertEquals(List.of("已读取 3 个文件"), lines);
    }

    @Test
    public void directoryReconciliationMovesAsyncAckCardFromRunningToTerminal() {
        SessionProjection projection = empty();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("childSessionId", "sub_1");
        payload.put("agentId", "agent-1");
        payload.put("backgroundTaskId", "task-1");
        payload.put("subAgentPhase", "async_launched");
        projection.upsert(rowWithPayload("subagent:sub_1", ConversationRowKind.SUBAGENT,
                10, ConversationRowStatus.RUNNING, payload));

        List<ConversationDelta> stillRunning = projection.reconcileSubagentDirectory(List.of(
                SubagentDirectoryEntry.builder()
                        .childSessionId("sub_1")
                        .agentId("agent-1")
                        .backgroundTaskId("task-1")
                        .status("running")
                        .build()));
        Assert.assertTrue(stillRunning.isEmpty());
        Assert.assertEquals(ConversationRowStatus.RUNNING,
                projection.row("subagent:sub_1").getStatus());

        List<ConversationDelta> settled = projection.reconcileSubagentDirectory(List.of(
                SubagentDirectoryEntry.builder()
                        .childSessionId("sub_1")
                        .agentId("agent-1")
                        .backgroundTaskId("task-1")
                        .status("success")
                        .build()));
        Assert.assertEquals(1, settled.size());
        ConversationRow row = projection.row("subagent:sub_1");
        Assert.assertEquals(ConversationRowStatus.COMPLETED, row.getStatus());
        Assert.assertEquals("completed", row.getPayload().get("subAgentPhase"));
    }

    @Test
    public void subagentProgressWithoutDispatchTargetIsDropped() {
        SessionProjection projection = empty();

        Map<String, Object> progress = new LinkedHashMap<>();
        progress.put("agentId", "agent-1");
        progress.put("kind", "heartbeat");
        progress.put("status", "running");
        progress.put("elapsedMs", 1200);

        Assert.assertTrue(projection.applySubAgentProgress(progress).isEmpty());
        Assert.assertTrue(projection.snapshot().getRows().isEmpty());
    }

    @Test
    public void snapshotAndLiveDeltaCarryDerivedSessionState() {
        SessionProjection projection = empty();
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("status", "RUNNING");
        projection.upsert(rowWithPayload(
                "turn:req-1:header",
                ConversationRowKind.TURN_HEADER,
                10,
                ConversationRowStatus.RUNNING,
                header));

        Map<String, Object> hitl = new LinkedHashMap<>();
        hitl.put("interactionType", "ask_user_question");
        hitl.put("questionId", "q-1");
        hitl.put("hitlStatus", "pending");
        hitl.put("resolved", false);
        projection.upsert(rowWithPayload(
                "hitl:call-1",
                ConversationRowKind.HITL,
                20,
                ConversationRowStatus.WAITING_INPUT,
                hitl));

        Map<String, Object> subagent = new LinkedHashMap<>();
        subagent.put("childSessionId", "sub_1");
        projection.upsert(rowWithPayload(
                "subagent:call-2:final",
                ConversationRowKind.SUBAGENT,
                30,
                ConversationRowStatus.RUNNING,
                subagent));

        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("title", "计划");
        plan.put("steps", List.of("a", "b"));
        projection.upsert(rowWithPayload(
                "plan:1",
                ConversationRowKind.PLAN,
                40,
                ConversationRowStatus.RUNNING,
                plan));

        ConversationSnapshot snapshot = projection.snapshot();
        Assert.assertNotNull(snapshot.getState());
        Assert.assertEquals("running", snapshot.getState().getControl().getPhase());
        Assert.assertTrue(snapshot.getState().getControl().isCanStop());
        Assert.assertEquals(1, snapshot.getState().getPendingInteractions().size());
        Assert.assertEquals("hitl:call-1",
                snapshot.getState().getPendingInteractions().get(0).getRowId());
        // 名册是会话级权威投影，不能再由当前可见的 SUBAGENT 行推导。
        Assert.assertEquals(List.of(),
                snapshot.getState().getSubagents().getChildSessionIds());
        Assert.assertEquals("计划", snapshot.getState().getPlan().getTitle());

        ConversationSessionState.Subagents roster =
                ConversationSessionState.Subagents.builder()
                        .revision(1)
                        .childSessionIds(List.of("sub_1"))
                        .running(List.of(ConversationSessionState.RunningSubagent.builder()
                                .childSessionId("sub_1")
                                .title("扫描项目")
                                .status("running")
                                .build()))
                        .endedTotal(0)
                        .build();
        ConversationSessionState.BackgroundWork work =
                ConversationSessionState.BackgroundWork.builder()
                        .workId("task-1")
                        .kind("subagent")
                        .title("后台子 Agent")
                        .status("running")
                        .build();
        projection.setSubagents(roster);
        projection.setBackgroundWorks(List.of(work));
        snapshot = projection.snapshot();
        Assert.assertEquals(List.of("sub_1"),
                snapshot.getState().getSubagents().getChildSessionIds());
        Assert.assertEquals("扫描项目",
                snapshot.getState().getSubagents().getRunning().get(0).getTitle());
        Assert.assertEquals(1, snapshot.getState().getBackgroundWorks().size());

        List<ConversationDelta> statusDeltas =
                projection.updateStatus(
                        "turn:req-1:header", ConversationRowStatus.COMPLETED);
        List<ConversationDelta> stateDeltas = projection.syncState(statusDeltas);

        Assert.assertEquals(1, stateDeltas.size());
        Assert.assertEquals(ConversationDelta.OP_UPDATE_STATE,
                stateDeltas.get(0).getOp());
        Assert.assertFalse(stateDeltas.get(0).getState().getControl().isCanStop());
        Assert.assertEquals("completed",
                stateDeltas.get(0).getState().getControl().getPhase());
        Assert.assertEquals(List.of("sub_1"),
                stateDeltas.get(0).getState().getSubagents().getChildSessionIds());
        Assert.assertEquals(1,
                stateDeltas.get(0).getState().getBackgroundWorks().size());
    }

    @Test
    public void textAppendDoesNotEmitStateDelta() {
        SessionProjection projection = empty();

        List<ConversationDelta> deltas = projection.upsert(
                row("llm:1", ConversationRowKind.ASSISTANT_TEXT, 10, "hi"));

        Assert.assertTrue(projection.syncState(deltas).isEmpty());
    }

    private SessionProjection empty() {
        return SessionProjection.rebuild(
                "session-1", List.of(), false, ConversationRowStatus.RUNNING, null);
    }

    private ConversationRow row(String rowId, ConversationRowKind kind, long orderKey, String text) {
        return row(rowId, kind, orderKey, text, ConversationRowStatus.RUNNING);
    }

    private ConversationRow row(String rowId,
                                ConversationRowKind kind,
                                long orderKey,
                                String text,
                                ConversationRowStatus status) {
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
                .status(status)
                .orderKey(orderKey)
                .payload(payload)
                .build();
    }

    private ConversationRow rowWithPayload(String rowId,
                                           ConversationRowKind kind,
                                           long orderKey,
                                           ConversationRowStatus status,
                                           Map<String, Object> payload) {
        return ConversationRow.builder()
                .rowId(rowId)
                .entityId(rowId)
                .sessionId("session-1")
                .runId("req-1")
                .turnId("req-1")
                .kind(kind)
                .status(status)
                .orderKey(orderKey)
                .payload(payload)
                .build();
    }

    private ConversationRow subagent(String rowId, String childSessionId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("childSessionId", childSessionId);
        return ConversationRow.builder()
                .rowId(rowId)
                .entityId(rowId)
                .sessionId("session-1")
                .runId("req-1")
                .turnId("req-1")
                .kind(ConversationRowKind.SUBAGENT)
                .status(ConversationRowStatus.RUNNING)
                .orderKey(10)
                .payload(payload)
                .build();
    }

    private ConversationRow toolRow(String rowId,
                                    String toolCallId,
                                    String streamToolKey,
                                    String argumentsText,
                                    ConversationRowStatus status,
                                    String toolName) {
        Map<String, Object> payload = new LinkedHashMap<>();
        if (toolCallId != null) {
            payload.put("toolCallId", toolCallId);
        }
        if (streamToolKey != null) {
            payload.put("streamToolKey", streamToolKey);
        }
        if (argumentsText != null) {
            payload.put("argumentsText", argumentsText);
        }
        if (toolName != null) {
            payload.put("toolName", toolName);
        }
        return ConversationRow.builder()
                .rowId(rowId)
                .entityId(rowId)
                .sessionId("session-1")
                .runId("req-1")
                .turnId("req-1")
                .kind(ConversationRowKind.TOOL_CALL)
                .status(status)
                .orderKey(10)
                .payload(payload)
                .build();
    }

    private ConversationRow subagentWithTool(String rowId,
                                             String toolCallId,
                                             String childSessionId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("toolCallId", toolCallId);
        if (childSessionId != null) {
            payload.put("childSessionId", childSessionId);
        }
        return ConversationRow.builder()
                .rowId(rowId)
                .entityId(rowId)
                .sessionId("session-1")
                .runId("req-1")
                .turnId("req-1")
                .kind(ConversationRowKind.SUBAGENT)
                .status(ConversationRowStatus.RUNNING)
                .orderKey(10)
                .payload(payload)
                .build();
    }
}
