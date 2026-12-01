package org.wwz.ai.domain.agent.runtime.agent;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.ledger.AgentExecutionRecorder;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.subagent.BackgroundSubAgentExecutor;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentResult;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTaskRegistry;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionBackgroundTaskHub;

/**
 * TaskStop 后重复结算：后台任务已终态时也必须把子 run 纠正为 STOPPED。
 */
public class BackgroundSubAgentRunSettlementTest {

    @Test
    public void completedTaskPathStillCorrectsStaleChildRun() {
        SessionBackgroundTaskHub.clearAll();
        RuntimeBackgroundTaskRegistry registry = new RuntimeBackgroundTaskRegistry();
        RuntimeBackgroundTask task = registry.registerLocalAgent("desc", "general-purpose", "prompt");
        task.setStatus(RuntimeBackgroundTask.STATUS_STOPPED);
        task.setAgentId("agent-stopped");
        task.setChildSessionId("sub_agent-stopped");
        task.setChildRequestId("sub-agent-stopped-r1");
        task.setParentSessionId("parent-session");
        task.setParentRequestId("parent-request");
        task.setParentToolUseId("parent-tool-call");
        task.setRootSessionId("root-session");
        task.setEndedAtMs(System.currentTimeMillis());

        DialogueRun run = Mockito.mock(DialogueRun.class);
        Mockito.when(run.getId()).thenReturn(99L);
        Mockito.when(run.getRequestId()).thenReturn("sub-agent-stopped-r1");
        Mockito.when(run.isTerminal()).thenReturn(true);
        Mockito.when(run.getStatus()).thenReturn(ExecutionLedgerConstants.STATUS_FAILED);

        IExecutionLedgerReadRepository readRepository = Mockito.mock(IExecutionLedgerReadRepository.class);
        Mockito.when(readRepository.queryRunByRequestId("sub-agent-stopped-r1")).thenReturn(run);
        AgentExecutionRecorder recorder = Mockito.mock(AgentExecutionRecorder.class);
        CuteRuntimeDependencies dependencies = Mockito.mock(CuteRuntimeDependencies.class);

        BackgroundSubAgentExecutor.completePersistedTask(
                task,
                SubAgentResult.builder()
                        .status(SubAgentResult.STATUS_STOPPED)
                        .agentId("agent-stopped")
                        .childSessionId("sub_agent-stopped")
                        .errorMsg("用户已停止本轮执行")
                        .build(),
                dependencies,
                recorder,
                readRepository);

        ArgumentCaptor<DialogueRunFinishRecord> captor =
                ArgumentCaptor.forClass(DialogueRunFinishRecord.class);
        Mockito.verify(recorder).finishRunWithoutTimeline(captor.capture());
        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_STOPPED),
                captor.getValue().getStatus());
        Assert.assertEquals("TASK_STOP", captor.getValue().getErrorCode());
    }
}
