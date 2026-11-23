package org.wwz.ai.infrastructure.mcp.registry;

import org.junit.Assert;
import org.junit.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

public class McpCooldownManagerTest {

    @Test
    public void expiresStateWithoutAffectingOtherServers() {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-23T00:00:00Z"));
        McpCooldownManager manager = new McpCooldownManager(clock);

        manager.markFailure("filesystem", "CONNECT_FAILED", "refused", 10);

        Assert.assertNotNull(manager.state("filesystem"));
        Assert.assertNull(manager.state("database"));

        clock.advanceSeconds(11);

        Assert.assertNull(manager.state("filesystem"));
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        private void advanceSeconds(long seconds) {
            instant = instant.plusSeconds(seconds);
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
            return instant;
        }
    }
}
