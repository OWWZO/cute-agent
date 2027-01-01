package org.wwz.ai.hotspot;

import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.DockerClientFactory;
import org.wwz.ai.application.hotspot.provider.HotspotBudgetService;
import org.wwz.ai.application.hotspot.provider.HotspotReceiptRecoveryJob;
import org.wwz.ai.application.hotspot.provider.HotspotReceiptService;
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

/**
 * T125：pending 超时收敛为 unknown；unknown 满 30 分钟只自动放行一次。
 */
public class ReceiptRecoveryTest extends HotspotMySqlTestSupport {

    private static DataSource dataSource;
    private static JdbcTemplate jdbc;
    private static HotspotReceiptPort receiptPort;
    private static HotspotReceiptService receipts;
    private static HotspotReceiptRecoveryJob job;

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
        HotspotProperties properties = new HotspotProperties();
        HotspotBudgetService budget = new HotspotBudgetService(receiptPort, properties);
        receipts = new HotspotReceiptService(receiptPort, budget, null);
        job = new HotspotReceiptRecoveryJob(receipts);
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
    public void stalePendingIsMarkedUnknownAndReleasedOnlyAfterThirtyMinutes() {
        long receiptId = insertReceipt("pending", "stale-key",
                Instant.now().minus(java.time.Duration.ofMinutes(11)));
        insertAttempt(receiptId, "pending",
                Instant.now().minus(java.time.Duration.ofMinutes(11)), false);

        HotspotReceiptRecoveryJob.RecoveryResult first = job.runOnce();
        Assert.assertEquals(1, first.stalePending());
        Assert.assertEquals("unknown", status(receiptId));
        Assert.assertEquals("unknown", attemptStatus(receiptId));

        jdbc.update("UPDATE runtime_llm_calls SET updated_at = ? WHERE legacy_id = ?",
                utc(Instant.now().minus(java.time.Duration.ofMinutes(31))), receiptId);
        HotspotReceiptRecoveryJob.RecoveryResult second = job.runOnce();
        Assert.assertEquals(1, second.autoReleased());
        Assert.assertEquals("failed", status(receiptId));
        Assert.assertEquals("failed", attemptStatus(receiptId));
        Integer autoReleased = jdbc.queryForObject(
                "SELECT auto_released FROM runtime_work_items WHERE receipt_id = ?",
                Integer.class, receiptId);
        Assert.assertEquals(1, autoReleased == null ? 0 : autoReleased.intValue());

        HotspotReceiptService.AttemptHandle retry = receipts.begin(
                HotspotReceiptService.ReceiptRequest.builder()
                        .logicalKey("stale-key")
                        .service("socialdata")
                        .model("model-1")
                        .purpose("source_fetch")
                        .subject("source:s1")
                        .request(java.util.Map.of("query", "OpenAI"))
                        .build());
        receipts.markUnknown(retry, "second unknown");
        jdbc.update("UPDATE runtime_llm_calls SET updated_at = ? WHERE legacy_id = ?",
                utc(Instant.now().minus(java.time.Duration.ofMinutes(31))), receiptId);
        HotspotReceiptRecoveryJob.RecoveryResult third = job.runOnce();
        Assert.assertEquals(0, third.autoReleased());
        Assert.assertEquals("unknown", attemptStatus(receiptId));
    }

    @Test
    public void unknownReceiptIsNotAutomaticallyResent() {
        long receiptId = insertReceipt("unknown", "unknown-key", Instant.now());
        insertAttempt(receiptId, "unknown", Instant.now(), false);

        try {
            receipts.begin(HotspotReceiptService.ReceiptRequest.builder()
                    .logicalKey("unknown-key")
                    .service("socialdata")
                    .purpose("source_fetch")
                    .subject("source:s1")
                    .request(java.util.Map.of("query", "OpenAI"))
                    .build());
            Assert.fail("unknown receipt must not be resent");
        } catch (HotspotException expected) {
            Assert.assertEquals(HotspotErrorCode.UPSTREAM_UNAVAILABLE, expected.getErrorCode());
        }
    }

    private static long insertReceipt(String status, String logicalKey, Instant updatedAt) {
        jdbc.update("""
                INSERT INTO runtime_llm_calls
                    (logical_key, service, model_name, purpose, subject, status, attempts, created_at, updated_at)
                VALUES (?, 'socialdata', 'model-1', 'source_fetch', 'source:s1', ?, 1, ?, ?)
                """, logicalKey, status, utc(updatedAt), utc(updatedAt));
        Long id = jdbc.queryForObject(
                "SELECT legacy_id FROM runtime_llm_calls WHERE logical_key = ?", Long.class, logicalKey);
        return id == null ? 0L : id;
    }

    private static void insertAttempt(long receiptId, String status, Instant startedAt,
                                      boolean autoReleased) {
        Integer existing = jdbc.queryForObject(
                "SELECT COUNT(*) FROM runtime_work_items WHERE work_class = 'receipt_attempt' AND receipt_id = ?",
                Integer.class, receiptId);
        int attempt = existing == null ? 1 : existing + 1;
        jdbc.update("""
                INSERT INTO runtime_work_items
                    (work_class, receipt_id, attempt, service, origin, status, started_at, finished_at, auto_released)
                VALUES ('receipt_attempt', ?, ?, 'socialdata', 'live', ?, ?, ?, ?)
                """, receiptId, attempt, status, utc(startedAt), utc(startedAt), autoReleased ? 1 : 0);
    }

    private static String status(long receiptId) {
        return jdbc.queryForObject("SELECT status FROM runtime_llm_calls WHERE legacy_id = ?",
                String.class, receiptId);
    }

    private static String attemptStatus(long receiptId) {
        return jdbc.queryForObject(
                "SELECT status FROM runtime_work_items WHERE receipt_id = ? ORDER BY attempt DESC LIMIT 1",
                String.class, receiptId);
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
