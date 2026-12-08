package org.wwz.ai.test.domain.rag.capability;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.rag.capability.CapabilityRetryScheduler;
import org.wwz.ai.domain.agent.rag.capability.CapabilityState;
import org.wwz.ai.domain.agent.rag.capability.DataAgentCapabilityRecoveryService;
import org.wwz.ai.domain.agent.rag.capability.DataAgentCapabilityRegistry;
import org.wwz.ai.domain.agent.rag.port.DataAgentInitializerPort;

import java.net.ConnectException;
import java.net.UnknownHostException;

public class DataAgentCapabilityRecoveryServiceTest {

    private final DataAgentCapabilityRegistry registry = new DataAgentCapabilityRegistry();
    private final DataAgentInitializerPort initializerPort = Mockito.mock(DataAgentInitializerPort.class);
    private final CapabilityRetryScheduler scheduler = Mockito.mock(CapabilityRetryScheduler.class);
    private final DataAgentCapabilityRecoveryService service =
            new DataAgentCapabilityRecoveryService(registry, initializerPort, scheduler);

    @Test
    public void transientFailureDegradesAndSchedulesRetry() {
        service.handleFailure(DataAgentCapabilityRegistry.QDRANT,
                new ConnectException("python not ready"));

        Assert.assertEquals(CapabilityState.DEGRADED,
                registry.status(DataAgentCapabilityRegistry.QDRANT).state());
        Assert.assertNotNull(registry.status(DataAgentCapabilityRegistry.QDRANT).nextRetryAt());
        Mockito.verify(scheduler).schedule(
                Mockito.eq(DataAgentCapabilityRegistry.QDRANT), Mockito.any(), Mockito.any());
    }

    @Test
    public void permanentFailureDisablesWithoutRetry() {
        service.handleFailure(DataAgentCapabilityRegistry.ES,
                new UnknownHostException("bad es host"));

        Assert.assertEquals(CapabilityState.DISABLED,
                registry.status(DataAgentCapabilityRegistry.ES).state());
        Mockito.verifyNoInteractions(scheduler);
    }

    @Test
    public void recoveryMarksCapabilityAvailableAgain() throws Exception {
        service.recover(DataAgentCapabilityRegistry.QDRANT);

        Mockito.verify(initializerPort).initializeVectorIndex(
                false, registry.getEmbeddingDimension());
        Assert.assertEquals(CapabilityState.AVAILABLE,
                registry.status(DataAgentCapabilityRegistry.QDRANT).state());
        Assert.assertEquals(CapabilityState.AVAILABLE,
                registry.status(DataAgentCapabilityRegistry.EMBEDDING).state());
    }

    @Test
    public void runtimeFailureIsIgnoredWhenAlreadyDegraded() {
        registry.markDegraded(DataAgentCapabilityRegistry.QDRANT,
                new ConnectException("first"), java.time.Duration.ofSeconds(5));

        service.reportRuntimeFailure(DataAgentCapabilityRegistry.QDRANT,
                new ConnectException("second"));

        Assert.assertEquals(1,
                registry.status(DataAgentCapabilityRegistry.QDRANT).consecutiveFailures());
        Mockito.verifyNoInteractions(scheduler);
    }
}
