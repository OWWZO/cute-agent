package org.wwz.ai.test.domain.dataagent;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.application.agent.dataquery.initialization.DataAgentInitializationApplicationService;
import org.wwz.ai.domain.agent.rag.capability.CapabilityState;
import org.wwz.ai.domain.agent.rag.capability.DataAgentCapabilityRecoveryService;
import org.wwz.ai.domain.agent.rag.capability.DataAgentCapabilityRegistry;
import org.wwz.ai.domain.agent.rag.model.config.ColumnValueRecallSettings;
import org.wwz.ai.domain.agent.rag.model.config.DataQuerySettings;
import org.wwz.ai.domain.agent.rag.model.config.VectorRecallSettings;
import org.wwz.ai.domain.agent.rag.port.DataAgentInitializerPort;
import org.wwz.ai.domain.agent.rag.service.ChatModelInfoService;

import java.net.ConnectException;
import java.util.Optional;

public class DataAgentInitializationApplicationServiceTest {

    @Test
    public void shouldRefreshBothIndexesAndModelMetadataWhenForced() throws Exception {
        DataQuerySettings config = buildConfig(true, true, true);
        DataAgentInitializerPort initializerPort = Mockito.mock(DataAgentInitializerPort.class);
        ChatModelInfoService chatModelInfoService = Mockito.mock(ChatModelInfoService.class);
        DataAgentCapabilityRegistry registry = new DataAgentCapabilityRegistry(config);

        service(config, initializerPort, chatModelInfoService, registry).initialize(768);

        Mockito.verify(initializerPort).initializeVectorIndex(true, 768);
        Mockito.verify(initializerPort).initializeColumnValueIndex(true);
        Mockito.verify(chatModelInfoService).refreshModelInfo();
        Mockito.verify(chatModelInfoService, Mockito.never()).initModelInfo();
        Assert.assertEquals(CapabilityState.AVAILABLE, registry.status(DataAgentCapabilityRegistry.QDRANT).state());
        Assert.assertEquals(CapabilityState.AVAILABLE, registry.status(DataAgentCapabilityRegistry.ES).state());
        Assert.assertEquals(768, registry.getEmbeddingDimension());
    }

    @Test
    public void shouldReportVectorFailureWithoutRewritingEnableFlag() throws Exception {
        DataQuerySettings config = buildConfig(false, true, true);
        DataAgentInitializerPort initializerPort = Mockito.mock(DataAgentInitializerPort.class);
        ConnectException failure = new ConnectException("python not ready");
        Mockito.doThrow(failure).when(initializerPort).initializeVectorIndex(false, 1024);
        ChatModelInfoService chatModelInfoService = Mockito.mock(ChatModelInfoService.class);
        DataAgentCapabilityRegistry registry = new DataAgentCapabilityRegistry(config);
        DataAgentCapabilityRecoveryService recoveryService =
                Mockito.mock(DataAgentCapabilityRecoveryService.class);

        service(config, initializerPort, chatModelInfoService, registry, recoveryService)
                .initialize(1024);

        Assert.assertTrue(config.getQdrantConfig().getEnable());
        Assert.assertTrue(config.getEsConfig().getEnable());
        Mockito.verify(initializerPort).initializeColumnValueIndex(false);
        Mockito.verify(chatModelInfoService).initModelInfo();
        Mockito.verify(recoveryService).handleFailure(
                Mockito.eq(DataAgentCapabilityRegistry.QDRANT), Mockito.same(failure));
    }

    @Test
    public void shouldReportEsFailureWithoutRewritingEnableFlag() throws Exception {
        DataQuerySettings config = buildConfig(false, false, true);
        DataAgentInitializerPort initializerPort = Mockito.mock(DataAgentInitializerPort.class);
        IllegalStateException failure = new IllegalStateException("es init failed");
        Mockito.doThrow(failure).when(initializerPort).initializeColumnValueIndex(false);
        DataAgentCapabilityRegistry registry = new DataAgentCapabilityRegistry(config);
        DataAgentCapabilityRecoveryService recoveryService =
                Mockito.mock(DataAgentCapabilityRecoveryService.class);

        service(config, initializerPort, Mockito.mock(ChatModelInfoService.class),
                registry, recoveryService).initialize(1024);

        Assert.assertTrue(config.getEsConfig().getEnable());
        Mockito.verify(recoveryService).handleFailure(
                Mockito.eq(DataAgentCapabilityRegistry.ES), Mockito.same(failure));
    }

    @Test
    public void shouldPropagateForcedVectorInitializationFailure() throws Exception {
        DataQuerySettings config = buildConfig(true, true, true);
        DataAgentInitializerPort initializerPort = Mockito.mock(DataAgentInitializerPort.class);
        IllegalStateException expected = new IllegalStateException("vector refresh failed");
        Mockito.doThrow(expected).when(initializerPort).initializeVectorIndex(true, 1024);
        ChatModelInfoService chatModelInfoService = Mockito.mock(ChatModelInfoService.class);
        DataAgentCapabilityRegistry registry = new DataAgentCapabilityRegistry(config);
        DataAgentCapabilityRecoveryService recoveryService =
                Mockito.mock(DataAgentCapabilityRecoveryService.class);

        IllegalStateException actual = Assert.assertThrows(IllegalStateException.class,
                () -> service(config, initializerPort, chatModelInfoService, registry, recoveryService)
                        .initialize(1024));

        Assert.assertSame(expected, actual);
        Assert.assertTrue(config.getQdrantConfig().getEnable());
        Assert.assertEquals(CapabilityState.DEGRADED, registry.status(DataAgentCapabilityRegistry.QDRANT).state());
        Mockito.verify(initializerPort, Mockito.never()).initializeColumnValueIndex(true);
        Mockito.verifyNoInteractions(chatModelInfoService);
        Mockito.verifyNoInteractions(recoveryService);
    }

    @Test
    public void shouldPropagateForcedModelMetadataRefreshFailure() throws Exception {
        DataQuerySettings config = buildConfig(true, false, false);
        DataAgentInitializerPort initializerPort = Mockito.mock(DataAgentInitializerPort.class);
        ChatModelInfoService chatModelInfoService = Mockito.mock(ChatModelInfoService.class);
        IllegalStateException expected = new IllegalStateException("metadata refresh failed");
        Mockito.doThrow(expected).when(chatModelInfoService).refreshModelInfo();

        IllegalStateException actual = Assert.assertThrows(IllegalStateException.class,
                () -> service(config, initializerPort, chatModelInfoService,
                        new DataAgentCapabilityRegistry(config)).initialize(1024));

        Assert.assertSame(expected, actual);
        Mockito.verify(chatModelInfoService, Mockito.never()).initModelInfo();
    }

    private DataAgentInitializationApplicationService service(
            DataQuerySettings config,
            DataAgentInitializerPort initializerPort,
            ChatModelInfoService chatModelInfoService,
            DataAgentCapabilityRegistry registry) {
        return service(config, initializerPort, chatModelInfoService, registry,
                Mockito.mock(DataAgentCapabilityRecoveryService.class));
    }

    private DataAgentInitializationApplicationService service(
            DataQuerySettings config,
            DataAgentInitializerPort initializerPort,
            ChatModelInfoService chatModelInfoService,
            DataAgentCapabilityRegistry registry,
            DataAgentCapabilityRecoveryService recoveryService) {
        return new DataAgentInitializationApplicationService(
                config, initializerPort, chatModelInfoService, Optional.empty(),
                registry, recoveryService);
    }

    private DataQuerySettings buildConfig(boolean forceRefresh, boolean qdrantEnabled, boolean esEnabled) {
        DataQuerySettings config = new DataQuerySettings();
        config.setForceRefresh(forceRefresh);
        VectorRecallSettings qdrantConfig = new VectorRecallSettings();
        qdrantConfig.setEnable(qdrantEnabled);
        config.setQdrantConfig(qdrantConfig);
        ColumnValueRecallSettings esConfig = new ColumnValueRecallSettings();
        esConfig.setEnable(esEnabled);
        config.setEsConfig(esConfig);
        return config;
    }
}
