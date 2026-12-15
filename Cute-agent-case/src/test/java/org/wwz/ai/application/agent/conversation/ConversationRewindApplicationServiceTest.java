package org.wwz.ai.application.agent.conversation;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerWriteRepository;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;

import java.util.List;
import java.util.Map;

public class ConversationRewindApplicationServiceTest {

    private final IExecutionLedgerReadRepository readRepository =
            Mockito.mock(IExecutionLedgerReadRepository.class);
    private final IExecutionLedgerWriteRepository writeRepository =
            Mockito.mock(IExecutionLedgerWriteRepository.class);
    private final ConversationRewindApplicationService service =
            new ConversationRewindApplicationService(
                    readRepository, writeRepository);

    @Test
    public void rewindsTheLatestFinishedTurn() {
        Mockito.when(writeRepository.lockSessionForRewind("s1")).thenReturn(true);
        stubRun("s1", "req-2", "turn-2", ExecutionLedgerConstants.STATUS_SUCCESS);
        stubLatest("req-2", "turn-2");
        stubTurnRuns(turnRun("req-2", "turn-2", ExecutionLedgerConstants.STATUS_SUCCESS));
        Mockito.when(writeRepository.rewindTurn("s1", "turn-2")).thenReturn(1);

        Map<String, Object> result = service.rewindLastTurn("s1", "req-2");

        Assert.assertEquals(true, result.get("rewound"));
        Assert.assertEquals("turn-2", result.get("turnId"));
        Mockito.verify(writeRepository).rewindTurn("s1", "turn-2");
    }

    @Test
    public void rejectsRunningTurn() {
        Mockito.when(writeRepository.lockSessionForRewind("s1")).thenReturn(true);
        stubRun("s1", "req-2", "turn-2", ExecutionLedgerConstants.STATUS_RUNNING);
        stubLatest("req-2", "turn-2");
        stubTurnRuns(turnRun("req-2", "turn-2", ExecutionLedgerConstants.STATUS_RUNNING));

        Assert.assertThrows(IllegalStateException.class,
                () -> service.rewindLastTurn("s1", "req-2"));
        Mockito.verify(writeRepository, Mockito.never()).rewindTurn(Mockito.any(), Mockito.any());
    }

    @Test
    public void rejectsFinishedRequestWhenSameTurnHasActiveResumedRun() {
        Mockito.when(writeRepository.lockSessionForRewind("s1")).thenReturn(true);
        stubRun("s1", "req-old", "turn-2", ExecutionLedgerConstants.STATUS_SUCCESS);
        stubLatest("req-resume", "turn-2");
        stubTurnRuns(
                turnRun("req-old", "turn-2", ExecutionLedgerConstants.STATUS_SUCCESS),
                turnRun("req-resume", "turn-2", ExecutionLedgerConstants.STATUS_RUNNING)
        );

        Assert.assertThrows(IllegalStateException.class,
                () -> service.rewindLastTurn("s1", "req-old"));
        Mockito.verify(writeRepository, Mockito.never()).rewindTurn(Mockito.any(), Mockito.any());
    }

    @Test
    public void rejectsNonLatestTurn() {
        Mockito.when(writeRepository.lockSessionForRewind("s1")).thenReturn(true);
        stubRun("s1", "req-1", "turn-1", ExecutionLedgerConstants.STATUS_SUCCESS);
        stubLatest("req-2", "turn-2");

        Assert.assertThrows(IllegalStateException.class,
                () -> service.rewindLastTurn("s1", "req-1"));
        Mockito.verify(writeRepository, Mockito.never()).rewindTurn(Mockito.any(), Mockito.any());
    }

    @Test
    public void rejectsRequestFromAnotherSession() {
        Mockito.when(writeRepository.lockSessionForRewind("s1")).thenReturn(true);
        stubRun("other", "req-2", "turn-2", ExecutionLedgerConstants.STATUS_SUCCESS);

        Assert.assertThrows(IllegalArgumentException.class,
                () -> service.rewindLastTurn("s1", "req-2"));
    }

    @Test
    public void rejectsWhenSessionLockFails() {
        Mockito.when(writeRepository.lockSessionForRewind("s1")).thenReturn(false);

        Assert.assertThrows(IllegalArgumentException.class,
                () -> service.rewindLastTurn("s1", "req-2"));
        Mockito.verifyNoInteractions(readRepository);
    }

    @Test
    public void rejectsWhenNothingWasRewound() {
        Mockito.when(writeRepository.lockSessionForRewind("s1")).thenReturn(true);
        stubRun("s1", "req-2", "turn-2", ExecutionLedgerConstants.STATUS_SUCCESS);
        stubLatest("req-2", "turn-2");
        stubTurnRuns(turnRun("req-2", "turn-2", ExecutionLedgerConstants.STATUS_SUCCESS));
        Mockito.when(writeRepository.rewindTurn("s1", "turn-2")).thenReturn(0);

        Assert.assertThrows(IllegalStateException.class,
                () -> service.rewindLastTurn("s1", "req-2"));
    }

    private void stubRun(String sessionId, String requestId, String turnId, int status) {
        Mockito.when(readRepository.queryRunSummaryByRequestId(requestId))
                .thenReturn(DialogueRun.builder()
                        .sessionId(sessionId)
                        .requestId(requestId)
                        .turnId(turnId)
                        .status(status)
                        .build());
    }

    private void stubLatest(String requestId, String turnId) {
        Mockito.when(readRepository.queryRecentRunsBySessionId("s1", 1))
                .thenReturn(List.of(DialogueRunView.builder()
                        .sessionId("s1")
                        .requestId(requestId)
                        .turnId(turnId)
                        .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                        .build()));
    }

    private DialogueRunView turnRun(String requestId, String turnId, int status) {
        return DialogueRunView.builder()
                .sessionId("s1")
                .requestId(requestId)
                .turnId(turnId)
                .status(status)
                .build();
    }

    private void stubTurnRuns(DialogueRunView... runs) {
        Mockito.when(readRepository.queryRunsByTurnId("s1", "turn-2"))
                .thenReturn(List.of(runs));
    }
}
