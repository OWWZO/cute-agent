package org.wwz.ai.infrastructure.dataquery.jdbc;

import org.junit.Assert;
import org.junit.Test;

public class JdbcConnectionConfigTest {

    @Test
    public void defaultPoolTimingsAreSaneAndKeepAliveIsBelowMaxLifetime() {
        JdbcConnectionConfig config = new JdbcConnectionConfig();

        Assert.assertEquals(Long.valueOf(30_000L), config.getConnectionTimeout());
        Assert.assertEquals(Long.valueOf(5_000L), config.getValidationTimeout());
        Assert.assertEquals(Long.valueOf(600_000L), config.getIdleTimeout());
        Assert.assertEquals(Long.valueOf(1_800_000L), config.getMaxLifetime());
        Assert.assertEquals(Long.valueOf(300_000L), config.getKeepAliveTime());
        Assert.assertTrue(config.getKeepAliveTime() < config.getMaxLifetime());
    }
}
