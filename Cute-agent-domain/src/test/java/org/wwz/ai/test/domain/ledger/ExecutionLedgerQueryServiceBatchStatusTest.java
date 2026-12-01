package org.wwz.ai.test.domain.ledger;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.entity.LlmInvocation;
import org.wwz.ai.domain.agent.ledger.impl.ExecutionLedgerQueryServiceImpl;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.ledger.model.LatestRunSnapshot;
import org.wwz.ai.domain.agent.ledger.tooloutput.ToolOutputReader;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

public class ExecutionLedgerQueryServiceBatchStatusTest {

    private final IExecutionLedgerReadRepository repository =
            Mockito.mock(IExecutionLedgerReadRepository.class);
    private final ExecutionLedgerQueryServiceImpl service =
            new ExecutionLedgerQueryServiceImpl(repository, Mockito.mock(ToolOutputReader.class));

    @Test
    public void statusAndErrorCodeUseOneBatchRunQuery() {
        List<DialogueRunView> latestRuns = List.of(
                DialogueRunView.builder().id(11L).sessionId("s1").status(1).errorCode(null).build(),
                DialogueRunView.builder().id(22L).sessionId("s2").status(2).errorCode("MODEL_FAILED").build()
        );
        Mockito.when(repository.queryLatestRunsBySessionIds(List.of("s1", "s2")))
                .thenReturn(latestRuns);

        Assert.assertEquals(Map.of("s1", 1, "s2", 2),
                service.queryLatestRunStatusBySessionIds(List.of("s1", "s2", "s1")));
        Map<String, String> expectedErrorCodes = new LinkedHashMap<>();
        expectedErrorCodes.put("s1", null);
        expectedErrorCodes.put("s2", "MODEL_FAILED");
        Assert.assertEquals(expectedErrorCodes,
                service.queryLatestRunErrorCodeBySessionIds(List.of("s1", "s2")));
        Mockito.verify(repository, Mockito.times(2)).queryLatestRunsBySessionIds(List.of("s1", "s2"));
        Mockito.verify(repository, Mockito.never()).queryRecentRunsBySessionId(Mockito.anyString(), Mockito.anyInt());
    }

    @Test
    public void failureStageUsesBatchRunsAndBatchInvocations() {
        Mockito.when(repository.queryLatestRunsBySessionIds(List.of("s1", "s2")))
                .thenReturn(List.of(
                        DialogueRunView.builder().id(11L).sessionId("s1").build(),
                        DialogueRunView.builder().id(22L).sessionId("s2").build()
                ));
        Mockito.when(repository.queryLlmInvocationsByRunIds(List.of(11L, 22L)))
                .thenReturn(List.of(
                        LlmInvocation.builder().runId(11L).invocationSeq(1).failureStage("BEFORE_FIRST_TOKEN").build(),
                        LlmInvocation.builder().runId(11L).invocationSeq(2).failureStage("AFTER_FIRST_TOKEN").build(),
                        LlmInvocation.builder().runId(22L).invocationSeq(1).failureStage(null).build()
                ));

        Assert.assertEquals(Map.of("s1", "AFTER_FIRST_TOKEN"),
                service.queryLatestFailureStageBySessionIds(List.of("s1", "s2")));
        Mockito.verify(repository).queryLatestRunsBySessionIds(List.of("s1", "s2"));
        Mockito.verify(repository).queryLlmInvocationsByRunIds(List.of(11L, 22L));
        Mockito.verify(repository, Mockito.never()).queryRecentRunsBySessionId(Mockito.anyString(), Mockito.anyInt());
        Mockito.verify(repository, Mockito.never()).queryLlmInvocationsByRunId(Mockito.anyLong());
    }

    @Test
    public void snapshotsReadLatestRunsOnlyOnce() {
        Mockito.when(repository.queryLatestRunsBySessionIds(List.of("s1", "s2")))
                .thenReturn(List.of(
                        DialogueRunView.builder()
                                .id(11L).sessionId("s1").status(2).errorCode("MODEL_FAILED").build(),
                        DialogueRunView.builder()
                                .id(22L).sessionId("s2").status(1).errorCode(null).build()
                ));
        Mockito.when(repository.queryLlmInvocationsByRunIds(List.of(11L, 22L)))
                .thenReturn(List.of(
                        LlmInvocation.builder()
                                .runId(11L).invocationSeq(1).failureStage("BEFORE_FIRST_TOKEN").build()
                ));

        Map<String, LatestRunSnapshot> snapshots =
                service.queryLatestRunSnapshots(List.of("s1", "s2"));

        Assert.assertEquals(
                new LatestRunSnapshot(2, "MODEL_FAILED", "BEFORE_FIRST_TOKEN"),
                snapshots.get("s1"));
        Assert.assertEquals(new LatestRunSnapshot(1, null, null), snapshots.get("s2"));
        // 整个会话树请求只允许一次 latest-run 查询，而不是状态/错误码/阶段各查一次。
        Mockito.verify(repository, Mockito.times(1))
                .queryLatestRunsBySessionIds(List.of("s1", "s2"));
    }
}
