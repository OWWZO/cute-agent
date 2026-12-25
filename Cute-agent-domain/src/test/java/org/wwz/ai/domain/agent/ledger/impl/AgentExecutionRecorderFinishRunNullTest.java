package org.wwz.ai.domain.agent.ledger.impl;

import org.junit.Assert;
import org.junit.Test;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerWriteRepository;
import org.wwz.ai.domain.agent.ledger.BootIdProvider;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineProjectionWriter;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.tooloutput.ToolOutputWriter;
import org.wwz.ai.domain.agent.memory.ProviderContinuationStateCleaner;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.mockito.ArgumentMatchers;

/**
 * finishRun 的终态写入必须先把可空字段收口：status=null 不能在 run 落终态后才炸，
 * 没有会话归属时也不能拿 null sessionId 去累加计数。
 */
public class AgentExecutionRecorderFinishRunNullTest {

    private final IExecutionLedgerReadRepository readRepository = mock(IExecutionLedgerReadRepository.class);
    private final IExecutionLedgerWriteRepository repository = mock(IExecutionLedgerWriteRepository.class);
    private final AgentExecutionRecorderImpl recorder =
            new AgentExecutionRecorderImpl(readRepository, repository, mock(ToolOutputWriter.class));

    @Test
    public void nullStatusShouldBeRejectedBeforeAnyWrite() {

        // B4 把「status 非空」上提到 DTO 构造器：构建期直接拒绝，比 finishRun 静默返回更严格。
        try {
            DialogueRunFinishRecord.builder()
                    .runId(1L)
                    .requestId("req-1")
                    .status(null)
                    .build();
            fail("status=null 必须在构建期被拒绝");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("status"));
        }

        verify(readRepository, never()).queryRunByRequestId(anyString());
        verify(repository, never()).updateRunFinish(any());
    }

    @Test
    public void blankSessionIdShouldSkipSessionCounterUpdate() {
        stubRun("   ");

        recorder.finishRun(successRecord());

        verify(repository).updateRunFinish(any(DialogueRun.class));
        verify(repository, never()).updateSessionRunFinish(
                anyString(), anyInt(), any(), anyInt(), anyInt(), any());
    }

    @Test
    public void normalSessionIdShouldStillUpdateSessionCounter() {
        stubRun("session-1");

        recorder.finishRun(successRecord());

        verify(repository).updateSessionRunFinish(
                eq("session-1"),
                eq(ExecutionLedgerConstants.STATUS_SUCCESS),
                any(),
                eq(1),
                eq(0),
                any());
    }

    @Test
    public void terminalRunShouldClearProviderContinuationState() {
        stubRun("session-1");
        ProviderContinuationStateCleaner cleaner = mock(ProviderContinuationStateCleaner.class);
        AgentExecutionRecorderImpl recorderWithCleaner = new AgentExecutionRecorderImpl(
                readRepository, repository, mock(ToolOutputWriter.class),
                (TimelineProjectionWriter) null, cleaner, (BootIdProvider) null);

        recorderWithCleaner.finishRun(successRecord());

        verify(cleaner).clearByRunId(1L);
    }

    @Test
    public void waitingInputRunShouldKeepContinuationStateForResume() {
        stubRun("session-1");
        ProviderContinuationStateCleaner cleaner = mock(ProviderContinuationStateCleaner.class);
        AgentExecutionRecorderImpl recorderWithCleaner = new AgentExecutionRecorderImpl(
                readRepository, repository, mock(ToolOutputWriter.class),
                (TimelineProjectionWriter) null, cleaner, (BootIdProvider) null);

        recorderWithCleaner.finishRun(DialogueRunFinishRecord.builder()
                .runId(1L)
                .requestId("req-1")
                .status(ExecutionLedgerConstants.STATUS_WAITING_INPUT)
                .build());

        verify(cleaner, never()).clearByRunId(ArgumentMatchers.any());
    }

    private void stubRun(String sessionId) {
        DialogueRun run = DialogueRun.builder()
                .id(1L)
                .requestId("req-1")
                .sessionId(sessionId)
                .build();
        when(readRepository.queryRunByRequestId("req-1")).thenReturn(run);
        when(readRepository.queryLlmInvocationsByRunId(1L)).thenReturn(List.of());
        when(readRepository.queryToolInvocationsByRunId(1L)).thenReturn(List.of());
        when(readRepository.queryArtifactsByRunId(1L)).thenReturn(List.of());
        when(repository.updateRunFinish(any(DialogueRun.class))).thenReturn(1);
    }

    private DialogueRunFinishRecord successRecord() {
        return DialogueRunFinishRecord.builder()
                .runId(1L)
                .requestId("req-1")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .finalSummaryText("done")
                .build();
    }
}
