package org.wwz.ai.test.domain.dataagent;

import org.junit.Assert;
import org.junit.Test;
import org.springframework.boot.health.contributor.Health;
import org.wwz.ai.config.cute.DataAgentCapabilityHealthIndicator;
import org.wwz.ai.domain.agent.rag.capability.DataAgentCapabilityRegistry;

import java.net.ConnectException;
import java.time.Duration;

public class DataAgentCapabilityHealthIndicatorTest {

    @Test
    public void reportsDegradedWhenCapabilityIsWaitingForRetry() {
        DataAgentCapabilityRegistry registry = new DataAgentCapabilityRegistry();
        registry.markDegraded(DataAgentCapabilityRegistry.QDRANT,
                new ConnectException("python not ready"), Duration.ofSeconds(5));

        Health health = new DataAgentCapabilityHealthIndicator(registry).health();

        Assert.assertEquals("DEGRADED", health.getStatus().getCode());
        Assert.assertNotNull(health.getDetails().get(DataAgentCapabilityRegistry.QDRANT));
    }

    @Test
    public void reportsUpWhenCapabilityIsAvailable() {
        DataAgentCapabilityRegistry registry = new DataAgentCapabilityRegistry();
        registry.markAvailable(DataAgentCapabilityRegistry.QDRANT);

        Health health = new DataAgentCapabilityHealthIndicator(registry).health();

        Assert.assertEquals("UP", health.getStatus().getCode());
    }
}
