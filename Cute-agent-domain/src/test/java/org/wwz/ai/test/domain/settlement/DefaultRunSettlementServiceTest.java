package org.wwz.ai.test.domain.settlement;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.wwz.ai.domain.agent.ledger.AgentExecutionRecorder;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerWriteRepository;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.entity.LlmInvocation;
import org.wwz.ai.domain.agent.ledger.entity.ToolInvocation;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.memory.WorkingMemoryReplayService;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPort;
import org.wwz.ai.domain.agent.runtime.settlement.DefaultRunSettlementService;
import org.wwz.ai.domain.agent.runtime.settlement.SettlementRequest;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 结算方写终态：原因码、finished_at、子行关闭、重复调用幂等。
 */
public class DefaultRunSettlementServiceTest {

    @Test
    public void settleWritesReasonCodeAndClosesRunningChildRows() {
        AgentExecutionRecorder recorder = mock(AgentExecutionRecorder.class);
        IExecutionLedgerWriteRepository writeRepository = mock(IExecutionLedgerWriteRepository.class);
        IExecutionLedgerReadRepository readRepository = mock(IExecutionLedgerReadRepository.class);
        WorkingMemoryReplayService replayService = mock(WorkingMemoryReplayService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<SessionInboxPort> inboxProvider = mock(ObjectProvider.class);
        when(inboxProvider.getIfAvailable()).thenReturn(null);
        when(readRepository.queryRunByRequestId("req-1")).thenReturn(run());
        ToolInvocation tool = ToolInvocation.builder()
                .id(21L).runId(11L).toolCallId("call-1")
                .status(ExecutionLedgerConstants.STATUS_RUNNING).build();
        LlmInvocation llm = LlmInvocation.builder()
                .id(31L).runId(11L).status(ExecutionLedgerConstants.STATUS_RUNNING).build();
        when(readRepository.queryToolInvocationsByRunId(11L)).thenReturn(List.of(tool));
        when(readRepository.queryLlmInvocationsByRunId(11L)).thenReturn(List.of(llm));

        DefaultRunSettlementService service = new DefaultRunSettlementService(
                recorder, writeRepository, readRepository, replayService, inboxProvider);
        service.settleNow(SettlementRequest.builder()
                .runId(11L).requestId("req-1").sessionId("s1")
                .status(ExecutionLedgerConstants.STATUS_STOPPED)
                .errorCode("TASK_STOP").errorMsg("被父 Agent 停止")
                .replayWorkingMemory(true)
                .build());

        ArgumentCaptor<DialogueRunFinishRecord> captor =
                ArgumentCaptor.forClass(DialogueRunFinishRecord.class);
        verify(recorder).finishRun(captor.capture());
        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_STOPPED),
                captor.getValue().getStatus());
        Assert.assertEquals("TASK_STOP", captor.getValue().getErrorCode());
        Assert.assertNotNull(captor.getValue().getFinishedAt());
        Assert.assertEquals(ExecutionLedgerConstants.STOPPED_USER_FACING_SUMMARY,
                captor.getValue().getFinalSummaryText());

        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_STOPPED), tool.getStatus());
        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_STOPPED), llm.getStatus());
        verify(writeRepository).updateToolInvocationFinish(tool);
        verify(writeRepository).updateLlmInvocationReconcileFinish(llm);
        verify(readRepository).queryRunByRequestId("req-1");
        verify(readRepository).queryToolInvocationsByRunId(11L);
        verify(readRepository).queryLlmInvocationsByRunId(11L);
        verify(replayService).replayIfMissing("s1", "main", "req-1", 11L, "react");
    }

    @Test
    public void secondSettleDoesNotRewriteAlreadyTerminalChildRows() {
        AgentExecutionRecorder recorder = mock(AgentExecutionRecorder.class);
        IExecutionLedgerWriteRepository writeRepository = mock(IExecutionLedgerWriteRepository.class);
        IExecutionLedgerReadRepository readRepository = mock(IExecutionLedgerReadRepository.class);
        WorkingMemoryReplayService replayService = mock(WorkingMemoryReplayService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<SessionInboxPort> inboxProvider = mock(ObjectProvider.class);
        when(inboxProvider.getIfAvailable()).thenReturn(null);
        when(readRepository.queryRunByRequestId("req-1")).thenReturn(run());
        ToolInvocation tool = ToolInvocation.builder()
                .id(21L).runId(11L).toolCallId("call-1")
                .status(ExecutionLedgerConstants.STATUS_RUNNING).build();
        when(readRepository.queryToolInvocationsByRunId(11L)).thenReturn(List.of(tool));
        when(readRepository.queryLlmInvocationsByRunId(11L)).thenReturn(List.of());

        DefaultRunSettlementService service = new DefaultRunSettlementService(
                recorder, writeRepository, readRepository, replayService, inboxProvider);
        SettlementRequest request = SettlementRequest.builder()
                .runId(11L).requestId("req-1").sessionId("s1")
                .status(ExecutionLedgerConstants.STATUS_STOPPED)
                .errorCode("TASK_STOP").replayWorkingMemory(true).build();
        service.settleNow(request);
        service.settleNow(request);

        // 子行第一次已置终态，第二次不应重复更新；run 终态由 SQL 守卫幂等。
        verify(writeRepository, times(1)).updateToolInvocationFinish(tool);
        verify(recorder, times(2)).finishRun(any(DialogueRunFinishRecord.class));
    }

    @Test
    public void immediateStopSettlementSkipsWorkingMemoryReplay() {
        AgentExecutionRecorder recorder = mock(AgentExecutionRecorder.class);
        IExecutionLedgerWriteRepository writeRepository = mock(IExecutionLedgerWriteRepository.class);
        IExecutionLedgerReadRepository readRepository = mock(IExecutionLedgerReadRepository.class);
        WorkingMemoryReplayService replayService = mock(WorkingMemoryReplayService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<SessionInboxPort> inboxProvider = mock(ObjectProvider.class);
        when(inboxProvider.getIfAvailable()).thenReturn(null);
        when(readRepository.queryRunByRequestId("req-1")).thenReturn(run());
        when(readRepository.queryToolInvocationsByRunId(11L)).thenReturn(List.of());
        when(readRepository.queryLlmInvocationsByRunId(11L)).thenReturn(List.of());

        DefaultRunSettlementService service = new DefaultRunSettlementService(
                recorder, writeRepository, readRepository, replayService, inboxProvider);
        service.settleNow(SettlementRequest.builder()
                .runId(11L).requestId("req-1").sessionId("s1")
                .status(ExecutionLedgerConstants.STATUS_STOPPED)
                .errorCode("TASK_STOP")
                .replayWorkingMemory(false)
                .build());

        verify(replayService, never()).replayIfMissing(any(), any(), any(), anyLong(), any());
    }

    private static DialogueRun run() {
        return DialogueRun.builder()
                .id(11L)
                .requestId("req-1")
                .sessionId("s1")
                .entryAgent("react")
                .status(ExecutionLedgerConstants.STATUS_RUNNING)
                .build();
    }
}
