package org.wwz.ai.hotspot;

import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.DockerClientFactory;
import org.wwz.ai.application.hotspot.notify.HotspotDeliveryService;
import org.wwz.ai.application.hotspot.notify.HotspotDeliveryService.DeliveryResult;
import org.wwz.ai.domain.hotspot.notify.HotspotDeliveryRepository;
import org.wwz.ai.domain.hotspot.notify.HotspotNotifier;
import org.wwz.ai.infrastructure.hotspot.notify.HotspotDeliveryRepositoryAdapter;
import org.wwz.ai.types.hotspot.enums.NotifyKind;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * T130：通知投递按 (target_key, dedupe_key) 幂等，发送前抢短租约，未知结果不自动重发。
 */
public class NotificationDeliveryTest extends HotspotMySqlTestSupport {

    private static DataSource dataSource;
    private static JdbcTemplate jdbc;
    private static HotspotDeliveryRepository repository;

    @BeforeClass
    public static void startDatabase() {
        Assume.assumeTrue("Docker is required for MySQL 8.4 integration tests",
                DockerClientFactory.instance().isDockerAvailable());
        MYSQL.start();
        dataSource = newDataSource();
        applyMigrations(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        repository = new HotspotDeliveryRepositoryAdapter(dataSource);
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
        jdbc.update("DELETE FROM runtime_outbox");
        jdbc.update("DELETE FROM scheduler_delivery_targets");
    }

    @Test
    public void duplicateDeliveryWithSameDedupeKeySendsOnlyOnce() {
        insertTarget("log", "alert", "log", true);
        CountingNotifier notifier = new CountingNotifier(HotspotNotifier.Status.SENT, 0);
        HotspotDeliveryService service = new HotspotDeliveryService(repository, List.of(notifier));

        List<DeliveryResult> first = service.deliver("alert", "alert", "a1", "dedupe-1",
                Map.of("title", "告警一"));
        List<DeliveryResult> second = service.deliver("alert", "alert", "a1", "dedupe-1",
                Map.of("title", "告警一"));

        Assert.assertEquals("sent", first.get(0).status());
        Assert.assertFalse(first.get(0).deduped());
        Assert.assertTrue(second.get(0).deduped());
        Assert.assertEquals(1, notifier.sends.get());
        Assert.assertEquals(1, count("SELECT COUNT(*) FROM runtime_outbox WHERE projection_kind = 'runtime_outbox'"));
        Assert.assertEquals(1, count("SELECT attempts FROM runtime_outbox WHERE dedupe_key = 'dedupe-1'"));
    }

    @Test
    public void concurrentDeliveryClaimsSingleRowAndSingleSend() throws Exception {
        insertTarget("log", "content", "log", true);
        CountingNotifier notifier = new CountingNotifier(HotspotNotifier.Status.SENT, 150);
        HotspotDeliveryService firstService = new HotspotDeliveryService(repository, List.of(notifier));
        HotspotDeliveryService secondService = new HotspotDeliveryService(repository, List.of(notifier));
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<DeliveryResult>> futures = List.of(
                    pool.submit(() -> {
                        start.await();
                        return firstService.deliver("content", "selected", "s1", "same", Map.of("k", 1)).get(0);
                    }),
                    pool.submit(() -> {
                        start.await();
                        return secondService.deliver("content", "selected", "s1", "same", Map.of("k", 1)).get(0);
                    }),
                    pool.submit(() -> {
                        start.await();
                        return firstService.deliver("content", "selected", "s1", "same", Map.of("k", 1)).get(0);
                    }),
                    pool.submit(() -> {
                        start.await();
                        return secondService.deliver("content", "selected", "s1", "same", Map.of("k", 1)).get(0);
                    }));
            start.countDown();
            for (Future<DeliveryResult> future : futures) {
                Assert.assertNotNull(future.get(10, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }
        Assert.assertEquals(1, notifier.sends.get());
        Assert.assertEquals(1, count("SELECT COUNT(*) FROM runtime_outbox WHERE projection_kind = 'runtime_outbox'"));
        Assert.assertEquals(0, count("SELECT COUNT(*) FROM runtime_work_items WHERE work_class = 'delivery_lease'"));
    }

    @Test
    public void disabledChannelAndUnknownOutcomeAreRecordedWithoutAutomaticRetry() {
        insertTarget("feishu", "content", "feishu_webhook", true);
        DisabledNotifier disabled = new DisabledNotifier();
        HotspotDeliveryService skippedService = new HotspotDeliveryService(
                repository, List.of(disabled));
        DeliveryResult skipped = skippedService.deliver("content", "selected", "s1", "skip-1",
                Map.of("k", 1)).get(0);
        Assert.assertEquals("skipped", skipped.status());

        insertTarget("log", "alert", "log", true);
        CountingNotifier unknownNotifier = new CountingNotifier(HotspotNotifier.Status.UNKNOWN, 0);
        HotspotDeliveryService service = new HotspotDeliveryService(
                repository, List.of(unknownNotifier));
        DeliveryResult first = service.deliver("alert", "alert", "s1", "unknown-1",
                Map.of("k", 1)).get(0);
        DeliveryResult replay = service.deliver("alert", "alert", "s1", "unknown-1",
                Map.of("k", 1)).get(0);
        Assert.assertEquals("unknown", first.status());
        Assert.assertTrue(replay.deduped());
        Assert.assertEquals(1, unknownNotifier.sends.get());
    }

    @Test
    public void leaseIsExclusiveUntilExpiryAndStaleDeliveriesAreMarked() {
        Instant now = Instant.now();
        Assert.assertTrue(repository.acquireLease("delivery:1", "a", Duration.ofMinutes(1), now));
        Assert.assertFalse(repository.acquireLease("delivery:1", "b", Duration.ofMinutes(1), now));
        Assert.assertTrue(repository.acquireLease("delivery:1", "b", Duration.ofMinutes(1),
                now.plus(Duration.ofMinutes(2))));
        repository.releaseLease("delivery:1", "b");

        insertTarget("log", "content", "log", true);
        jdbc.update("""
                INSERT INTO runtime_outbox
                    (projection_kind, target_key, subject_kind, subject_id, dedupe_key, status, attempts,
                     created_at, updated_at)
                VALUES ('hotspot_delivery', 'log', 'selected', 's1', 'stale-sending', 'sending', 1, ?, ?)
                """, utc(now.minus(Duration.ofHours(1))), utc(now.minus(Duration.ofHours(1))));
        jdbc.update("""
                INSERT INTO runtime_outbox
                    (projection_kind, target_key, subject_kind, subject_id, dedupe_key, status, attempts,
                     created_at, updated_at)
                VALUES ('hotspot_delivery', 'log', 'selected', 's1', 'stale-pending', 'pending', 0, ?, ?)
                """, utc(now.minus(Duration.ofHours(1))), utc(now.minus(Duration.ofHours(1))));

        HotspotDeliveryService service = new HotspotDeliveryService(repository, List.of());
        Assert.assertEquals(2, service.markStaleDeliveries());
        Assert.assertEquals("unknown", jdbc.queryForObject(
                "SELECT status FROM runtime_outbox WHERE dedupe_key = 'stale-sending'", String.class));
        Assert.assertEquals("failed", jdbc.queryForObject(
                "SELECT status FROM runtime_outbox WHERE dedupe_key = 'stale-pending'", String.class));
    }

    private static void insertTarget(String key, String purpose, String kind, boolean enabled) {
        jdbc.update("""
                INSERT INTO scheduler_delivery_targets (`key`, purpose, kind, enabled, enabled_at)
                VALUES (?, ?, ?, ?, ?)
                """, key, purpose, kind, enabled ? 1 : 0,
                enabled ? utc(Instant.now()) : null);
    }

    private static int count(String sql) {
        Integer value = jdbc.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static final class CountingNotifier implements HotspotNotifier {
        private final Status status;
        private final long delayMs;
        private final AtomicInteger sends = new AtomicInteger();

        private CountingNotifier(Status status, long delayMs) {
            this.status = status;
            this.delayMs = delayMs;
        }

        @Override
        public NotifyKind kind() {
            return NotifyKind.LOG;
        }

        @Override
        public boolean enabled() {
            return true;
        }

        @Override
        public Result send(String configRef, String targetKey, Object payload) {
            sends.incrementAndGet();
            if (delayMs > 0) {
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return new Result(status, "test");
        }
    }

    private static final class DisabledNotifier implements HotspotNotifier {
        @Override
        public NotifyKind kind() {
            return NotifyKind.FEISHU_WEBHOOK;
        }

        @Override
        public boolean enabled() {
            return false;
        }

        @Override
        public Result send(String configRef, String targetKey, Object payload) {
            throw new AssertionError("disabled channel must not send");
        }
    }
}
