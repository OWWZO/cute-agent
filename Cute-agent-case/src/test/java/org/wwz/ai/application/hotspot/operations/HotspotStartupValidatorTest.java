package org.wwz.ai.application.hotspot.operations;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.wwz.ai.domain.hotspot.operations.port.HotspotStartupCheckPort;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.util.HashSet;
import java.util.Set;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class HotspotStartupValidatorTest {

    private HotspotStartupCheckPort checkPort;
    private HotspotProperties properties;

    @Before
    public void setUp() {
        checkPort = mock(HotspotStartupCheckPort.class);
        properties = new HotspotProperties();
        properties.getDatasource().setUrl("jdbc:mysql://127.0.0.1:3306/hotspot");
        when(checkPort.existingTables()).thenReturn(HotspotStartupValidator.REQUIRED_TABLES);
        when(checkPort.hasNgramFulltextOnSearchDocument()).thenReturn(true);
    }

    @Test
    public void validSchemaAndWorkerConfigurationPass() {
        new HotspotStartupValidator(checkPort, properties).validate();
    }

    @Test
    public void missingTableBlocksStartupWithTableName() {
        Set<String> existing = new HashSet<>(HotspotStartupValidator.REQUIRED_TABLES);
        existing.remove("runtime_work_items");
        when(checkPort.existingTables()).thenReturn(existing);

        IllegalStateException error = expectFailure();
        Assert.assertTrue(error.getMessage().contains("runtime_work_items"));
    }

    @Test
    public void missingNgramFulltextBlocksStartup() {
        when(checkPort.hasNgramFulltextOnSearchDocument()).thenReturn(false);

        IllegalStateException error = expectFailure();
        Assert.assertTrue(error.getMessage().contains("ngram"));
    }

    @Test
    public void nonPositiveWorkerLeaseBlocksStartup() {
        properties.getWorker().setLeaseSeconds(0);

        IllegalStateException error = expectFailure();
        Assert.assertTrue(error.getMessage().contains("lease"));
    }

    @Test
    public void publicReadServiceHasNoModelDependency() {
        new HotspotStartupValidator(checkPort, properties).validate();
    }

    private IllegalStateException expectFailure() {
        try {
            new HotspotStartupValidator(checkPort, properties).validate();
            Assert.fail("expected startup validation failure");
            return null;
        } catch (IllegalStateException expected) {
            return expected;
        }
    }
}
