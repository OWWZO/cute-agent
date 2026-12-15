package org.wwz.ai.domain.agent.runtime.agent;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.ledger.AgentExecutionRecorder;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.model.AgentRunState;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.cancel.ActiveAgentRunRegistry;
import org.wwz.ai.domain.agent.runtime.cancel.SessionControl;
import org.wwz.ai.domain.agent.runtime.subagent.BackgroundSubAgentExecutor;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentReadyGate;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentResult;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRunner;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTaskRegistry;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionAgentMailboxHub;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionBackgroundTaskHub;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.AgentDispatchTool;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * TaskStop 回归：不中断 Agent 线程；结算只收敛任务与子 run，不覆盖父工具调用行。
 */
public class BackgroundSubAgentCancelledSettlementTest {

    private static final String TOOL_CALL_ID = "call-cancelled";
    private static final long TOOL_INVOCATION_ID = 777L;

    @After
    public void cleanup() {
        SessionAgentMailboxHub.clearAll();
        SessionBackgroundTaskHub.clearAll();
    }

    @Test
    public void taskStopDoesNotInterruptAndSettlementClosesChildRunOnly() throws Exception {
        AgentExecutionRecorder recorder = Mockito.mock(AgentExecutionRecorder.class);
        AgentRunState runState = AgentRunState.builder().runId(42L).build();
        runState.bindToolInvocationIds(Map.of(TOOL_CALL_ID, TOOL_INVOCATION_ID));
        RuntimeBackgroundTaskRegistry registry =
                SessionBackgroundTaskHub.getOrCreate("sess-cancel-settle", null);
        AgentContext parent = AgentContext.builder()
                .requestId("req-cancel-settle")
                .sessionId("sess-cancel-settle")
                .executionRecorder(recorder)
                .agentRunState(runState)
                .sessionControl(new SessionControl().withBackgroundTasks(registry))
                .build();

        CountDownLatch started = new CountDownLatch(1);
        SubAgentRunner runner = Mockito.mock(SubAgentRunner.class);
        Mockito.when(runner.run(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                        Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                        Mockito.any(), Mockito.any()))
                .thenAnswer(invocation -> {
                    SubAgentReadyGate readyGate = invocation.getArgument(10, SubAgentReadyGate.class);
                    readyGate.markReady();
                    started.countDown();
                    Thread.sleep(10_000L);
                    return SubAgentResult.builder()
                            .status(SubAgentResult.STATUS_COMPLETED)
                            .agentId("agent-cancelled")
                            .build();
                });

        ToolResultPayload ack = BackgroundSubAgentExecutor.submit(parent, runner,
                new ActiveAgentRunRegistry(), "desc", "prompt", "general-purpose",
                "agent-cancelled", TOOL_CALL_ID, AgentDispatchTool.NAME);
        Assert.assertEquals("async_launched", ((Map<?, ?>) ack.getLlmData()).get("status"));
        Assert.assertEquals(Boolean.TRUE, ((Map<?, ?>) ack.getLlmData()).get("isAsync"));
        Assert.assertFalse(ack.getFailed());
        Assert.assertTrue(started.await(5, TimeUnit.SECONDS));

        RuntimeBackgroundTask task = registry.findLatestByAgentId("agent-cancelled").orElseThrow();
        registry.stop(task.getId());

        Assert.assertTrue("任务级令牌必须置位", task.getCancellation().isCancelled());
        Assert.assertFalse("停止不得中断 Agent 线程",
                task.getFuture() != null && task.getFuture().isCancelled());

        IExecutionLedgerReadRepository readRepository = Mockito.mock(IExecutionLedgerReadRepository.class);
        String childRequestId = task.getChildRequestId();
        Mockito.when(readRepository.queryRunByRequestId(childRequestId))
                .thenReturn(DialogueRun.builder().id(43L).requestId(childRequestId)
                        .sessionId(task.getChildSessionId())
                        .status(ExecutionLedgerConstants.STATUS_RUNNING)
                        .build());

        BackgroundSubAgentExecutor.notifyTerminalTask(task.getId(), "sess-cancel-settle",
                CuteRuntimeDependencies.builder().build(), recorder, readRepository);

        ArgumentCaptor<DialogueRunFinishRecord> captor =
                ArgumentCaptor.forClass(DialogueRunFinishRecord.class);
        Mockito.verify(recorder, Mockito.timeout(3_000).times(1))
                .finishRun(captor.capture());
        DialogueRunFinishRecord settlement = captor.getValue();
        Assert.assertEquals(Long.valueOf(43L), settlement.getRunId());
        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_STOPPED), settlement.getStatus());
        Assert.assertEquals("TASK_STOP", settlement.getErrorCode());
        Assert.assertNotNull(settlement.getFinishedAt());
        Mockito.verify(recorder, Mockito.never()).finishToolInvocation(Mockito.any());
    }
}
