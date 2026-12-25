package org.wwz.ai.test.domain.ledger;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.domain.agent.ledger.AgentExecutionRecorder;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerRunSupport;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerWriteRepository;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.ledger.impl.AgentExecutionRecorderImpl;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunStartRecord;
import org.wwz.ai.domain.agent.ledger.model.DialogueSessionUpsertRecord;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.tooloutput.ToolOutputWriter;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.command.AgentExecutionCommand;

import java.util.concurrent.atomic.AtomicLong;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * createRun 的部分失败处理：不能在落库后返回 null 又把 run 永久留在 RUNNING。
 */
public class AgentExecutionRecorderCreateRunTest {

    private final IExecutionLedgerReadRepository readRepository = mock(IExecutionLedgerReadRepository.class);
    private final IExecutionLedgerWriteRepository repository = mock(IExecutionLedgerWriteRepository.class);
    private final AgentExecutionRecorderImpl recorder =
            new AgentExecutionRecorderImpl(readRepository, repository, mock(ToolOutputWriter.class));
    private final AtomicLong nextRunId = new AtomicLong(100L);

    @Before
    public void setUp() {
        doAnswer(invocation -> {
            DialogueRun run = invocation.getArgument(0);
            run.setId(nextRunId.getAndIncrement());
            return 1;
        }).when(repository).insertRun(any());
    }

    @Test
    public void partialFailureAfterRunInsertCompensatesRunToFailed() {
        doAnswer(invocation -> {
            DialogueRun run = invocation.getArgument(0);
            run.setId(7L);
            return 1;
        }).when(repository).insertRun(any());
        doThrow(new IllegalStateException("session upsert failed"))
                .when(repository).upsertSessionOnRunStart(any());

        Long runId = recorder.createRun(DialogueRunStartRecord.builder()
                .requestId("req-1")
                .sessionId("s1")
                .queryText("问题")
                .build());

        Assert.assertNull(runId);
        ArgumentCaptor<DialogueRun> captor = ArgumentCaptor.forClass(DialogueRun.class);
        verify(repository).updateRunFinish(captor.capture());
        Assert.assertEquals(Long.valueOf(7L), captor.getValue().getId());
        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_FAILED),
                captor.getValue().getStatus());
        Assert.assertNotNull(captor.getValue().getFinishedAt());
    }

    @Test
    public void blankSessionIdSkipsLedgerInsteadOfWritingNullKeyedSession() {
        Long runId = recorder.createRun(DialogueRunStartRecord.builder()
                .requestId("req-2")
                .sessionId(" ")
                .build());

        Assert.assertNull(runId);
        verify(repository, never()).insertRun(any());
        verify(repository, never()).upsertSessionOnRunStart(any());
    }

    @Test
    public void sessionHeadReadFailureHappensBeforeRunInsert() {
        doThrow(new IllegalStateException("read failed"))
                .when(repository).querySessionBySessionId(any());

        Long runId = recorder.createRun(DialogueRunStartRecord.builder()
                .requestId("req-3")
                .sessionId("s3")
                .build());

        Assert.assertNull(runId);
        verify(repository, never()).insertRun(any());
        verify(repository, never()).updateRunFinish(any());
    }

    @Test
    public void acceptedRunIsReusedInsteadOfInsertingAgain() {
        DialogueRun accepted = DialogueRun.builder()
                .id(11L)
                .requestId("req-4")
                .sessionId("s4")
                .build();
        when(readRepository.queryRunByRequestId("req-4")).thenReturn(accepted);

        Long runId = recorder.createRun(DialogueRunStartRecord.builder()
                .requestId("req-4")
                .sessionId("s4")
                .queryText("问题")
                .build());

        Assert.assertEquals(Long.valueOf(11L), runId);
        verify(repository, never()).insertRun(any());
        verify(repository, never()).upsertSessionOnRunStart(any());
    }

    @Test
    public void sameRequestIdInAnotherSessionIsRejected() {
        when(readRepository.queryRunByRequestId("req-5")).thenReturn(DialogueRun.builder()
                .id(12L)
                .requestId("req-5")
                .sessionId("other")
                .build());

        Long runId = recorder.createRun(DialogueRunStartRecord.builder()
                .requestId("req-5")
                .sessionId("s5")
                .build());

        Assert.assertNull(runId);
        verify(repository, never()).insertRun(any());
        verify(repository, never()).upsertSessionOnRunStart(any());
    }

    @Test
    public void firstRunWritesFirstInputTitle() {
        when(repository.querySessionBySessionId("s6")).thenReturn(null);

        recorder.createRun(DialogueRunStartRecord.builder()
                .requestId("req-6")
                .sessionId("s6")
                .queryText("帮我分析订单接口超时问题")
                .build());

        ArgumentCaptor<DialogueSessionUpsertRecord> captor =
                ArgumentCaptor.forClass(DialogueSessionUpsertRecord.class);
        verify(repository).upsertSessionOnRunStart(captor.capture());
        Assert.assertEquals("帮我分析订单接口超时问题", captor.getValue().getTitle());
        Assert.assertEquals("first_input", captor.getValue().getTitleSource());
    }

    @Test
    public void laterRunKeepsCustomTitleAndSource() {
        when(repository.querySessionBySessionId("s7")).thenReturn(DialogueSession.builder()
                .sessionId("s7")
                .title("我的标题")
                .titleSource("custom")
                .latestQueryText("旧问题")
                .build());

        recorder.createRun(DialogueRunStartRecord.builder()
                .requestId("req-7")
                .sessionId("s7")
                .queryText("新问题")
                .build());

        ArgumentCaptor<DialogueSessionUpsertRecord> captor =
                ArgumentCaptor.forClass(DialogueSessionUpsertRecord.class);
        verify(repository).upsertSessionOnRunStart(captor.capture());
        Assert.assertEquals("我的标题", captor.getValue().getTitle());
        Assert.assertEquals("custom", captor.getValue().getTitleSource());
        Assert.assertEquals("新问题", captor.getValue().getLatestQueryText());
    }

    @Test
    public void laterRunKeepsDelegatedTitleAndSource() {
        when(repository.querySessionBySessionId("s8")).thenReturn(DialogueSession.builder()
                .sessionId("s8")
                .title("探索前端")
                .titleSource("delegated")
                .latestQueryText("你是前端专家，请调研…")
                .build());

        recorder.createRun(DialogueRunStartRecord.builder()
                .requestId("req-8")
                .sessionId("s8")
                .queryText("你是前端专家，请调研…")
                .build());

        ArgumentCaptor<DialogueSessionUpsertRecord> captor =
                ArgumentCaptor.forClass(DialogueSessionUpsertRecord.class);
        verify(repository).upsertSessionOnRunStart(captor.capture());
        Assert.assertEquals("探索前端", captor.getValue().getTitle());
        Assert.assertEquals("delegated", captor.getValue().getTitleSource());
    }

    @Test
    public void backgroundWakeDoesNotOverwriteLatestQueryPreview() {
        when(repository.querySessionBySessionId("s9")).thenReturn(DialogueSession.builder()
                .sessionId("s9")
                .title("订单排查")
                .titleSource("custom")
                .latestQueryText("订单为什么超时")
                .build());

        recorder.createRun(DialogueRunStartRecord.builder()
                .requestId("req-9")
                .sessionId("s9")
                .queryText(ExecutionLedgerConstants.BACKGROUND_WAKE_DISPLAY_QUERY)
                .triggerSource(ExecutionLedgerConstants.TRIGGER_SOURCE_BACKGROUND_TASK)
                .build());

        ArgumentCaptor<DialogueSessionUpsertRecord> captor =
                ArgumentCaptor.forClass(DialogueSessionUpsertRecord.class);
        verify(repository).upsertSessionOnRunStart(captor.capture());
        Assert.assertEquals("订单为什么超时", captor.getValue().getLatestQueryText());
    }

    @Test
    public void insertWithoutGeneratedIdAndLookupReturnsNullFailsWithoutCompensation() {
        doAnswer(invocation -> {
            DialogueRun run = invocation.getArgument(0);
            run.setId(null);
            return 1;
        }).when(repository).insertRun(any());
        when(readRepository.queryRunByRequestId("req-10")).thenReturn(null);

        Long runId = recorder.createRun(DialogueRunStartRecord.builder()
                .requestId("req-10")
                .sessionId("s10")
                .queryText("问题")
                .build());

        Assert.assertNull(runId);
        verify(repository, never()).upsertSessionOnRunStart(any());
        verify(repository, never()).updateRunFinish(any());
    }

    @Test
    public void insertWithoutGeneratedIdLooksUpPersistedRunAndCountsOnce() {
        doAnswer(invocation -> {
            DialogueRun run = invocation.getArgument(0);
            run.setId(null);
            return 1;
        }).when(repository).insertRun(any());
        when(readRepository.queryRunByRequestId("req-11")).thenReturn(null, DialogueRun.builder()
                .id(21L)
                .requestId("req-11")
                .sessionId("s11")
                .build());

        Long runId = recorder.createRun(DialogueRunStartRecord.builder()
                .requestId("req-11")
                .sessionId("s11")
                .build());

        Assert.assertEquals(Long.valueOf(21L), runId);
        verify(repository).upsertSessionOnRunStart(any());
    }

    @Test
    public void concurrentDuplicateInsertReusesSameSessionRunWithoutCountingAgain() {
        doThrow(new IllegalStateException("duplicate key"))
                .when(repository).insertRun(any());
        when(readRepository.queryRunByRequestId("req-12")).thenReturn(null, DialogueRun.builder()
                .id(22L)
                .requestId("req-12")
                .sessionId("s12")
                .build());

        Long runId = recorder.createRun(DialogueRunStartRecord.builder()
                .requestId("req-12")
                .sessionId("s12")
                .build());

        Assert.assertEquals(Long.valueOf(22L), runId);
        verify(repository, never()).upsertSessionOnRunStart(any());
    }

    @Test
    public void initializeRunBindsPrebuiltRunWithoutCreatingAgain() {
        AgentExecutionRecorder ledger = mock(AgentExecutionRecorder.class);
        when(ledger.queryRunById(88L)).thenReturn(DialogueRun.builder()
                .id(88L)
                .requestId("req-prebuilt")
                .sessionId("s-prebuilt")
                .build());
        AgentContext context = AgentContext.builder()
                .requestId("req-prebuilt")
                .sessionId("s-prebuilt")
                .executionRecorder(ledger)
                .build();
        AgentExecutionCommand request = AgentExecutionCommand.builder()
                .requestId("req-prebuilt")
                .sessionId("s-prebuilt")
                .ledgerRunId(88L)
                .build();

        ExecutionLedgerRunSupport.initializeRun(ledger, context, request, "react");

        Assert.assertEquals(Long.valueOf(88L), context.getAgentRunState().getRunId());
        verify(ledger, never()).createRun(any());
    }

    @Test
    public void initializeRunRejectsMismatchedPrebuiltIdentity() {
        AgentExecutionRecorder ledger = mock(AgentExecutionRecorder.class);
        when(ledger.queryRunById(89L)).thenReturn(DialogueRun.builder()
                .id(89L)
                .requestId("other-request")
                .sessionId("s-prebuilt")
                .build());
        AgentContext context = AgentContext.builder()
                .requestId("req-prebuilt")
                .sessionId("s-prebuilt")
                .executionRecorder(ledger)
                .build();
        AgentExecutionCommand request = AgentExecutionCommand.builder()
                .requestId("req-prebuilt")
                .sessionId("s-prebuilt")
                .ledgerRunId(89L)
                .build();

        Assert.assertThrows(IllegalStateException.class,
                () -> ExecutionLedgerRunSupport.initializeRun(ledger, context, request, "react"));
        Assert.assertFalse(context.hasActiveLedgerRun());
        verify(ledger, never()).createRun(any());
    }

    @Test
    public void initializeRunCreatesOnceWhenNoPrebuiltId() {
        AgentExecutionRecorder ledger = mock(AgentExecutionRecorder.class);
        when(ledger.createRun(any())).thenReturn(99L);
        AgentContext context = AgentContext.builder()
                .requestId("req-create")
                .sessionId("s-create")
                .executionRecorder(ledger)
                .build();
        AgentExecutionCommand request = AgentExecutionCommand.builder()
                .requestId("req-create")
                .sessionId("s-create")
                .build();

        ExecutionLedgerRunSupport.initializeRun(ledger, context, request, "react");

        Assert.assertEquals(Long.valueOf(99L), context.getAgentRunState().getRunId());
        verify(ledger).createRun(any());
    }

    @Test
    public void initializeRunFailsWhenCreatorReturnsNull() {
        AgentExecutionRecorder ledger = mock(AgentExecutionRecorder.class);
        when(ledger.createRun(any())).thenReturn(null);
        AgentContext context = AgentContext.builder()
                .requestId("req-create-fail")
                .sessionId("s-create-fail")
                .executionRecorder(ledger)
                .build();
        AgentExecutionCommand request = AgentExecutionCommand.builder()
                .requestId("req-create-fail")
                .sessionId("s-create-fail")
                .build();

        Assert.assertThrows(IllegalStateException.class,
                () -> ExecutionLedgerRunSupport.initializeRun(ledger, context, request, "react"));
        Assert.assertFalse(context.hasActiveLedgerRun());
    }
}
