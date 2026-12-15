package org.wwz.ai.test.domain.ledger;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerQueryService;
import org.wwz.ai.domain.agent.ledger.model.ConversationRunReplay;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.ExecutionRunDetail;
import org.wwz.ai.domain.agent.ledger.replay.ConversationHistoryReplayService;
import org.wwz.ai.domain.agent.ledger.replay.ReplayProjector;
import org.wwz.ai.domain.agent.runtime.llm.ContextUsagePayload;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 会话行投影的批量回放必须只读一次账本事实，并在批量失败时保留逐 run 兜底。
 */
public class ConversationHistoryReplayServiceBatchTest {

    @Test
    public void batchRowsReplayReadsFactsOnceAndIncludesContextUsage() {
        ExecutionLedgerQueryService ledger = mock(ExecutionLedgerQueryService.class);
        ReplayProjector projector = mock(ReplayProjector.class);
        DialogueRunView first = run(1L, "req-1");
        DialogueRunView second = run(2L, "req-2");
        List<DialogueRunView> runs = List.of(first, second);
        when(ledger.queryRunFactsForRows(runs)).thenReturn(List.of(
                detail(first),
                detail(second)
        ));
        when(ledger.queryRunContextUsage(List.of(1L, 2L))).thenReturn(Map.of(
                1L, ContextUsagePayload.builder().used(1200).build(),
                2L, ContextUsagePayload.builder().used(2400).build()
        ));
        when(projector.projectHistoryFrames(any())).thenReturn(List.of());

        ConversationHistoryReplayService service =
                new ConversationHistoryReplayService(ledger, projector, null);
        Map<String, ConversationRunReplay> replays = service.queryRunReplaysForRows(runs);

        Assert.assertEquals(2, replays.size());
        Assert.assertNotNull(replays.get("req-1"));
        Assert.assertNotNull(replays.get("req-2"));
        Assert.assertEquals(1200, replays.get("req-1").getContextUsage().getUsed());
        Assert.assertEquals(2400, replays.get("req-2").getContextUsage().getUsed());
        verify(ledger, times(1)).queryRunFactsForRows(runs);
        verify(ledger, never()).queryRunDetail(anyString());
        verify(ledger, times(1)).queryRunContextUsage(List.of(1L, 2L));
    }

    @Test
    public void batchFailureFallsBackToPerRunReplay() {
        ExecutionLedgerQueryService ledger = mock(ExecutionLedgerQueryService.class);
        ReplayProjector projector = mock(ReplayProjector.class);
        DialogueRunView first = run(1L, "req-1");
        DialogueRunView second = run(2L, "req-2");
        List<DialogueRunView> runs = List.of(first, second);
        when(ledger.queryRunFactsForRows(anyList()))
                .thenThrow(new IllegalStateException("ledger unavailable"));
        when(ledger.queryRunDetail("req-1")).thenReturn(detail(first));
        when(ledger.queryRunDetail("req-2")).thenReturn(detail(second));
        when(ledger.queryRunContextUsage(anyList())).thenReturn(Map.of());
        when(projector.projectHistoryFrames(any())).thenReturn(List.of());

        ConversationHistoryReplayService service =
                new ConversationHistoryReplayService(ledger, projector, null);
        Map<String, ConversationRunReplay> replays = service.queryRunReplaysForRows(runs);

        Assert.assertEquals(2, replays.size());
        verify(ledger, times(1)).queryRunDetail("req-1");
        verify(ledger, times(1)).queryRunDetail("req-2");
    }

    private DialogueRunView run(Long id, String requestId) {
        return DialogueRunView.builder()
                .id(id)
                .requestId(requestId)
                .sessionId("session-1")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .queryText("query-" + requestId)
                .build();
    }

    private ExecutionRunDetail detail(DialogueRunView run) {
        return ExecutionRunDetail.builder()
                .run(run)
                .build();
    }
}
