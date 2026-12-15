package org.wwz.ai.test.domain.subagent;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.cancel.ActiveAgentRunRegistry;
import org.wwz.ai.domain.agent.runtime.cancel.SessionControl;
import org.wwz.ai.domain.agent.runtime.subagent.BackgroundSubAgentExecutor;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentReadyGate;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentResult;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRunner;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTaskRegistry;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionAgentMailboxHub;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.AgentDispatchTool;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 后台 run 占位回归：check-then-act 之间必须原子 claim，否则并发 SendMessage 会开出两条 run。
 */
public class BackgroundSubAgentClaimTest {

    @After
    public void cleanup() {
        SessionAgentMailboxHub.clearAll();
    }

    @Test
    public void concurrentResumeSubmitsOnlyOneRun() throws Exception {
        RuntimeBackgroundTaskRegistry registry = new RuntimeBackgroundTaskRegistry();
        AgentContext parent = AgentContext.builder()
                .requestId("req-claim")
                .sessionId("sess-claim")
                .sessionControl(new SessionControl().withBackgroundTasks(registry))
                .build();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        SubAgentRunner runner = Mockito.mock(SubAgentRunner.class);
        Mockito.when(runner.run(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                        Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                        Mockito.any(), Mockito.any()))
                .thenAnswer(invocation -> {
                    SubAgentReadyGate readyGate = invocation.getArgument(10, SubAgentReadyGate.class);
                    readyGate.markReady();
                    started.countDown();
                    release.await(5, TimeUnit.SECONDS);
                    return SubAgentResult.builder()
                            .status(SubAgentResult.STATUS_COMPLETED)
                            .agentId("agent-claim")
                            .agentType("general-purpose")
                            .content("done")
                            .build();
                });

        ToolResultPayload first = submit(parent, runner, "agent-claim");
        Assert.assertEquals("async_launched", data(first).get("status"));
        Assert.assertEquals(Boolean.TRUE, data(first).get("isAsync"));
        Assert.assertEquals("agent-claim", data(first).get("backgroundTaskId"));
        Assert.assertFalse(first.getFailed());
        Assert.assertTrue(started.await(5, TimeUnit.SECONDS));

        ToolResultPayload second = submit(parent, runner, "agent-claim");
        Assert.assertEquals("第二个并发续跑不得再启动一条 run",
                Boolean.TRUE, second.getFailed());
        Assert.assertEquals("failed", data(second).get("status"));
        Assert.assertEquals("AGENT_BUSY", data(second).get("errorCode"));
        Assert.assertTrue(String.valueOf(data(second).get("error")).contains("正在启动或收尾"));

        release.countDown();
        waitUntilIdle(registry);
        Assert.assertTrue("前一次 run 收尾后必须释放占位",
                "async_launched".equals(data(submit(parent, runner, "agent-claim")).get("status")));
    }

    @Test
    public void setupFailureBeforeReadyReturnsErrorAndLeavesNoRunningTask() throws Exception {
        RuntimeBackgroundTaskRegistry registry = new RuntimeBackgroundTaskRegistry();
        AgentContext parent = AgentContext.builder()
                .requestId("req-ready-fail")
                .sessionId("sess-ready-fail")
                .sessionControl(new SessionControl().withBackgroundTasks(registry))
                .build();
        SubAgentRunner runner = Mockito.mock(SubAgentRunner.class);
        Mockito.when(runner.run(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                        Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                        Mockito.any(), Mockito.any()))
                .thenAnswer(invocation -> {
                    SubAgentReadyGate readyGate = invocation.getArgument(10, SubAgentReadyGate.class);
                    SubAgentResult failure = SubAgentResult.builder()
                            .status(SubAgentResult.STATUS_FAILED)
                            .errorCode("CHILD_SESSION_PERSIST_FAILED")
                            .errorMsg("子会话身份落库失败")
                            .build();
                    readyGate.fail(new SubAgentReadyGate.SubAgentStartFailure(failure));
                    return failure;
                });

        ToolResultPayload payload = submit(parent, runner, "agent-ready-fail");
        Assert.assertTrue(payload.getFailed());
        Assert.assertEquals("failed", data(payload).get("status"));
        Assert.assertEquals("CHILD_SESSION_PERSIST_FAILED", data(payload).get("errorCode"));
        Assert.assertTrue(String.valueOf(data(payload).get("error")).contains("落库失败"));
        Assert.assertTrue("setup 失败不得残留 running task", registry.listRunning().isEmpty());

        SubAgentRunner retryRunner = Mockito.mock(SubAgentRunner.class);
        Mockito.when(retryRunner.run(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                        Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                        Mockito.any(), Mockito.any()))
                .thenAnswer(invocation -> {
                    SubAgentReadyGate readyGate = invocation.getArgument(10, SubAgentReadyGate.class);
                    readyGate.markReady();
                    return SubAgentResult.builder()
                            .status(SubAgentResult.STATUS_COMPLETED)
                            .agentId("agent-ready-fail")
                            .agentType("general-purpose")
                            .content("retry ok")
                            .build();
                });
        ToolResultPayload retry = submit(parent, retryRunner, "agent-ready-fail");
        Assert.assertFalse("setup 失败必须释放占位，允许同一个 agentId 再次派发", retry.getFailed());
        Assert.assertEquals("async_launched", data(retry).get("status"));
        waitUntilIdle(registry);
    }

    @Test
    public void ackWaitsUntilReadyGateOpens() throws Exception {
        RuntimeBackgroundTaskRegistry registry = new RuntimeBackgroundTaskRegistry();
        AgentContext parent = AgentContext.builder()
                .requestId("req-ready-wait")
                .sessionId("sess-ready-wait")
                .sessionControl(new SessionControl().withBackgroundTasks(registry))
                .build();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        SubAgentRunner runner = Mockito.mock(SubAgentRunner.class);
        Mockito.when(runner.run(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                        Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                        Mockito.any(), Mockito.any()))
                .thenAnswer(invocation -> {
                    SubAgentReadyGate readyGate = invocation.getArgument(10, SubAgentReadyGate.class);
                    started.countDown();
                    Assert.assertTrue(release.await(5, TimeUnit.SECONDS));
                    readyGate.markReady();
                    return SubAgentResult.builder()
                            .status(SubAgentResult.STATUS_COMPLETED)
                            .agentId("agent-ready-wait")
                            .agentType("general-purpose")
                            .content("done")
                            .build();
                });

        ExecutorService caller = Executors.newSingleThreadExecutor();
        try {
            Future<ToolResultPayload> pending = caller.submit(
                    () -> submit(parent, runner, "agent-ready-wait"));
            Assert.assertTrue(started.await(5, TimeUnit.SECONDS));
            Thread.sleep(100L);
            Assert.assertFalse("子会话未就绪前不得提前返回 async_launched ACK", pending.isDone());

            release.countDown();
            ToolResultPayload ack = pending.get(5, TimeUnit.SECONDS);
            Assert.assertFalse(ack.getFailed());
            Assert.assertEquals("async_launched", data(ack).get("status"));
            Assert.assertFalse(String.valueOf(ack.getChildSessionId()).isBlank());
            waitUntilIdle(registry);
        } finally {
            release.countDown();
            caller.shutdownNow();
        }
    }

    @Test
    public void preReadyParentCancelReturnsErrorAndLeavesNoRunningTask() throws Exception {
        RuntimeBackgroundTaskRegistry registry = new RuntimeBackgroundTaskRegistry();
        org.wwz.ai.domain.agent.runtime.cancel.RunCancellation parentCancel =
                new org.wwz.ai.domain.agent.runtime.cancel.RunCancellation();
        AgentContext parent = AgentContext.builder()
                .requestId("req-ready-cancel")
                .sessionId("sess-ready-cancel")
                .sessionControl(new SessionControl().withBackgroundTasks(registry))
                .build();
        parent.control().bindCancellation(parentCancel);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        SubAgentRunner runner = Mockito.mock(SubAgentRunner.class);
        Mockito.when(runner.run(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                        Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                        Mockito.any(), Mockito.any()))
                .thenAnswer(invocation -> {
                    started.countDown();
                    release.await(5, TimeUnit.SECONDS);
                    SubAgentResult cancelled = SubAgentResult.builder()
                            .status(SubAgentResult.STATUS_FAILED)
                            .errorCode("CANCELLED_BEFORE_READY")
                            .errorMsg("子 Agent 在就绪前被停止")
                            .build();
                    invocation.getArgument(10, SubAgentReadyGate.class)
                            .fail(new SubAgentReadyGate.SubAgentStartFailure(cancelled));
                    return cancelled;
                });

        ExecutorService caller = Executors.newSingleThreadExecutor();
        try {
            Future<ToolResultPayload> pending = caller.submit(
                    () -> submit(parent, runner, "agent-ready-cancel"));
            Assert.assertTrue(started.await(5, TimeUnit.SECONDS));
            parentCancel.cancel(org.wwz.ai.domain.agent.runtime.cancel.RunCancellation.REASON_USER_STOP);

            ToolResultPayload payload = pending.get(5, TimeUnit.SECONDS);
            Assert.assertTrue(payload.getFailed());
            Assert.assertEquals("failed", data(payload).get("status"));
            Assert.assertEquals("CANCELLED_BEFORE_READY", data(payload).get("errorCode"));
            Assert.assertTrue("取消路径不得残留 running task", registry.listRunning().isEmpty());
        } finally {
            release.countDown();
            caller.shutdownNow();
        }
        waitUntilIdle(registry);
    }

    private static ToolResultPayload submit(AgentContext parent, SubAgentRunner runner, String agentId) {
        return BackgroundSubAgentExecutor.submit(parent, runner, new ActiveAgentRunRegistry(),
                "desc", "prompt", "general-purpose", agentId,
                "call-" + agentId, AgentDispatchTool.NAME);
    }

    private static Map<?, ?> data(ToolResultPayload payload) {
        Assert.assertTrue(payload.getLlmData() instanceof Map);
        return (Map<?, ?>) payload.getLlmData();
    }

    private static void waitUntilIdle(RuntimeBackgroundTaskRegistry registry) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000L;
        while (!registry.listRunning().isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20L);
        }
        Thread.sleep(100L);
    }
}
