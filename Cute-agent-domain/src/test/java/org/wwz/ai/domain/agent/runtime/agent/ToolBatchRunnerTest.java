package org.wwz.ai.domain.agent.runtime.agent;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall;
import org.wwz.ai.domain.agent.runtime.executor.AgentExecutorSupport;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 批次 join 失败回归：无论失败原因是不是超时，都必须取消同批未完成的执行 future；
 * 工具自身抛出的 TimeoutException 不能被误当成批次截止时间。
 */
public class ToolBatchRunnerTest {

    @Test
    public void joinFailureCancelsUnfinishedSiblingExecutions() {
        AgentContext context = AgentContext.builder().requestId("req-join").build();
        BaseAgent agent = mock(BaseAgent.class);
        when(agent.getContext()).thenReturn(context);
        ToolBatchRunner runner = new ToolBatchRunner(agent);

        CompletableFuture<Void> failed = new CompletableFuture<>();
        failed.completeExceptionally(new IllegalStateException("tool handler exploded"));
        CompletableFuture<Object> pending = new CompletableFuture<>();

        runner.await(List.of(failed), List.of(pending), List.of());

        Assert.assertTrue("join 失败必须终止同批其它工具，避免后台继续产生副作用",
                pending.isCancelled());
    }

    @Test
    public void toolTimeoutDoesNotAbortBatchAsBatchDeadline() {
        AgentContext context = AgentContext.builder().requestId("req-tool-timeout").build();
        BaseAgent agent = mock(BaseAgent.class);
        when(agent.getContext()).thenReturn(context);
        ToolBatchRunner runner = new ToolBatchRunner(agent);

        CompletableFuture<Void> failed = new CompletableFuture<>();
        failed.completeExceptionally(new TimeoutException("upstream http timeout"));
        CompletableFuture<Object> pending = new CompletableFuture<>();

        runner.await(List.of(failed), List.of(pending), List.of());

        Assert.assertTrue("工具自身超时同样要终止未完成兄弟任务", pending.isCancelled());
    }

    @Test
    public void agentDispatchIsAlwaysTreatedAsLongRunning() {
        ToolCall call = new ToolCall();
        ToolCall.Function function = new ToolCall.Function();
        function.setName("Agent");
        call.setFunction(function);

        Assert.assertTrue(ToolBatchRunner.containsLongRunningTool(List.of(call)));
        Assert.assertFalse(ToolBatchRunner.containsLongRunningTool(List.of()));
    }

    @Test
    public void agentDispatchCancellationMustNotInterruptAgentLogicThread() throws Exception {
        AgentContext context = AgentContext.builder().requestId("req-agent-cancel").build();
        BaseAgent agent = mock(BaseAgent.class);
        when(agent.getContext()).thenReturn(context);
        ToolBatchRunner runner = new ToolBatchRunner(agent);

        ToolCall agentCall = new ToolCall();
        ToolCall.Function agentFunction = new ToolCall.Function();
        agentFunction.setName("Agent");
        agentCall.setFunction(agentFunction);
        ToolCall toolCall = new ToolCall();
        ToolCall.Function toolFunction = new ToolCall.Function();
        toolFunction.setName("workspace_read");
        toolCall.setFunction(toolFunction);

        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean(false);
        RecordingCancelFuture ordinaryTool = new RecordingCancelFuture();
        try {
            CompletableFuture<String> agentFuture = AgentExecutorSupport.supplyAsync(executor, "subAgentBatch", () -> {
                started.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    interrupted.set(true);
                    Thread.currentThread().interrupt();
                } finally {
                    finished.countDown();
                }
                return "finished";
            });
            Assert.assertTrue(started.await(5, TimeUnit.SECONDS));

            CompletableFuture<Void> failed = new CompletableFuture<>();
            failed.completeExceptionally(new IllegalStateException("sibling exploded"));
            runner.await(List.of(failed), List.of(agentFuture, ordinaryTool), List.of(agentCall, toolCall));

            Assert.assertTrue("Agent 工具 future 仍需取消等待", agentFuture.isCancelled());
            release.countDown();
            Assert.assertTrue(finished.await(5, TimeUnit.SECONDS));
            Assert.assertFalse("Agent 线程实际不应收到中断", interrupted.get());
            Assert.assertTrue("普通工具仍允许中断以释放阻塞资源", ordinaryTool.mayInterrupt);
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    private static final class RecordingCancelFuture extends CompletableFuture<Object> {
        private boolean mayInterrupt;

        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            this.mayInterrupt = mayInterruptIfRunning;
            return super.cancel(mayInterruptIfRunning);
        }
    }
}
