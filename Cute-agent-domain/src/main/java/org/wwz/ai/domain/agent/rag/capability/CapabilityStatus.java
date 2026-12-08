package org.wwz.ai.domain.agent.rag.capability;

import java.time.Instant;

/**
 * 单个能力的运行期状态快照。
 */
public record CapabilityStatus(
        String capability,
        CapabilityState state,
        int consecutiveFailures,
        Instant lastAttemptAt,
        Instant nextRetryAt,
        String lastError
) {

    private static final int MAX_ERROR_LENGTH = 500;

    public static CapabilityStatus pending(String capability) {
        return new CapabilityStatus(
                capability, CapabilityState.DEGRADED, 0, null, null, "尚未初始化");
    }

    public static CapabilityStatus configuredOff(String capability) {
        return new CapabilityStatus(
                capability, CapabilityState.DISABLED, 0, null, null, "配置未启用");
    }

    public boolean isAvailable() {
        return state == CapabilityState.AVAILABLE;
    }

    public CapabilityStatus available(Instant now) {
        return new CapabilityStatus(
                capability, CapabilityState.AVAILABLE, 0, now, null, null);
    }

    public CapabilityStatus degraded(Throwable error, Instant now, Instant nextRetryAt) {
        return new CapabilityStatus(
                capability,
                CapabilityState.DEGRADED,
                consecutiveFailures + 1,
                now,
                nextRetryAt,
                truncate(error));
    }

    public CapabilityStatus disabled(Throwable error, Instant now) {
        return new CapabilityStatus(
                capability,
                CapabilityState.DISABLED,
                consecutiveFailures + 1,
                now,
                null,
                truncate(error));
    }

    private static String truncate(Throwable error) {
        if (error == null) {
            return null;
        }
        String message = error.getMessage();
        String text = message == null || message.isBlank()
                ? error.getClass().getSimpleName()
                : error.getClass().getSimpleName() + ": " + message;
        return text.length() <= MAX_ERROR_LENGTH
                ? text
                : text.substring(0, MAX_ERROR_LENGTH);
    }
}
