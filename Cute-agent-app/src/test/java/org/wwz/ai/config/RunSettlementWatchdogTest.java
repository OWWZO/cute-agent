package org.wwz.ai.config;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.reconcile.IExecutionLedgerReconcileRepository;
import org.wwz.ai.domain.agent.ledger.reconcile.RunTaskMismatch;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.settlement.RunSettlementService;
import org.wwz.ai.domain.agent.runtime.settlement.SettlementRequest;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 窄看门狗：同 bootId 按任务终态补结算；跨 bootId 标 SERVER_RESTART。
 */
public class RunSettlementWatchdogTest {

    @Test
    public void sameBootUsesTaskStatusAndCrossBootMarksServerRestart() {
        IExecutionLedgerReconcileRepository repository = mock(IExecutionLedgerReconcileRepository.class);
        RunSettlementService settlement = mock(RunSettlementService.class);
        when(repository.queryRunsWithTerminalTask(200)).thenReturn(List.of(
                row(1L, "boot-a", "completed"),
                row(2L, "boot-a", "stopped"),
                row(3L, "boot-old", "completed")));

        RunSettlementWatchdog watchdog = new RunSettlementWatchdog(
                repository, settlement, () -> "boot-a",
                CuteRuntimeDependencies.builder().build(), mock(TaskScheduler.class));
        ReflectionTestUtils.setField(watchdog, "batchSize", 200);
        watchdog.scan();

        ArgumentCaptor<SettlementRequest> captor = ArgumentCaptor.forClass(SettlementRequest.class);
        verify(settlement, times(3)).settleNow(captor.capture());

        SettlementRequest completed = captor.getAllValues().get(0);
        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_SUCCESS),
                Integer.valueOf(completed.status()));
        Assert.assertNull(completed.errorCode());

        SettlementRequest stopped = captor.getAllValues().get(1);
        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_STOPPED),
                Integer.valueOf(stopped.status()));
        Assert.assertEquals("TASK_STOP", stopped.errorCode());
        Assert.assertTrue(stopped.replayWorkingMemory());

        SettlementRequest crossBoot = captor.getAllValues().get(2);
        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_STOPPED),
                Integer.valueOf(crossBoot.status()));
        Assert.assertEquals("SERVER_RESTART", crossBoot.errorCode());
        Assert.assertTrue(crossBoot.replayWorkingMemory());
    }

    private static RunTaskMismatch row(long runId, String bootId, String taskStatus) {
        RunTaskMismatch row = new RunTaskMismatch();
        row.setRunId(runId);
        row.setRequestId("req-" + runId);
        row.setSessionId("sub-" + runId);
        row.setBootId(bootId);
        row.setTaskId("task-" + runId);
        row.setTaskStatus(taskStatus);
        return row;
    }
}
