package org.wwz.ai.domain.agent.runtime.agent;

import lombok.extern.slf4j.Slf4j;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall;
import org.wwz.ai.domain.agent.runtime.executor.AgentExecutorSupport;
import org.wwz.ai.domain.agent.runtime.tool.common.AgentDispatchTool;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/**
 * 工具批次的并发调度与收口：线程池选择、超时、取消、中断。
 * <p>
 * 只负责「等」，不决定每个工具成功与否——单工具结果由调用方在 future 的 handle 里写回。
 */
@Slf4j
final class ToolBatchRunner {

    private static final long CANCEL_POLL_INTERVAL_MILLIS = 100L;
    private static final long DEFAULT_TIMEOUT_SECONDS = 600L;

    private final BaseAgent agent;

    ToolBatchRunner(BaseAgent agent) {
        this.agent = agent;
    }

    Executor executorFor(ToolCall toolCall) {
        if (isAgentDispatchTool(toolCall)) {
            return resolveExecutor(CuteRuntimeDependencies::requireTaskExecutor);
        }
        return resolveExecutor(CuteRuntimeDependencies::requireToolExecutor);
    }

    boolean isAgentDispatchTool(ToolCall toolCall) {
        return toolCall != null
                && toolCall.getFunction() != null
                && AgentDispatchTool.NAME.equals(toolCall.getFunction().getName());
    }

    /**
     * 阻塞等待整批完成；期间按固定间隔检查取消信号与截止时间。
     * <p>
     * 超时或取消都会 cancel 未完成的 execution future，让线程池尽快回收。
     */
    void await(List<CompletableFuture<Void>> futures,
               List<CompletableFuture<?>> executionFutures,
               List<ToolCall> commands) {
        if (futures == null || futures.isEmpty()) {
            return;
        }
        CompletableFuture<Void> all = CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]));
        // Agent 是可运行数小时的子任务，必须等到底，不能套用父工具批次超时。
        long timeoutSeconds = containsLongRunningTool(commands) ? 0L : resolveToolBatchTimeoutSeconds();
        AgentContext context = agent.getContext();
        long deadlineNanos = timeoutSeconds > 0L
                ? System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
                : Long.MAX_VALUE;
        try {
            while (true) {
                if (context != null && context.isRunCancelled()) {
                    log.info("{} tool batch cancelled, cancelling unfinished tools", context.getRequestId());
                    cancelAll(executionFutures, commands);
                    return;
                }

                long waitNanos = TimeUnit.MILLISECONDS.toNanos(CANCEL_POLL_INTERVAL_MILLIS);
                if (deadlineNanos != Long.MAX_VALUE) {
                    long remainingNanos = deadlineNanos - System.nanoTime();
                    if (remainingNanos <= 0L) {
                        log.error("{} tool batch timed out after {}s", requestId(), timeoutSeconds);
                        cancelAll(executionFutures, commands);
                        return;
                    }
                    waitNanos = Math.min(waitNanos, remainingNanos);
                }

                try {
                    all.get(waitNanos, TimeUnit.NANOSECONDS);
                    return;
                } catch (TimeoutException ignored) {
                    // Recheck cancellation and the original batch deadline.
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("{} tool batch interrupted, cancelling unfinished tools", requestId());
            cancelAll(executionFutures, commands);
        } catch (ExecutionException e) {
            Throwable root = unwrap(e.getCause());
            // 批次截止时间由上面的 polling 分支负责；这里的 TimeoutException 来自工具/HTTP 自身，
            // 不能当成批次超时，也不影响「join 失败必须终止同批未完成工具」。
            if (root instanceof TimeoutException) {
                log.error("{} tool execution timed out; cancelling unfinished siblings", requestId(), root);
            } else {
                log.error("{} tool batch join failed; cancelling unfinished siblings", requestId(), root);
            }
            cancelAll(executionFutures, commands);
        }
    }

    /** 剥离 CompletionException 包装，拿到真实异常。 */
    static Throwable unwrap(Throwable error) {
        Throwable current = error;
        while (current instanceof CompletionException && current.getCause() != null) {
            current = current.getCause();
        }
        return current == null ? error : current;
    }

    static boolean isCancellation(Throwable error) {
        return unwrap(error) instanceof CancellationException;
    }

    private void cancelAll(List<CompletableFuture<?>> executionFutures,
                           List<ToolCall> commands) {
        if (executionFutures == null) {
            return;
        }
        for (int index = 0; index < executionFutures.size(); index++) {
            CompletableFuture<?> executionFuture = executionFutures.get(index);
            if (executionFuture == null || executionFuture.isDone()) {
                continue;
            }
            boolean agentDispatch = commands != null
                    && index < commands.size()
                    && isAgentDispatchTool(commands.get(index));
            // 停止是“喊话 + 关火 + 记账”，不是中断 Agent 逻辑线程：
            // 子 Agent 由父取消令牌在检查点自行退出并完成 JDBC 收尾；
            // 普通工具仍允许中断，以尽快释放阻塞中的网络/沙箱等待。
            executionFuture.cancel(!agentDispatch);
        }
    }

    static boolean containsLongRunningTool(List<ToolCall> commands) {
        if (commands == null) {
            return false;
        }
        for (ToolCall command : commands) {
            if (command == null || command.getFunction() == null) {
                continue;
            }
            String name = command.getFunction().getName();
            if (AgentDispatchTool.NAME.equals(name)) {
                return true;
            }
        }
        return false;
    }

    private long resolveToolBatchTimeoutSeconds() {
        AgentContext context = agent.getContext();
        if (context == null || context.getRuntimeDependencies() == null) {
            return DEFAULT_TIMEOUT_SECONDS;
        }
        return context.getRuntimeDependencies().resolveToolBatchTimeoutSeconds();
    }

    private Executor resolveExecutor(Function<CuteRuntimeDependencies, Executor> picker) {
        AgentContext context = agent.getContext();
        if (context == null || context.getRuntimeDependencies() == null) {
            return Runnable::run;
        }
        return picker.apply(context.getRuntimeDependencies());
    }

    private String requestId() {
        AgentContext context = agent.getContext();
        return context == null ? "-" : context.getRequestId();
    }
}
