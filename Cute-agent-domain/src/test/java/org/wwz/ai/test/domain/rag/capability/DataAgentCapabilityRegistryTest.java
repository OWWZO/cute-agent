package org.wwz.ai.test.domain.rag.capability;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.rag.capability.CapabilityBackoff;
import org.wwz.ai.domain.agent.rag.capability.CapabilityFailureClassifier;
import org.wwz.ai.domain.agent.rag.capability.CapabilityState;
import org.wwz.ai.domain.agent.rag.capability.CapabilityStatus;
import org.wwz.ai.domain.agent.rag.capability.DataAgentCapabilityRegistry;
import org.wwz.ai.domain.agent.rag.model.config.DataQuerySettings;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.time.Duration;

public class DataAgentCapabilityRegistryTest {

    @Test
    public void configuredCapabilityStartsPendingAndUnavailable() {
        DataQuerySettings settings = new DataQuerySettings();
        settings.getQdrantConfig().setEnable(true);
        settings.getEsConfig().setEnable(false);
        DataAgentCapabilityRegistry registry = new DataAgentCapabilityRegistry(settings);

        Assert.assertEquals(CapabilityState.DEGRADED,
                registry.status(DataAgentCapabilityRegistry.QDRANT).state());
        Assert.assertFalse(registry.isAvailable(DataAgentCapabilityRegistry.QDRANT));
        Assert.assertEquals(CapabilityState.DISABLED,
                registry.status(DataAgentCapabilityRegistry.ES).state());
    }

    @Test
    public void degradedThenAvailableResetsFailureCount() {
        DataAgentCapabilityRegistry registry = new DataAgentCapabilityRegistry();
        registry.markDegraded(DataAgentCapabilityRegistry.QDRANT,
                new ConnectException("refused"), Duration.ofSeconds(5));
        CapabilityStatus degraded = registry.status(DataAgentCapabilityRegistry.QDRANT);

        Assert.assertEquals(CapabilityState.DEGRADED, degraded.state());
        Assert.assertEquals(1, degraded.consecutiveFailures());
        Assert.assertNotNull(degraded.nextRetryAt());
        Assert.assertFalse(registry.isAvailable(DataAgentCapabilityRegistry.QDRANT));

        registry.markAvailable(DataAgentCapabilityRegistry.QDRANT);
        CapabilityStatus available = registry.status(DataAgentCapabilityRegistry.QDRANT);

        Assert.assertEquals(CapabilityState.AVAILABLE, available.state());
        Assert.assertEquals(0, available.consecutiveFailures());
        Assert.assertNull(available.nextRetryAt());
        Assert.assertTrue(registry.isAvailable(DataAgentCapabilityRegistry.QDRANT));
    }

    @Test
    public void disabledCapabilityNeverBecomesAvailableByAccident() {
        DataAgentCapabilityRegistry registry = new DataAgentCapabilityRegistry();
        registry.markDisabled(DataAgentCapabilityRegistry.ES,
                new UnknownHostException("bad host"));

        Assert.assertEquals(CapabilityState.DISABLED,
                registry.status(DataAgentCapabilityRegistry.ES).state());
        Assert.assertNull(registry.status(DataAgentCapabilityRegistry.ES).nextRetryAt());
        Assert.assertFalse(registry.isAvailable(DataAgentCapabilityRegistry.ES));
    }

    @Test
    public void classifierSeparatesTransientAndPermanentFailures() {
        Assert.assertEquals(CapabilityFailureClassifier.Kind.TRANSIENT,
                CapabilityFailureClassifier.classify(new ConnectException("refused")));
        Assert.assertEquals(CapabilityFailureClassifier.Kind.TRANSIENT,
                CapabilityFailureClassifier.classify(new SocketTimeoutException("timeout")));
        Assert.assertEquals(CapabilityFailureClassifier.Kind.PERMANENT,
                CapabilityFailureClassifier.classify(new UnknownHostException("bad host")));
        Assert.assertEquals(CapabilityFailureClassifier.Kind.PERMANENT,
                CapabilityFailureClassifier.classify(new IllegalArgumentException("bad config")));
    }

    @Test
    public void backoffIsBoundedAndGrowsWithFailures() {
        Duration first = CapabilityBackoff.delay(1);
        Duration later = CapabilityBackoff.delay(10);

        Assert.assertTrue(first.toSeconds() >= 5 && first.toSeconds() <= 6);
        Assert.assertTrue(later.toSeconds() >= 300 && later.toSeconds() <= 360);
    }
}
