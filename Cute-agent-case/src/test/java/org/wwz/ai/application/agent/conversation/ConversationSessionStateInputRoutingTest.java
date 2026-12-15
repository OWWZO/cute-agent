package org.wwz.ai.application.agent.conversation;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;

import java.util.List;
import java.util.Map;

/**
 * 入站路由是服务端投影：前端只读 mode，不再自己判断该注入还是开新 run。
 */
public class ConversationSessionStateInputRoutingTest {

    @Test
    public void runningTurnRoutesInputToGuide() {
        ConversationSessionState state = ConversationSessionState.fromRows(
                List.of(header(ConversationRowStatus.RUNNING)),
                ConversationRowStatus.RUNNING,
                List.of());

        Assert.assertEquals("guide", state.getInputRouting().getMode());
        Assert.assertEquals(Integer.valueOf(0), state.getInputRouting().getQueueSize());
    }

    @Test
    public void heldQueueAfterStopRequiresExplicitChoice() {
        ConversationSessionState.QueueItem held =
                ConversationSessionState.QueueItem.builder()
                        .itemId("q-1")
                        .clientMessageId("req-1")
                        .state("HELD")
                        .preview("保留的消息")
                        .build();

        ConversationSessionState state = ConversationSessionState.fromRows(
                List.of(header(ConversationRowStatus.COMPLETED)),
                ConversationRowStatus.COMPLETED,
                List.of(held));

        Assert.assertEquals("choice", state.getInputRouting().getMode());
        Assert.assertEquals("held_queue", state.getInputRouting().getReasonCode());
        Assert.assertFalse(state.getQueue().isAutoDrain());
    }

    @Test
    public void idleSessionStartsImmediately() {
        ConversationSessionState state = ConversationSessionState.fromRows(
                List.of(),
                ConversationRowStatus.COMPLETED,
                List.of());

        Assert.assertEquals("startNow", state.getInputRouting().getMode());
        Assert.assertTrue(state.getQueue().isAutoDrain());
    }

    private static ConversationRow header(ConversationRowStatus status) {
        return ConversationRow.builder()
                .rowId("turn:req-1:header")
                .entityId("turn:req-1:header")
                .sessionId("session-1")
                .runId("req-1")
                .turnId("req-1")
                .kind(ConversationRowKind.TURN_HEADER)
                .status(status)
                .orderKey(1L)
                .payload(Map.of(
                        "state", status.wireValue(),
                        "closed", status.terminal()))
                .build();
    }
}
