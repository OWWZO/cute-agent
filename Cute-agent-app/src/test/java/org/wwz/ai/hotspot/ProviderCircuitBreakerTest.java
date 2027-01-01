package org.wwz.ai.hotspot;

import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.DockerClientFactory;
import org.wwz.ai.domain.hotspot.provider.HotspotProviderHealthPort.Permit;
import org.wwz.ai.infrastructure.hotspot.provider.ProviderCircuitBreaker;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.Instant;

/**
 * T124：熔断与服务商暂停状态持久化在 user_preferences，同进程线程与重启后共享。
 */
public class ProviderCircuitBreakerTest extends HotspotMySqlTestSupport {

    private static final String CIRCUIT_KEY = "model.circuit.llm";

    private static JdbcTemplate jdbc;
    private static ProviderCircuitBreaker breaker;

    @BeforeClass
    public static void startDatabase() {
        Assume.assumeTrue("Docker is required for MySQL 8.4 integration tests",
                DockerClientFactory.instance().isDockerAvailable());
        MYSQL.start();
        DataSource dataSource = newDataSource();
        applyMigrations(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        breaker = new ProviderCircuitBreaker(dataSource);
    }

    @AfterClass
    public static void stopDatabase() {
        if (MYSQL.isRunning()) {
            MYSQL.stop();
        }
    }

    @Before
    public void cleanSettings() {
        jdbc.update("DELETE FROM user_preferences WHERE `key` LIKE 'model.circuit.%'");
        jdbc.update("DELETE FROM user_preferences WHERE `key` LIKE 'provider.stop.%'");
    }

    @Test
    public void tenTransportFailuresOpenCircuit() {
        failTimes("llm", 10);

        HotspotException opened = expectOpen("llm");
        Assert.assertTrue(opened.getMessage().contains("temporarily paused"));
        Assert.assertEquals(10, breaker.circuitState("llm").getIntValue("failures"));
        Assert.assertTrue(breaker.circuitState("llm").getLongValue("openUntil")
                > System.currentTimeMillis());
    }

    @Test
    public void successBeforeThresholdKeepsCircuitClosed() {
        failTimes("llm", 9);
        Permit permit = breaker.enter("llm");
        breaker.recordHealth("llm", permit, false);

        Permit next = breaker.enter("llm");
        Assert.assertNull(next.probe());
        Assert.assertEquals(0, breaker.circuitState("llm").getIntValue("failures"));
    }

    @Test
    public void singleProbeRecoversAfterCooldown() {
        failTimes("llm", 10);
        shiftOpenIntoPast();

        Permit probe = breaker.enter("llm");
        Assert.assertNotNull(probe.probe());
        // 探测租约期内其他线程不得再进
        expectOpen("llm");

        breaker.recordHealth("llm", probe, false);
        Permit normal = breaker.enter("llm");
        Assert.assertNull(normal.probe());
        Assert.assertEquals(0, breaker.circuitState("llm").getIntValue("failures"));
    }

    @Test
    public void failedProbeReopensCircuit() {
        failTimes("llm", 10);
        shiftOpenIntoPast();

        Permit probe = breaker.enter("llm");
        breaker.recordHealth("llm", probe, true);

        expectOpen("llm");
        Assert.assertTrue(breaker.circuitState("llm").getLongValue("openUntil")
                > System.currentTimeMillis());
    }

    @Test
    public void stalePermitCannotCloseOpenCircuit() {
        failTimes("llm", 10);

        breaker.recordHealth("llm", Permit.none(), false);

        expectOpen("llm");
    }

    @Test
    public void circuitIsPerService() {
        failTimes("llm", 10);

        Permit embedding = breaker.enter("embedding");
        Assert.assertNull(embedding.probe());
    }

    @Test
    public void providerStopBlocksNewCallsUntilLaterSuccess() throws Exception {
        breaker.stopForRefusal("llm", "gpt-x");
        expectStopped("llm", "gpt-x");

        Thread.sleep(20);
        breaker.clearStopAfterSuccess("llm", "gpt-x", Instant.now());

        breaker.assertNotStopped("llm", "gpt-x");
    }

    @Test
    public void earlierSuccessCannotClearLaterStop() {
        breaker.stopForRefusal("llm", "gpt-x");

        breaker.clearStopAfterSuccess("llm", "gpt-x",
                Instant.now().minus(Duration.ofMinutes(5)));

        expectStopped("llm", "gpt-x");
    }

    @Test
    public void stopIsScopedToProviderAndModel() {
        breaker.stopForRefusal("dashscope", "qwen-max");

        breaker.assertNotStopped("dashscope", "qwen-plus");
        expectStopped("dashscope", "qwen-max");
    }

    private static void failTimes(String service, int times) {
        for (int i = 0; i < times; i++) {
            Permit permit = breaker.enter(service);
            breaker.recordHealth(service, permit, true);
        }
    }

    private static void shiftOpenIntoPast() {
        jdbc.update("UPDATE user_preferences SET `value` = JSON_SET(`value`, '$.openUntil', ?) "
                + "WHERE `key` = ?", System.currentTimeMillis() - 1_000L, CIRCUIT_KEY);
    }

    private static HotspotException expectOpen(String service) {
        try {
            breaker.enter(service);
            Assert.fail("circuit should be open for " + service);
            return null;
        } catch (HotspotException expected) {
            Assert.assertEquals(HotspotErrorCode.UPSTREAM_UNAVAILABLE, expected.getErrorCode());
            return expected;
        }
    }

    private static void expectStopped(String service, String model) {
        try {
            breaker.assertNotStopped(service, model);
            Assert.fail("provider stop should still be active");
        } catch (HotspotException expected) {
            Assert.assertEquals(HotspotErrorCode.BUDGET_EXHAUSTED, expected.getErrorCode());
            Assert.assertTrue(expected.getMessage().contains("paused after a provider refusal"));
        }
    }
}
