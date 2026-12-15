package org.wwz.ai.domain.agent.runtime.subagent;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 子 Agent 会话就绪闸门：只有子会话身份落库、父子身份绑定并广播 subagent_start 后才放行。
 */
public final class SubAgentReadyGate {

    public static final long DEFAULT_TIMEOUT_MS = 30_000L;

    private final CompletableFuture<Void> ready = new CompletableFuture<>();

    public void markReady() {
        ready.complete(null);
    }

    public void fail(Throwable cause) {
        ready.completeExceptionally(cause == null
                ? new SubAgentStartFailure("子 Agent 启动失败", "START_FAILED")
                : cause);
    }

    public void rejectIfUnresolved(SubAgentResult result) {
        if (ready.isDone()) {
            return;
        }
        fail(new SubAgentStartFailure(result));
    }

    public void await() throws SubAgentStartFailure, InterruptedException {
        await(DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    }

    public void await(long timeout, TimeUnit unit)
            throws SubAgentStartFailure, InterruptedException {
        try {
            ready.get(timeout, unit);
        } catch (TimeoutException e) {
            throw new SubAgentStartFailure("等待子 Agent 就绪超时", "READY_TIMEOUT", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof SubAgentStartFailure failure) {
                throw failure;
            }
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new SubAgentStartFailure(
                    cause == null ? "子 Agent 启动失败" : cause.getMessage(),
                    "START_FAILED",
                    cause);
        }
    }

    public boolean isReady() {
        return ready.isDone() && !ready.isCompletedExceptionally() && !ready.isCancelled();
    }

    public static final class SubAgentStartFailure extends RuntimeException {

        private final SubAgentResult result;
        private final String errorCode;

        public SubAgentStartFailure(SubAgentResult result) {
            super(result == null
                    ? "子 Agent 启动失败"
                    : result.getErrorMsg() == null || result.getErrorMsg().isBlank()
                    ? "子 Agent 启动失败"
                    : result.getErrorMsg());
            this.result = result;
            this.errorCode = result == null ? "START_FAILED" : result.getErrorCode();
        }

        public SubAgentStartFailure(String message, String errorCode) {
            this(message, errorCode, null);
        }

        public SubAgentStartFailure(String message, String errorCode, Throwable cause) {
            super(message == null || message.isBlank() ? "子 Agent 启动失败" : message, cause);
            this.result = null;
            this.errorCode = errorCode == null || errorCode.isBlank() ? "START_FAILED" : errorCode;
        }

        public SubAgentResult result() {
            return result;
        }

        public String errorCode() {
            return errorCode;
        }
    }
}
