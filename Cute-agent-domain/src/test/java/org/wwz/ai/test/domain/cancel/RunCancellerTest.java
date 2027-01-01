package org.wwz.ai.test.domain.cancel;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.cancel.ActiveAgentRunRegistry;
import org.wwz.ai.domain.agent.runtime.cancel.CancelReason;
import org.wwz.ai.domain.agent.runtime.cancel.CancelRequest;
import org.wwz.ai.domain.agent.runtime.cancel.CancelResult;
import org.wwz.ai.domain.agent.runtime.cancel.CancelScope;
import org.wwz.ai.domain.agent.runtime.cancel.DefaultRunCanceller;
import org.wwz.ai.domain.agent.runtime.settlement.RunSettlementService;
import org.wwz.ai.domain.agent.runtime.settlement.SettlementRequest;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTaskRegistry;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 统一停止入口：取消信号 + 结算提交；且绝不中断 Agent 线程。
 */
public class RunCancellerTest {

    @Test
    public void userStopCancelsRunAndSubmitsSettlementWithReasonCode() {
        ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
        RunSettlementService settlement = mock(RunSettlementService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<RunSettlementService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(settlement);
        ActiveAgentRunRegistry.ActiveRun run = registry.begin("r1", "s1", "u1");

        DefaultRunCanceller canceller = new DefaultRunCanceller(registry, provider);
        CancelResult result = canceller.cancel(CancelRequest.builder()
                .scope(CancelScope.ROOT)
                .reason(CancelReason.USER_STOP)
                .sessionId("s1")
                .requestId("r1")
                .build());

        Assert.assertTrue(result.cancelled());
        Assert.assertTrue(run.getCancellation().isCancelled());
        ArgumentCaptor<SettlementRequest> captor = ArgumentCaptor.forClass(SettlementRequest.class);
        verify(settlement).settle(captor.capture());
        Assert.assertEquals("USER_STOP", captor.getValue().errorCode());
        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_STOPPED),
                Integer.valueOf(captor.getValue().status()));
    }

    @Test
    public void rootStopCascadesToEveryActiveRunInTheSameSessionTree() {
        ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
        RunSettlementService settlement = mock(RunSettlementService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<RunSettlementService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(settlement);

        ActiveAgentRunRegistry.ActiveRun root = registry.begin("root-r", "root-s", "u1");
        root.setAgentContext(AgentContext.builder()
                .requestId("root-r")
                .sessionId("root-s")
                .rootSessionId("root-s")
                .build());

        ActiveAgentRunRegistry.ActiveRun childA = registry.begin("child-a-r", "sub_a", "u1");
        childA.setAgentContext(AgentContext.builder()
                .requestId("child-a-r")
                .sessionId("sub_a")
                .rootSessionId("root-s")
                .build());
        ActiveAgentRunRegistry.ActiveRun childB = registry.begin("child-b-r", "sub_b", "u1");
        childB.setAgentContext(AgentContext.builder()
                .requestId("child-b-r")
                .sessionId("sub_b")
                .rootSessionId("root-s")
                .build());

        DefaultRunCanceller canceller = new DefaultRunCanceller(registry, provider);
        canceller.cancel(CancelRequest.builder()
                .scope(CancelScope.ROOT)
                .reason(CancelReason.USER_STOP)
                .sessionId("root-s")
                .requestId("root-r")
                .build());

        Assert.assertTrue(root.getCancellation().isCancelled());
        Assert.assertTrue("父 run 停止必须级联到子 run A", childA.getCancellation().isCancelled());
        Assert.assertTrue("父 run 停止必须级联到子 run B", childB.getCancellation().isCancelled());

        ArgumentCaptor<SettlementRequest> captor = ArgumentCaptor.forClass(SettlementRequest.class);
        verify(settlement, times(3)).settle(captor.capture());
        Assert.assertEquals(
                java.util.Set.of("USER_STOP", "PARENT_CANCELLED"),
                captor.getAllValues().stream().map(SettlementRequest::errorCode)
                        .collect(java.util.stream.Collectors.toSet()));
    }

    @Test
    public void taskStopSubtreeCancelsDescendantsViaAncestorsOnly() {
        ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
        RunSettlementService settlement = mock(RunSettlementService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<RunSettlementService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(settlement);
        org.wwz.ai.domain.agent.ledger.ISubagentLedgerRepository ledger =
                mock(org.wwz.ai.domain.agent.ledger.ISubagentLedgerRepository.class);
        when(ledger.descendantAgentIds("child")).thenReturn(java.util.List.of("grandchild"));
        @SuppressWarnings("unchecked")
        ObjectProvider<org.wwz.ai.domain.agent.ledger.ISubagentLedgerRepository> ledgerProvider =
                mock(ObjectProvider.class);
        when(ledgerProvider.getIfAvailable()).thenReturn(ledger);

        ActiveAgentRunRegistry.ActiveRun parent = registry.begin("parent-r", "root-s", "u1");
        ActiveAgentRunRegistry.ActiveRun child = registry.begin("child-r", "sub_child", "u1");
        ActiveAgentRunRegistry.ActiveRun grandchild =
                registry.begin("grand-r", "sub_grandchild", "u1");
        ActiveAgentRunRegistry.ActiveRun sibling = registry.begin("sib-r", "sub_sibling", "u1");

        DefaultRunCanceller canceller = new DefaultRunCanceller(registry, provider, ledgerProvider);
        canceller.cancel(CancelRequest.builder()
                .scope(CancelScope.SUBTREE)
                .reason(CancelReason.TASK_STOP)
                .sessionId("sub_child")
                .requestId("child-r")
                .agentId("child")
                .build());

        Assert.assertTrue(child.getCancellation().isCancelled());
        Assert.assertTrue("整树取消必须带上孙 Agent", grandchild.getCancellation().isCancelled());
        Assert.assertFalse("父 Agent 不受影响", parent.getCancellation().isCancelled());
        Assert.assertFalse("兄弟 Agent 不受影响", sibling.getCancellation().isCancelled());
        verify(ledger).descendantAgentIds("child");
    }

    @Test
    public void taskStopCancelsTaskTokenWithoutInterruptingAgentThread() throws Exception {
        RuntimeBackgroundTaskRegistry registry = new RuntimeBackgroundTaskRegistry();
        RuntimeBackgroundTask task = registry.registerLocalAgent("desc", "general-purpose", "prompt");
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<?> future = pool.submit(() -> {
            try {
                Thread.sleep(5_000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        task.setFuture(future);
        try {
            registry.stop(task.getId());

            Assert.assertTrue("任务级令牌必须置位，worker 才能在检查点退出",
                    task.getCancellation().isCancelled());
            Assert.assertFalse("停止不得中断 Agent 逻辑线程", future.isCancelled());
        } finally {
            pool.shutdownNow();
        }
    }
}
