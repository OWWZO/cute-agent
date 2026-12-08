package org.wwz.ai.domain.agent.rag.capability;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 有界指数退避：5s → 10s → 20s → 40s → 80s → 160s → 300s 封顶。
 *
 * <p>加入小幅抖动，避免多个能力在同一时刻集中重试。</p>
 */
public final class CapabilityBackoff {

    private static final long BASE_SECONDS = 5;
    private static final long MAX_SECONDS = 300;

    private CapabilityBackoff() {
    }

    public static Duration delay(int consecutiveFailures) {
        int exponent = Math.max(0, Math.min(consecutiveFailures - 1, 6));
        long seconds = Math.min(BASE_SECONDS << exponent, MAX_SECONDS);
        long jitter = ThreadLocalRandom.current().nextLong(0, Math.max(1, seconds / 5) + 1);
        return Duration.ofSeconds(seconds + jitter);
    }
}
