package org.wwz.ai.application.agent.conversation;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 出帧前合并封闭规则逐条验证：拼接、浅合并、upsert 吞先行、
 * remove 屏障、终态/审批立即 flush 分类。
 */
public class ConversationDeltaCoalescerTest {

    @Test
    public void appendTextSameRowConcatenatesInOrder() {
        List<ConversationDelta> merged = ConversationDeltaCoalescer.coalesce(List.of(
                append("llm:1", "你"),
                append("llm:2", "a"),
                append("llm:1", "好"),
                append("llm:1", "呀")));
        Assert.assertEquals(2, merged.size());
        Assert.assertEquals("你好呀", merged.get(0).getText());
        Assert.assertEquals("a", merged.get(1).getText());
    }

    @Test
    public void updateStateShallowMergesLaterNonNullFieldsWin() {
        ConversationSessionState first = ConversationSessionState.builder()
                .plan(ConversationSessionState.Plan.builder().title("旧计划").build())
                .contextUsage(ConversationSessionState.ContextUsage.builder()
                        .used(10).build())
                .build();
        ConversationSessionState second = ConversationSessionState.builder()
                .plan(ConversationSessionState.Plan.builder().title("新计划").build())
                .build();
        List<ConversationDelta> merged = ConversationDeltaCoalescer.coalesce(List.of(
                state(first), append("llm:1", "x"), state(second)));
        Assert.assertEquals(2, merged.size());
        ConversationSessionState mergedState = merged.get(0).getState();
        Assert.assertEquals("新计划", mergedState.getPlan().getTitle());
        // 后者未携带的字段保留前者（浅合并 patch 语义）。
        Assert.assertEquals(Integer.valueOf(10), mergedState.getContextUsage().getUsed());
    }

    @Test
    public void upsertSwallowsPriorUnsentDeltasForSameRow() {
        List<ConversationDelta> merged = ConversationDeltaCoalescer.coalesce(List.of(
                append("tool:1", "partial"),
                status("tool:1", ConversationRowStatus.RUNNING),
                upsert(row("tool:1", ConversationRowKind.TOOL_CALL,
                        ConversationRowStatus.RUNNING, "full")),
                append("llm:1", "keep")));
        Assert.assertEquals(2, merged.size());
        Assert.assertEquals(ConversationDelta.OP_UPSERT_ROW, merged.get(0).getOp());
        Assert.assertEquals("full", merged.get(0).getRow().getPayload().get("text"));
        Assert.assertEquals("keep", merged.get(1).getText());
    }

    @Test
    public void removeRowIsBarrierAndDoesNotSwallowPrior() {
        List<ConversationDelta> merged = ConversationDeltaCoalescer.coalesce(List.of(
                append("llm:1", "a"),
                remove("llm:1"),
                append("llm:1", "b"),
                append("llm:1", "c")));
        Assert.assertEquals(3, merged.size());
        Assert.assertEquals("a", merged.get(0).getText());
        Assert.assertEquals(ConversationDelta.OP_REMOVE_ROW, merged.get(1).getOp());
        Assert.assertEquals("bc", merged.get(2).getText());
    }

    @Test
    public void terminalAndApprovalAreImmediateStreamingIsNot() {
        Assert.assertTrue(ConversationDeltaCoalescer.isImmediate(
                status("llm:1", ConversationRowStatus.COMPLETED)));
        Assert.assertTrue(ConversationDeltaCoalescer.isImmediate(
                status("llm:1", ConversationRowStatus.FAILED)));
        Assert.assertTrue(ConversationDeltaCoalescer.isImmediate(
                upsert(row("hitl:1", ConversationRowKind.HITL,
                        ConversationRowStatus.WAITING_INPUT, null))));
        Assert.assertTrue(ConversationDeltaCoalescer.isImmediate(
                upsert(row("tool:1", ConversationRowKind.TOOL_CALL,
                        ConversationRowStatus.COMPLETED, null))));
        Assert.assertTrue(ConversationDeltaCoalescer.isImmediate(remove("llm:1")));
        Assert.assertFalse(ConversationDeltaCoalescer.isImmediate(append("llm:1", "x")));
        Assert.assertFalse(ConversationDeltaCoalescer.isImmediate(
                status("tool:1", ConversationRowStatus.RUNNING)));
        Assert.assertFalse(ConversationDeltaCoalescer.isImmediate(
                upsert(row("tool:1", ConversationRowKind.TOOL_CALL,
                        ConversationRowStatus.RUNNING, null))));
        ConversationSessionState pending = ConversationSessionState.builder()
                .pendingInteractions(List.of(
                        ConversationSessionState.PendingInteraction.builder()
                                .rowId("hitl:uq_1").build()))
                .build();
        Assert.assertTrue(ConversationDeltaCoalescer.isImmediate(state(pending)));
    }

    @Test
    public void appendAfterTerminalDoesNotMergeAcrossTerminal() {
        List<ConversationDelta> merged = ConversationDeltaCoalescer.coalesce(List.of(
                append("llm:1", "a"),
                status("llm:1", ConversationRowStatus.COMPLETED),
                append("llm:1", "late")));
        Assert.assertEquals(3, merged.size());
        Assert.assertEquals("a", merged.get(0).getText());
        Assert.assertEquals("late", merged.get(2).getText());
    }

    @Test
    public void highFrequencyAppendTextFrameCountDrops() {
        List<ConversationDelta> raw = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            raw.add(append("llm:1", "字"));
        }
        List<ConversationDelta> merged = ConversationDeltaCoalescer.coalesce(raw);
        System.out.println("[coalesce] rawFrames=" + raw.size()
                + " coalescedFrames=" + merged.size());
        Assert.assertEquals(1, merged.size());
        Assert.assertEquals(300, merged.get(0).getText().length());
    }

    static ConversationDelta append(String rowId, String text) {
        return ConversationDelta.builder()
                .op(ConversationDelta.OP_APPEND_TEXT).rowId(rowId).text(text).build();
    }

    static ConversationDelta status(String rowId, ConversationRowStatus status) {
        return ConversationDelta.builder()
                .op(ConversationDelta.OP_UPDATE_STATUS).rowId(rowId).status(status).build();
    }

    static ConversationDelta remove(String rowId) {
        return ConversationDelta.builder()
                .op(ConversationDelta.OP_REMOVE_ROW).rowId(rowId).build();
    }

    static ConversationDelta state(ConversationSessionState state) {
        return ConversationDelta.builder()
                .op(ConversationDelta.OP_UPDATE_STATE).state(state).build();
    }

    static ConversationDelta upsert(ConversationRow row) {
        return ConversationDelta.builder()
                .op(ConversationDelta.OP_UPSERT_ROW).row(row).build();
    }

    static ConversationRow row(String rowId, ConversationRowKind kind,
                               ConversationRowStatus status, String text) {
        return ConversationRow.builder()
                .rowId(rowId).entityId(rowId).sessionId("session-1")
                .runId("req-1").turnId("req-1").kind(kind).status(status)
                .orderKey(1L)
                .payload(text == null ? Map.of() : Map.of("text", text))
                .build();
    }
}
