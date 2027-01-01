package org.wwz.ai.hotspot;

import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.mockito.Mockito;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.DockerClientFactory;
import org.wwz.ai.application.hotspot.provider.HotspotBudgetService;
import org.wwz.ai.application.hotspot.provider.HotspotReceiptService;
import org.wwz.ai.domain.hotspot.model.Budget;
import org.wwz.ai.domain.hotspot.provider.HotspotModelPort;
import org.wwz.ai.domain.hotspot.provider.HotspotPaidCallPort;
import org.wwz.ai.domain.hotspot.receipt.port.HotspotReceiptPort;
import org.wwz.ai.hotspot.provider.HotspotModelAdapter;
import org.wwz.ai.hotspot.provider.HotspotPaidCallAdapter;
import org.wwz.ai.infrastructure.hotspot.dao.receipt.HotspotBudgetMapper;
import org.wwz.ai.infrastructure.hotspot.dao.receipt.HotspotReceiptAttemptMapper;
import org.wwz.ai.infrastructure.hotspot.dao.receipt.HotspotReceiptMapper;
import org.wwz.ai.infrastructure.hotspot.provider.HotspotModelGateway;
import org.wwz.ai.infrastructure.hotspot.provider.HotspotReceiptRepositoryAdapter;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.ReceiptStatus;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

public class SourceBudgetIntegrationTest extends HotspotMySqlTestSupport {

    private static DataSource dataSource;
    private static JdbcTemplate jdbc;
    private static HotspotReceiptPort receiptPort;

    @BeforeClass
    public static void startDatabase() {
        Assume.assumeTrue("Docker is required for MySQL 8.4 integration tests",
                DockerClientFactory.instance().isDockerAvailable());
        MYSQL.start();
        dataSource = newDataSource();
        applyMigrations(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        SqlSessionTemplate session = newSqlSession(dataSource);
        receiptPort = new HotspotReceiptRepositoryAdapter(
                session.getMapper(HotspotReceiptMapper.class),
                session.getMapper(HotspotReceiptAttemptMapper.class),
                session.getMapper(HotspotBudgetMapper.class));
    }

    @AfterClass
    public static void stopDatabase() {
        if (MYSQL.isRunning()) {
            MYSQL.stop();
        }
    }

    @Before
    public void cleanTables() {
        jdbc.update("DELETE FROM runtime_work_items");
        jdbc.update("DELETE FROM runtime_llm_calls");
        jdbc.update("DELETE FROM feed_budgets");
    }

    @Test
    public void completedReceiptReplaysWithoutSecondCharge() {
        Fixture fixture = fixture(5, 20, 50);
        AtomicInteger calls = new AtomicInteger();
        Supplier<String> supplier = () -> {
            calls.incrementAndGet();
            return "{\"items\":[]}";
        };
        HotspotPaidCallPort.PaidCallRequest request = paidRequest("paid:replay", "socialdata");
        HotspotPaidCallPort.PaidCallResult first = fixture.paid.execute(request, supplier);
        Assert.assertFalse(first.isReplayed());
        Assert.assertEquals(1, calls.get());
        HotspotPaidCallPort.PaidCallResult second = fixture.paid.execute(request, supplier);
        Assert.assertTrue(second.isReplayed());
        Assert.assertEquals(1, calls.get());
        Assert.assertEquals(1, count("SELECT COUNT(*) FROM runtime_llm_calls WHERE logical_key IS NOT NULL"));
        Assert.assertEquals(1, count("SELECT COUNT(*) FROM runtime_work_items WHERE work_class = 'receipt_attempt'"));
        Assert.assertEquals(ReceiptStatus.COMPLETED.value(),
                jdbc.queryForObject("SELECT status FROM runtime_llm_calls WHERE logical_key='paid:replay'",
                        String.class));
    }

    @Test
    public void timeoutMarksUnknownAndPreventsRepeatCharge() {
        Fixture fixture = fixture(5, 20, 50);
        AtomicInteger calls = new AtomicInteger();
        Supplier<String> timeout = () -> {
            calls.incrementAndGet();
            throw new IllegalStateException("upstream read timeout");
        };
        HotspotPaidCallPort.PaidCallRequest request = paidRequest("paid:timeout", "socialdata");
        try {
            fixture.paid.execute(request, timeout);
            Assert.fail("timeout should propagate");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("timeout"));
        }
        Assert.assertEquals(ReceiptStatus.UNKNOWN.value(),
                jdbc.queryForObject("SELECT status FROM runtime_llm_calls WHERE logical_key='paid:timeout'",
                        String.class));
        try {
            fixture.paid.execute(request, timeout);
            Assert.fail("unknown receipt must not be sent again");
        } catch (HotspotException expected) {
            Assert.assertEquals(HotspotErrorCode.UPSTREAM_UNAVAILABLE, expected.getErrorCode());
        }
        Assert.assertEquals(1, calls.get());
        Assert.assertEquals(1, count("SELECT COUNT(*) FROM runtime_work_items WHERE work_class = 'receipt_attempt'"));
    }

    @Test
    public void explicitFailureAllowsRetryWithNewAttempt() {
        Fixture fixture = fixture(5, 20, 50);
        AtomicInteger calls = new AtomicInteger();
        HotspotPaidCallPort.PaidCallRequest request = paidRequest("paid:retry", "socialdata");
        try {
            fixture.paid.execute(request, () -> {
                calls.incrementAndGet();
                throw new IllegalStateException("model returned 400");
            });
            Assert.fail("explicit failure should propagate");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("400"));
        }
        Assert.assertEquals(ReceiptStatus.FAILED.value(),
                jdbc.queryForObject("SELECT status FROM runtime_llm_calls WHERE logical_key='paid:retry'",
                        String.class));
        HotspotPaidCallPort.PaidCallResult retried = fixture.paid.execute(request, () -> {
            calls.incrementAndGet();
            return "{\"ok\":true}";
        });
        Assert.assertFalse(retried.isReplayed());
        Assert.assertEquals(2, calls.get());
        Assert.assertEquals(1, count("SELECT COUNT(*) FROM runtime_llm_calls WHERE logical_key IS NOT NULL"));
        Assert.assertEquals(2, count("SELECT COUNT(*) FROM runtime_work_items WHERE work_class = 'receipt_attempt'"));
        Assert.assertEquals(ReceiptStatus.COMPLETED.value(),
                jdbc.queryForObject("SELECT status FROM runtime_llm_calls WHERE logical_key='paid:retry'",
                        String.class));
    }

    @Test
    public void budgetExhaustionSkipsPaidCallsWithoutCharging() {
        Fixture fixture = fixture(2, 20, 50);
        AtomicInteger calls = new AtomicInteger();
        Supplier<String> supplier = () -> {
            calls.incrementAndGet();
            return "{}";
        };
        fixture.paid.execute(paidRequest("paid:b1", "socialdata"), supplier);
        fixture.paid.execute(paidRequest("paid:b2", "socialdata"), supplier);
        try {
            fixture.paid.execute(paidRequest("paid:b3", "socialdata"), supplier);
            Assert.fail("third paid call must hit budget");
        } catch (HotspotException expected) {
            Assert.assertEquals(HotspotErrorCode.BUDGET_EXHAUSTED, expected.getErrorCode());
        }
        Assert.assertEquals(2, calls.get());
        Assert.assertEquals(2, count("SELECT COUNT(*) FROM runtime_work_items WHERE work_class = 'receipt_attempt'"));
        Assert.assertEquals(2, count("SELECT COUNT(*) FROM runtime_llm_calls WHERE logical_key IS NOT NULL"));
    }

    @Test
    public void modelFailureUsesSameReceiptGuard() {
        Fixture fixture = fixture(5, 20, 50);
        HotspotModelGateway gateway = Mockito.mock(HotspotModelGateway.class);
        Mockito.when(gateway.resolveModelName("default")).thenReturn("gpt-test");
        Mockito.when(gateway.complete(Mockito.anyString(), Mockito.anyString(), Mockito.anyString(),
                        Mockito.anyString(), Mockito.anyString(), Mockito.anyDouble()))
                .thenThrow(new IllegalStateException("socket timeout while waiting model"));
        HotspotModelAdapter adapter = new HotspotModelAdapter(gateway, fixture.receipts);
        HotspotModelPort.ModelRequest request = HotspotModelPort.ModelRequest.builder()
                .logicalKey("model:call:1")
                .purpose("test_purpose")
                .subject("article:a1")
                .promptVersion("v1")
                .systemPrompt("system")
                .userPrompt("user")
                .temperature(0.2)
                .build();
        try {
            adapter.complete(request);
            Assert.fail("timeout should propagate");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("timeout"));
        }
        try {
            adapter.complete(request);
            Assert.fail("unknown model receipt must not be re-sent");
        } catch (HotspotException expected) {
            Assert.assertEquals(HotspotErrorCode.UPSTREAM_UNAVAILABLE, expected.getErrorCode());
        }
        Mockito.verify(gateway, Mockito.times(1)).complete(Mockito.anyString(), Mockito.anyString(),
                Mockito.anyString(), Mockito.anyString(), Mockito.anyString(), Mockito.anyDouble());
        Assert.assertEquals(1, count("SELECT COUNT(*) FROM runtime_work_items WHERE work_class = 'receipt_attempt'"));
    }

    private static Fixture fixture(int perMinute, int perHour, int perDay) {
        HotspotProperties properties = new HotspotProperties();
        properties.getBudget().setPerMinute(perMinute);
        properties.getBudget().setPerHour(perHour);
        properties.getBudget().setPerDay(perDay);
        HotspotBudgetService budget = new HotspotBudgetService(receiptPort, properties);
        HotspotReceiptService receipts = new HotspotReceiptService(receiptPort, budget, null);
        return new Fixture(receipts, new HotspotPaidCallAdapter(receipts), budget);
    }

    private static HotspotPaidCallPort.PaidCallRequest paidRequest(String key, String service) {
        return HotspotPaidCallPort.PaidCallRequest.builder()
                .logicalKey(key)
                .service(service)
                .purpose("source_fetch")
                .subject("source:s1")
                .request(Map.of("query", "OpenAI"))
                .build();
    }

    private static int count(String sql) {
        Integer value = jdbc.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }

    private record Fixture(HotspotReceiptService receipts, HotspotPaidCallAdapter paid,
                           HotspotBudgetService budget) {
    }
}
