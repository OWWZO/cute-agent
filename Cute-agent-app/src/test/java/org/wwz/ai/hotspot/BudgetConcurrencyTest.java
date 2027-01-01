package org.wwz.ai.hotspot;

import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.DockerClientFactory;
import org.wwz.ai.application.hotspot.provider.HotspotBudgetService;
import org.wwz.ai.application.hotspot.provider.HotspotReceiptService;
import org.wwz.ai.domain.hotspot.model.Budget;
import org.wwz.ai.domain.hotspot.receipt.port.HotspotReceiptPort;
import org.wwz.ai.infrastructure.hotspot.dao.receipt.HotspotBudgetMapper;
import org.wwz.ai.infrastructure.hotspot.dao.receipt.HotspotReceiptAttemptMapper;
import org.wwz.ai.infrastructure.hotspot.dao.receipt.HotspotReceiptMapper;
import org.wwz.ai.infrastructure.hotspot.provider.HotspotReceiptRepositoryAdapter;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import javax.sql.DataSource;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * T126：预算检查在真实 MySQL 事务下串行化，并通过滚动窗口和尝试账本计数。
 */
public class BudgetConcurrencyTest extends HotspotMySqlTestSupport {

    private static final AtomicLong RECEIPT_IDS = new AtomicLong(10_000);

    private static DataSource dataSource;
    private static JdbcTemplate jdbc;
    private static HotspotReceiptPort receiptPort;
    private static TransactionTemplate transactions;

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
        transactions = new TransactionTemplate(transactionManager(dataSource));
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
    public void concurrentAdmissionNeverExceedsMinuteBudget() throws Exception {
        Fixture fixture = fixture(3, 100, 1000);
        int workers = 12;
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<HotspotErrorCode>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < workers; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        transactions.execute(status -> fixture.receipts.begin(
                                request("concurrent-" + index)));
                        return null;
                    } catch (HotspotException e) {
                        return e.getErrorCode();
                    }
                }));
            }
            start.countDown();
            int allowed = 0;
            int exhausted = 0;
            for (Future<HotspotErrorCode> future : futures) {
                HotspotErrorCode result = future.get(10, TimeUnit.SECONDS);
                if (result == null) {
                    allowed++;
                } else if (result == HotspotErrorCode.BUDGET_EXHAUSTED) {
                    exhausted++;
                } else {
                    Assert.fail("unexpected failure code: " + result);
                }
            }
            Assert.assertEquals(3, allowed);
            Assert.assertEquals(9, exhausted);
            Assert.assertEquals(3, count("SELECT COUNT(*) FROM runtime_work_items WHERE work_class = 'receipt_attempt'"));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void rollingMinuteHourAndDayWindowsEachStopBeforeOvershoot() {
        Fixture minute = fixture(2, 100, 1000);
        insertAttempt("socialdata", Instant.now().minusSeconds(30));
        insertAttempt("socialdata", Instant.now().minusSeconds(20));
        insertAttempt("socialdata", Instant.now().minusSeconds(120));
        assertExhausted(() -> minute.budget.checkAvailable("socialdata"));

        cleanTables();
        Fixture hour = fixture(100, 3, 1000);
        insertAttempt("socialdata", Instant.now().minusSeconds(30));
        insertAttempt("socialdata", Instant.now().minus(java.time.Duration.ofMinutes(20)));
        insertAttempt("socialdata", Instant.now().minus(java.time.Duration.ofMinutes(40)));
        assertExhausted(() -> hour.budget.checkAvailable("socialdata"));

        cleanTables();
        Fixture day = fixture(100, 100, 4);
        insertAttempt("socialdata", Instant.now().minusSeconds(30));
        insertAttempt("socialdata", Instant.now().minus(java.time.Duration.ofHours(2)));
        insertAttempt("socialdata", Instant.now().minus(java.time.Duration.ofHours(12)));
        insertAttempt("socialdata", Instant.now().minus(java.time.Duration.ofHours(13)));
        assertExhausted(() -> day.budget.checkAvailable("socialdata"));
    }

    @Test
    public void zeroBudgetDisablesService() {
        Fixture fixture = fixture(10, 100, 1000);
        fixture.budget.save(Budget.builder().service("socialdata")
                .perMinute(0).perHour(100).perDay(1000).build(), "test");

        assertExhausted(() -> fixture.budget.checkAvailable("socialdata"));
    }

    @Test
    public void failedAttemptsAndRetriesCountAgainstBudget() {
        Fixture fixture = fixture(2, 100, 1000);
        HotspotReceiptService.AttemptHandle first = fixture.receipts.begin(request("retry-key"));
        fixture.receipts.fail(first, "explicit failure");
        HotspotReceiptService.AttemptHandle second = fixture.receipts.begin(request("retry-key"));
        fixture.receipts.fail(second, "explicit failure");

        assertExhausted(() -> fixture.receipts.begin(request("retry-key")));
        Assert.assertEquals(2, count("SELECT COUNT(*) FROM runtime_work_items WHERE work_class = 'receipt_attempt'"));
    }

    private static Fixture fixture(int minute, int hour, int day) {
        HotspotProperties properties = new HotspotProperties();
        properties.getBudget().setPerMinute(minute);
        properties.getBudget().setPerHour(hour);
        properties.getBudget().setPerDay(day);
        HotspotBudgetService budget = new HotspotBudgetService(receiptPort, properties);
        HotspotReceiptService receipts = new HotspotReceiptService(receiptPort, budget, null);
        return new Fixture(budget, receipts);
    }

    private static HotspotReceiptService.ReceiptRequest request(String key) {
        return HotspotReceiptService.ReceiptRequest.builder()
                .logicalKey(key)
                .service("socialdata")
                .model("model-1")
                .purpose("source_fetch")
                .subject("source:s1")
                .request(Map.of("query", "OpenAI"))
                .build();
    }

    private static void insertAttempt(String service, Instant startedAt) {
        jdbc.update("""
                INSERT INTO runtime_work_items
                    (work_class, receipt_id, attempt, service, origin, status, started_at)
                VALUES ('receipt_attempt', ?, 1, ?, 'live', 'failed', ?)
                """, RECEIPT_IDS.incrementAndGet(), service,
                LocalDateTime.ofInstant(startedAt, ZoneOffset.UTC));
    }

    private static void assertExhausted(Runnable action) {
        try {
            action.run();
            Assert.fail("expected budget exhaustion");
        } catch (HotspotException expected) {
            Assert.assertEquals(HotspotErrorCode.BUDGET_EXHAUSTED, expected.getErrorCode());
        }
    }

    private static int count(String sql) {
        Integer value = jdbc.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }

    private record Fixture(HotspotBudgetService budget, HotspotReceiptService receipts) {
    }
}
