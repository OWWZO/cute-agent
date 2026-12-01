package org.wwz.ai.test.domain;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tool.access.ToolAccessPolicy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ToolAccessPolicyTest {

    @Test
    public void sameWebFetchUrlIsNotLimitedByAttemptCount() {
        ToolAccessPolicy policy = new ToolAccessPolicy();

        assertTrue(policy.beforeWebFetch("https://example.com/a#top").allowed());
        assertTrue(policy.beforeWebFetch("https://example.com/a").allowed());
        assertTrue(policy.beforeWebFetch("https://example.com/a").allowed());
    }

    @Test
    public void consecutiveNetworkFailuresOpenCircuitForTheRun() {
        MutableClock clock = new MutableClock();
        ToolAccessPolicy policy = new ToolAccessPolicy(clock);

        assertTrue(policy.beforeWebFetch("https://raw.githubusercontent.com/a").allowed());
        policy.recordWebFetchFailure("https://raw.githubusercontent.com/a", true);
        policy.recordWebFetchFailure("https://raw.githubusercontent.com/b", true);
        assertFalse(policy.isWebFetchCircuitOpen("https://raw.githubusercontent.com/c"));

        policy.recordWebFetchFailure("https://raw.githubusercontent.com/b", true);
        assertTrue(policy.isWebFetchCircuitOpen("https://raw.githubusercontent.com/c"));

        ToolAccessPolicy.WebFetchDecision denied =
                policy.beforeWebFetch("https://raw.githubusercontent.com/c");
        assertFalse(denied.allowed());
        assertEquals("origin_circuit_open", denied.reason());
        assertEquals(ToolAccessPolicy.CircuitState.OPEN, denied.circuitState());
        assertTrue(denied.retryAfterMs() > 0);
    }

    @Test
    public void successfulFetchResetsConsecutiveNetworkFailureCount() {
        ToolAccessPolicy policy = new ToolAccessPolicy();

        policy.recordWebFetchFailure("https://example.com/a", true);
        policy.recordWebFetchSuccess("https://example.com/a");
        policy.recordWebFetchFailure("https://example.com/a", true);

        assertFalse(policy.isWebFetchCircuitOpen("https://example.com/a"));
        assertEquals(1, policy.getConsecutiveNetworkFailures("https://example.com/a"));
    }

    @Test
    public void successfulFetchClosesAnOpenCircuit() {
        MutableClock clock = new MutableClock();
        ToolAccessPolicy policy = new ToolAccessPolicy(clock);
        String url = "https://example.com/a";

        policy.recordWebFetchFailure(url, true);
        policy.recordWebFetchFailure(url, true);
        policy.recordWebFetchFailure(url, true);
        assertTrue(policy.isWebFetchCircuitOpen(url));

        clock.advance(ToolAccessPolicy.INITIAL_COOLDOWN_MILLIS);
        assertTrue(policy.beforeWebFetch(url).allowed());
        policy.recordWebFetchSuccess(url);

        assertFalse(policy.isWebFetchCircuitOpen(url));
        assertEquals(0, policy.getConsecutiveNetworkFailures(url));
    }

    @Test
    public void nonNetworkFailureBreaksTheConsecutiveFailureChain() {
        ToolAccessPolicy policy = new ToolAccessPolicy();

        policy.recordWebFetchFailure("https://example.com/a", true);
        policy.recordWebFetchFailure("https://example.com/a", false);
        policy.recordWebFetchFailure("https://example.com/a", true);

        assertFalse(policy.isWebFetchCircuitOpen("https://example.com/a"));
        assertEquals(1, policy.getConsecutiveNetworkFailures("https://example.com/a"));
    }

    @Test
    public void differentUrlsAreNotCountedByAccessPolicy() {
        ToolAccessPolicy policy = new ToolAccessPolicy();

        assertTrue(policy.beforeWebFetch("http://example.com:8080/doc").allowed());
        assertTrue(policy.beforeWebFetch("http://example.com:8080/doc").allowed());
        assertTrue(policy.beforeWebFetch("http://example.com:8080/doc").allowed());
        assertTrue(policy.beforeWebFetch("http://example.com:9090/doc").allowed());
    }

    @Test
    public void webFetchCircuitHintPointsToLocalWorkspace() {
        MutableClock clock = new MutableClock();
        ToolAccessPolicy policy = new ToolAccessPolicy(clock);
        String url = "https://example.com/circuit";
        policy.recordWebFetchFailure(url, true);
        policy.recordWebFetchFailure(url, true);
        policy.recordWebFetchFailure(url, true);

        ToolAccessPolicy.WebFetchDecision denied =
                policy.beforeWebFetch(url);

        assertFalse(denied.allowed());
        assertTrue(denied.hint(), denied.hint().contains("本地工作区"));
        assertFalse(denied.hint(), denied.hint().contains("WebSearch"));
    }

    @Test
    public void originFailuresDoNotLeakAcrossSites() {
        MutableClock clock = new MutableClock();
        ToolAccessPolicy policy = new ToolAccessPolicy(clock);
        String raw = "https://raw.githubusercontent.com/a/README.md";

        policy.recordWebFetchFailure(raw, true);
        policy.recordWebFetchFailure(raw + "?x=1", true);
        policy.recordWebFetchFailure(raw + "#top", true);

        assertTrue(policy.isWebFetchCircuitOpen(raw));
        assertFalse(policy.beforeWebFetch(raw + "?x=2").allowed());
        assertTrue(policy.beforeWebFetch("https://huggingface.co/api/models/x").allowed());
    }

    @Test
    public void differentPortsAreDifferentOrigins() {
        ToolAccessPolicy policy = new ToolAccessPolicy();

        policy.recordWebFetchFailure("http://example.com:8080/a", true);
        policy.recordWebFetchFailure("http://example.com:8080/b", true);
        policy.recordWebFetchFailure("http://example.com:8080/c", true);

        assertTrue(policy.isWebFetchCircuitOpen("http://example.com:8080/d"));
        assertFalse(policy.beforeWebFetch("http://example.com:8080/d").allowed());
        assertFalse(policy.isWebFetchCircuitOpen("http://example.com:9090/d"));
    }

    @Test
    public void cooldownAllowsOnlyOneHalfOpenProbe() {
        MutableClock clock = new MutableClock();
        ToolAccessPolicy policy = new ToolAccessPolicy(clock);
        String url = "https://example.com/half-open";
        for (int i = 0; i < ToolAccessPolicy.NETWORK_CIRCUIT_FAILURE_THRESHOLD; i++) {
            policy.recordWebFetchFailure(url, true);
        }

        clock.advance(ToolAccessPolicy.INITIAL_COOLDOWN_MILLIS);
        ToolAccessPolicy.WebFetchDecision probe = policy.beforeWebFetch(url);
        ToolAccessPolicy.WebFetchDecision concurrent = policy.beforeWebFetch(url);

        assertTrue(probe.allowed());
        assertEquals(ToolAccessPolicy.CircuitState.HALF_OPEN, probe.circuitState());
        assertFalse(concurrent.allowed());
        assertEquals("origin_probe_in_progress", concurrent.reason());
    }

    @Test
    public void halfOpenFailureReopensWithLongerCooldown() {
        MutableClock clock = new MutableClock();
        ToolAccessPolicy policy = new ToolAccessPolicy(clock);
        String url = "https://example.com/probe-fail";
        for (int i = 0; i < ToolAccessPolicy.NETWORK_CIRCUIT_FAILURE_THRESHOLD; i++) {
            policy.recordWebFetchFailure(url, true);
        }

        clock.advance(ToolAccessPolicy.INITIAL_COOLDOWN_MILLIS);
        assertTrue(policy.beforeWebFetch(url).allowed());
        policy.recordWebFetchFailure(url, true);

        ToolAccessPolicy.WebFetchDecision denied = policy.beforeWebFetch(url);
        assertFalse(denied.allowed());
        assertEquals(ToolAccessPolicy.INITIAL_COOLDOWN_MILLIS * 2, denied.retryAfterMs());
    }

    @Test
    public void concurrentHalfOpenProbesAreLimitedToOne() throws Exception {
        MutableClock clock = new MutableClock();
        ToolAccessPolicy policy = new ToolAccessPolicy(clock);
        String url = "https://example.com/concurrent-probe";
        for (int i = 0; i < ToolAccessPolicy.NETWORK_CIRCUIT_FAILURE_THRESHOLD; i++) {
            policy.recordWebFetchFailure(url, true);
        }
        clock.advance(ToolAccessPolicy.INITIAL_COOLDOWN_MILLIS);

        int threads = 8;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger allowed = new AtomicInteger();
        try {
            Future<?>[] futures = new Future<?>[threads];
            for (int i = 0; i < threads; i++) {
                futures[i] = executor.submit(() -> {
                    start.await();
                    if (policy.beforeWebFetch(url).allowed()) {
                        allowed.incrementAndGet();
                    }
                    return null;
                });
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get();
            }
        } finally {
            executor.shutdownNow();
        }

        assertEquals(1, allowed.get());
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T00:00:00Z");

        private void advance(long millis) {
            now = now.plusMillis(millis);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public long millis() {
            return now.toEpochMilli();
        }
    }
}
