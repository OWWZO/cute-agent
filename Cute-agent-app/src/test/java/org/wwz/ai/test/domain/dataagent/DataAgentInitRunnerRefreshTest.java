package org.wwz.ai.test.domain.dataagent;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.wwz.ai.application.agent.dataquery.initialization.DataAgentInitializationApplicationService;
import org.wwz.ai.config.cute.DataAgentInitRunner;
import org.wwz.ai.config.cute.startup.H2SchemaBootstrap;
import org.wwz.ai.domain.agent.rag.capability.CapabilityRetryScheduler;
import org.wwz.ai.domain.agent.rag.model.config.DataQuerySettings;

/**
 * DataAgent startup ordering adapter tests.
 */
public class DataAgentInitRunnerRefreshTest {

    @Test
    public void shouldBootstrapH2BeforeCallingInitializationUseCase() throws Exception {
        H2SchemaBootstrap h2SchemaBootstrap = Mockito.mock(H2SchemaBootstrap.class);
        DataAgentInitializationApplicationService initializationService =
                Mockito.mock(DataAgentInitializationApplicationService.class);
        CapabilityRetryScheduler scheduler = Mockito.mock(CapabilityRetryScheduler.class);
        DataAgentInitRunner runner = new DataAgentInitRunner(
                h2SchemaBootstrap, initializationService, new DataQuerySettings(), scheduler);

        runner.run();

        ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
        InOrder order = Mockito.inOrder(h2SchemaBootstrap, scheduler, initializationService);
        order.verify(h2SchemaBootstrap).initializeIfConfigured();
        order.verify(scheduler).submit(task.capture());
        task.getValue().run();
        order.verify(initializationService).initialize(Mockito.anyInt());
    }

    @Test
    public void shouldPropagateForceRefreshFailureFromInitializationUseCase() throws Exception {
        H2SchemaBootstrap h2SchemaBootstrap = Mockito.mock(H2SchemaBootstrap.class);
        DataAgentInitializationApplicationService initializationService =
                Mockito.mock(DataAgentInitializationApplicationService.class);
        IllegalStateException expected = new IllegalStateException("refresh failed");
        Mockito.doThrow(expected).when(initializationService).initialize(Mockito.anyInt());
        DataQuerySettings settings = new DataQuerySettings();
        settings.setForceRefresh(true);
        CapabilityRetryScheduler scheduler = Mockito.mock(CapabilityRetryScheduler.class);
        DataAgentInitRunner runner = new DataAgentInitRunner(
                h2SchemaBootstrap, initializationService, settings, scheduler);

        IllegalStateException actual = Assert.assertThrows(IllegalStateException.class, runner::run);

        Assert.assertSame(expected, actual);
        Mockito.verify(h2SchemaBootstrap).initializeIfConfigured();
        Mockito.verifyNoInteractions(scheduler);
    }
}
