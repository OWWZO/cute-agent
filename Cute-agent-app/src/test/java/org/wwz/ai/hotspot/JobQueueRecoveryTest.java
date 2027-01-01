package org.wwz.ai.hotspot;

import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.DockerClientFactory;
import org.wwz.ai.domain.hotspot.model.Job;
import org.wwz.ai.infrastructure.hotspot.dao.job.HotspotJobMapper;
import org.wwz.ai.infrastructure.hotspot.dao.job.HotspotJobPO;
import org.wwz.ai.infrastructure.hotspot.job.HotspotJobQueue;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * T122：MySQL 任务队列的并发领取、幂等、退避、租约回收和所有权栅栏。
 */
public class JobQueueRecoveryTest extends HotspotMySqlTestSupport {

    private static DataSource dataSource;
    private static JdbcTemplate jdbc;
    private static HotspotJobMapper mapper;
    private static HotspotJobQueue queue;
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
        mapper = session.getMapper(HotspotJobMapper.class);
        queue = new HotspotJobQueue(mapper);
        PlatformTransactionManager transactionManager = transactionManager(dataSource);
        transactions = new TransactionTemplate(transactionManager);
    }

    @AfterClass
    public static void stopDatabase() {
        if (MYSQL.isRunning()) {
            MYSQL.stop();
        }
    }

    @Before
    public void cleanQueue() {
        jdbc.update("DELETE FROM runtime_work_items");
    }

    @Test
    public void datasourceUsesUtcSessionTime() {
        Long offset = jdbc.queryForObject(
                "SELECT TIMESTAMPDIFF(SECOND, UTC_TIMESTAMP(), NOW(3))", Long.class);
        Assert.assertNotNull(offset);
        Assert.assertTrue("MySQL session must be UTC, offset=" + offset, Math.abs(offset) <= 1);
    }

    @Test
    public void duplicateEnqueueKeepsOneRowWhilePendingOrRunning() {
        queue.enqueue("collect", "dedupe-1", Map.of("version", 1), 5, 3,
                Instant.now().minusSeconds(1));
        queue.enqueue("collect", "dedupe-1", Map.of("version", 2), 9, 7,
                Instant.now().minusSeconds(1));

        Assert.assertEquals(1, countJobs());
        Assert.assertEquals(5, jdbc.queryForObject(
                "SELECT priority FROM runtime_work_items WHERE dedupe_key = 'dedupe-1'", Integer.class)
                .intValue());
        Assert.assertTrue(jdbc.queryForObject(
                "SELECT payload FROM runtime_work_items WHERE dedupe_key = 'dedupe-1'", String.class)
                .contains("\"version\": 1"));

        Job running = claim("collect", "worker-1", Duration.ofSeconds(30)).orElseThrow();
        queue.enqueue("collect", "dedupe-1", Map.of("version", 3), 99, 9,
                Instant.now().minusSeconds(1));

        Assert.assertEquals(1, countJobs());
        Map<String, Object> row = row(running.getId());
        Assert.assertEquals("running", row.get("status"));
        Assert.assertEquals("worker-1", row.get("locked_by"));
        Assert.assertEquals(1, ((Number) row.get("attempts")).intValue());
    }

    @Test
    public void claimHonorsPriorityAvailabilityAndReenqueueAfterTerminalState() {
        Instant now = Instant.now().minusSeconds(1);
        queue.enqueue("collect", "low", Map.of("job", "low"), 1, 3, now);
        queue.enqueue("collect", "high-future", Map.of("job", "future"), 99, 3,
                Instant.now().plusSeconds(60));
        queue.enqueue("collect", "high", Map.of("job", "high"), 10, 3, now);

        Job first = claim("collect", "worker-1", Duration.ofSeconds(30)).orElseThrow();
        Assert.assertEquals("high", first.getDedupeKey());
        queue.succeed(first.getId(), "worker-1", first.getAttempts());
        Job second = claim("collect", "worker-1", Duration.ofSeconds(30)).orElseThrow();
        Assert.assertEquals("low", second.getDedupeKey());
        queue.succeed(second.getId(), "worker-1", second.getAttempts());
        Assert.assertFalse(claim("collect", "worker-1", Duration.ofSeconds(30)).isPresent());

        queue.enqueue("collect", "high", Map.of("job", "again"), 20, 4, now);
        Map<String, Object> reset = row(first.getId());
        Assert.assertEquals("pending", reset.get("status"));
        Assert.assertEquals(0, ((Number) reset.get("attempts")).intValue());
        Assert.assertEquals(4, ((Number) reset.get("max_attempts")).intValue());
        Assert.assertEquals(20, ((Number) reset.get("priority")).intValue());
        Assert.assertNull(reset.get("locked_by"));
        Assert.assertNull(reset.get("finished_at"));
    }

    @Test
    public void skipLockedClaimsAnotherPendingJob() throws Exception {
        Instant now = Instant.now().minusSeconds(1);
        queue.enqueue("collect", "first", Map.of("job", "first"), 10, 3, now);
        queue.enqueue("collect", "second", Map.of("job", "second"), 5, 3, now);

        ExecutorService pool = Executors.newSingleThreadExecutor();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<Long> holder = pool.submit(() -> transactions.execute(status -> {
                HotspotJobPO selected = mapper.selectNextPendingForUpdate("collect");
                locked.countDown();
                await(release);
                return selected == null ? null : selected.getId();
            }));
            Assert.assertTrue(locked.await(5, TimeUnit.SECONDS));

            Job skipped = claim("collect", "worker-2", Duration.ofSeconds(30)).orElseThrow();
            Assert.assertEquals("second", skipped.getDedupeKey());

            release.countDown();
            Assert.assertNotNull(holder.get(5, TimeUnit.SECONDS));
            Job remaining = claim("collect", "worker-3", Duration.ofSeconds(30)).orElseThrow();
            Assert.assertEquals("first", remaining.getDedupeKey());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    public void concurrentClaimReturnsJobAtMostOnce() throws Exception {
        queue.enqueue("collect", "only", Map.of("job", "only"), 1, 3,
                Instant.now().minusSeconds(1));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Optional<Long>> first = pool.submit(() -> {
                start.await();
                return claim("collect", "worker-1", Duration.ofSeconds(30)).map(Job::getId);
            });
            Future<Optional<Long>> second = pool.submit(() -> {
                start.await();
                return claim("collect", "worker-2", Duration.ofSeconds(30)).map(Job::getId);
            });
            start.countDown();

            int claimed = 0;
            for (Future<Optional<Long>> result : java.util.List.of(first, second)) {
                if (result.get(5, TimeUnit.SECONDS).isPresent()) {
                    claimed++;
                }
            }
            Assert.assertEquals(1, claimed);
            Assert.assertEquals(1, countJobs());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void expiredLeaseBacksOffWithoutConsumingExtraAttemptsAndDeadLettersAtLimit() {
        queue.enqueue("collect", "lease", Map.of("job", "lease"), 1, 3,
                Instant.now().minusSeconds(1));
        Job first = claim("collect", "worker-1", Duration.ofSeconds(30)).orElseThrow();
        Assert.assertEquals(1, first.getAttempts());

        expireLease(first.getId());
        Assert.assertEquals(1, queue.recoverExpiredLeases());
        Assert.assertEquals(0, queue.deadLetterExpiredLeases());
        Map<String, Object> firstRecovery = row(first.getId());
        Assert.assertEquals("pending", firstRecovery.get("status"));
        Assert.assertEquals(1, ((Number) firstRecovery.get("attempts")).intValue());
        Assert.assertEquals("lease expired", firstRecovery.get("last_error"));
        assertBackoffSeconds(first.getId(), 10);

        makeAvailableNow(first.getId());
        Job second = claim("collect", "worker-2", Duration.ofSeconds(30)).orElseThrow();
        Assert.assertEquals(2, second.getAttempts());
        expireLease(second.getId());
        Assert.assertEquals(1, queue.recoverExpiredLeases());
        assertBackoffSeconds(second.getId(), 20);
        Assert.assertEquals(2, ((Number) row(second.getId()).get("attempts")).intValue());

        makeAvailableNow(second.getId());
        Job third = claim("collect", "worker-3", Duration.ofSeconds(30)).orElseThrow();
        Assert.assertEquals(3, third.getAttempts());
        expireLease(third.getId());
        Assert.assertEquals(0, queue.recoverExpiredLeases());
        Assert.assertEquals(1, queue.deadLetterExpiredLeases());

        Map<String, Object> dead = row(third.getId());
        Assert.assertEquals("dead", dead.get("status"));
        Assert.assertEquals(3, ((Number) dead.get("attempts")).intValue());
        Assert.assertNotNull(dead.get("finished_at"));
        Assert.assertFalse(queue.succeed(third.getId(), "worker-3", 3));
        Assert.assertFalse(queue.fail(third.getId(), "worker-3", 3, 3,
                "late", Instant.now()));
    }

    @Test
    public void staleWorkerCannotRenewCompleteOrFailReclaimedJob() {
        queue.enqueue("collect", "fence", Map.of("job", "fence"), 1, 5,
                Instant.now().minusSeconds(1));
        Job stale = claim("collect", "worker-old", Duration.ofSeconds(30)).orElseThrow();

        expireLease(stale.getId());
        Assert.assertEquals(1, queue.recoverExpiredLeases());
        makeAvailableNow(stale.getId());
        Job reclaimed = claim("collect", "worker-new", Duration.ofSeconds(30)).orElseThrow();
        Assert.assertEquals(2, reclaimed.getAttempts());

        Assert.assertFalse(queue.renewLease(stale.getId(), "worker-old", 1, Duration.ofSeconds(30)));
        Assert.assertFalse(queue.succeed(stale.getId(), "worker-old", 1));
        Assert.assertFalse(queue.fail(stale.getId(), "worker-old", 1, 5,
                "stale failure", Instant.now()));
        Assert.assertEquals("worker-new", row(stale.getId()).get("locked_by"));
        Assert.assertEquals("running", row(stale.getId()).get("status"));

        Assert.assertTrue(queue.renewLease(stale.getId(), "worker-new", 2,
                Duration.ofSeconds(60)));
        Assert.assertTrue(queue.succeed(stale.getId(), "worker-new", 2));
        Assert.assertEquals("succeeded", row(stale.getId()).get("status"));
    }

    @Test
    public void failMovesToRetryOrDeadAndRejectsWrongOwner() {
        queue.enqueue("collect", "fail-retry", Map.of("job", "retry"), 1, 5,
                Instant.now().minusSeconds(1));
        Job retry = claim("collect", "worker-1", Duration.ofSeconds(30)).orElseThrow();
        Instant availableAt = Instant.now().plusSeconds(45);
        Assert.assertFalse(queue.fail(retry.getId(), "worker-x", 1, 5,
                "wrong owner", availableAt));
        Assert.assertTrue(queue.fail(retry.getId(), "worker-1", 1, 5,
                "transient", availableAt));
        Map<String, Object> pending = row(retry.getId());
        Assert.assertEquals("pending", pending.get("status"));
        Assert.assertEquals("transient", pending.get("last_error"));
        Assert.assertNull(pending.get("locked_by"));
        Assert.assertTrue(jdbc.queryForObject(
                "SELECT TIMESTAMPDIFF(SECOND, NOW(3), available_at) BETWEEN 40 AND 45 "
                        + "FROM runtime_work_items WHERE legacy_id = ?", Boolean.class, retry.getId()));

        queue.enqueue("dead-queue", "fail-dead", Map.of("job", "dead"), 1, 1,
                Instant.now().minusSeconds(1));
        Job last = claim("dead-queue", "worker-2", Duration.ofSeconds(30)).orElseThrow();
        Assert.assertTrue(queue.fail(last.getId(), "worker-2", 1, 1,
                "permanent", Instant.now()));
        Assert.assertEquals("dead", row(last.getId()).get("status"));
    }

    private static Optional<Job> claim(String queueName, String worker, Duration lease) {
        return transactions.execute(status -> queue.claimNext(queueName, worker, lease));
    }

    private static void expireLease(Long id) {
        jdbc.update("UPDATE runtime_work_items SET lease_expires_at = TIMESTAMPADD(SECOND, -1, NOW(3)) "
                + "WHERE id = ?", id);
    }

    private static void makeAvailableNow(Long id) {
        jdbc.update("UPDATE runtime_work_items SET available_at = TIMESTAMPADD(SECOND, -1, NOW(3)) "
                + "WHERE id = ?", id);
    }

    private static void assertBackoffSeconds(Long id, int expected) {
        Long seconds = jdbc.queryForObject(
                "SELECT TIMESTAMPDIFF(SECOND, NOW(3), available_at) FROM runtime_work_items WHERE legacy_id = ?",
                Long.class, id);
        Assert.assertNotNull(seconds);
        Assert.assertTrue("expected ~" + expected + "s backoff but was " + seconds + "s",
                seconds >= expected - 2 && seconds <= expected);
    }

    private static Map<String, Object> row(Long id) {
        return jdbc.queryForMap("SELECT * FROM runtime_work_items WHERE legacy_id = ?", id);
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("timed out waiting for latch");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static int countJobs() {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM runtime_work_items WHERE queue IS NOT NULL", Integer.class);
        return count == null ? 0 : count;
    }
}
