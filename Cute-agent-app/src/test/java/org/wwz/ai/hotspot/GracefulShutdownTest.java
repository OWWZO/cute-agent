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
import org.wwz.ai.application.hotspot.job.HotspotJobDispatcher;
import org.wwz.ai.application.hotspot.job.HotspotJobHandler;
import org.wwz.ai.application.hotspot.operations.HotspotHeartbeatService;
import org.wwz.ai.application.hotspot.operations.HotspotWorkerLifecycle;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.model.Job;
import org.wwz.ai.infrastructure.hotspot.dao.job.HotspotJobMapper;
import org.wwz.ai.infrastructure.hotspot.job.HotspotJobQueue;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.mockito.Mockito.mock;

/**
 * T139：单进程停机时排空已领取批次，并验证租约恢复后的所有权栅栏。
 */
public class GracefulShutdownTest extends HotspotMySqlTestSupport {

    private static DataSource dataSource;
    private static JdbcTemplate jdbc;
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
        queue = new HotspotJobQueue(session.getMapper(HotspotJobMapper.class));
        transactions = new TransactionTemplate(transactionManager(dataSource));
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
    public void shutdownDrainsClaimedJobAndDoesNotClaimNextBatch() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicInteger sideEffects = new AtomicInteger();
        HotspotJobHandler handler = handler("collect", job -> {
            if ("first".equals(job.getDedupeKey())) {
                firstStarted.countDown();
                await(releaseFirst);
            }
            sideEffects.incrementAndGet();
        });
        HotspotJobDispatcher dispatcher = new HotspotJobDispatcher(queue, List.of(handler));
        HotspotWorkerLifecycle lifecycle = lifecycle(dispatcher, 30);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            enqueue("first", 10);
            enqueue("second", 5);
            Future<Integer> poll = pool.submit(() -> pollOnce(dispatcher, lifecycle,
                    "worker-1", Duration.ofSeconds(30), 10));
            Assert.assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
            Assert.assertEquals("worker-1", jdbc.queryForObject(
                    "SELECT locked_by FROM runtime_work_items WHERE dedupe_key = 'first'", String.class));

            CompletableFuture<Void> shutdown = CompletableFuture.runAsync(lifecycle::shutdown);
            waitUntilStoppedAccepting(lifecycle);
            Assert.assertFalse(shutdown.isDone());

            releaseFirst.countDown();
            poll.get(5, TimeUnit.SECONDS);
            shutdown.get(5, TimeUnit.SECONDS);

            Assert.assertEquals(1, sideEffects.get());
            Assert.assertEquals("succeeded", rowStatus("first"));
            Assert.assertEquals("pending", rowStatus("second"));
            Assert.assertEquals(0, pollOnce(dispatcher, lifecycle,
                    "worker-1", Duration.ofSeconds(30), 10));

            HotspotJobDispatcher restartedDispatcher =
                    new HotspotJobDispatcher(queue, List.of(handler));
            try {
                HotspotWorkerLifecycle restarted = lifecycle(restartedDispatcher, 30);
                Assert.assertEquals(1, pollOnce(restartedDispatcher, restarted,
                        "worker-2", Duration.ofSeconds(30), 10));
                Assert.assertEquals("succeeded", rowStatus("second"));
                Assert.assertEquals(2, sideEffects.get());
            } finally {
                restartedDispatcher.shutdown();
            }
        } finally {
            releaseFirst.countDown();
            pool.shutdownNow();
            dispatcher.shutdown();
        }
    }

    @Test
    public void expiredLeaseMakesUnfinishedJobClaimableAndFencesStaleCompletion() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger oldWorkerEffects = new AtomicInteger();
        HotspotJobHandler handler = handler("collect", job -> {
            started.countDown();
            await(release);
            oldWorkerEffects.incrementAndGet();
        });
        HotspotJobDispatcher dispatcher = new HotspotJobDispatcher(queue, List.of(handler));
        HotspotWorkerLifecycle lifecycle = lifecycle(dispatcher, 1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            enqueue("unfinished", 1);
            Future<Integer> poll = pool.submit(() -> pollOnce(dispatcher, lifecycle,
                    "worker-old", Duration.ofMillis(250), 1));
            Assert.assertTrue(started.await(5, TimeUnit.SECONDS));
            Long id = jdbc.queryForObject(
                    "SELECT legacy_id FROM runtime_work_items WHERE dedupe_key = 'unfinished'", Long.class);
            Assert.assertNotNull(id);

            Thread.sleep(350);
            Assert.assertEquals(1, queue.recoverExpiredLeases());
            Assert.assertEquals("pending", rowStatus("unfinished"));
            jdbc.update("UPDATE runtime_work_items SET available_at = TIMESTAMPADD(SECOND, -1, NOW(3)) "
                    + "WHERE id = ?", id);
            Job reclaimed = transactions.execute(status ->
                    queue.claimNext("collect", "worker-new", Duration.ofSeconds(30))).orElseThrow();
            Assert.assertEquals("unfinished", reclaimed.getDedupeKey());
            Assert.assertEquals(2, reclaimed.getAttempts());

            release.countDown();
            poll.get(5, TimeUnit.SECONDS);

            Assert.assertEquals(1, oldWorkerEffects.get());
            Map<String, Object> stillOwnedByNewWorker =
                    jdbc.queryForMap("SELECT * FROM runtime_work_items WHERE legacy_id = ?", id);
            Assert.assertEquals("running", stillOwnedByNewWorker.get("status"));
            Assert.assertEquals("worker-new", stillOwnedByNewWorker.get("locked_by"));
            Assert.assertEquals(2, ((Number) stillOwnedByNewWorker.get("attempts")).intValue());
            Assert.assertTrue(queue.succeed(id, "worker-new", 2));
        } finally {
            release.countDown();
            pool.shutdownNow();
            dispatcher.shutdown();
        }
    }

    private static HotspotJobHandler handler(String queueName, JobAction action) {
        return new HotspotJobHandler() {
            @Override
            public String queue() {
                return queueName;
            }

            @Override
            public void handle(Job job) {
                action.run(job);
            }
        };
    }

    private static HotspotWorkerLifecycle lifecycle(HotspotJobDispatcher dispatcher,
                                                     int gracefulSeconds) {
        HotspotProperties properties = new HotspotProperties();
        properties.getWorker().setGracefulShutdownSeconds(gracefulSeconds);
        return new HotspotWorkerLifecycle(mock(HotspotHeartbeatService.class), properties, dispatcher);
    }

    private static int pollOnce(HotspotJobDispatcher dispatcher, HotspotWorkerLifecycle lifecycle,
                                String workerId, Duration lease, int batchSize) {
        if (!lifecycle.tryBeginWork()) {
            return 0;
        }
        try {
            return dispatcher.dispatchAvailable(workerId, lease, batchSize, lifecycle::isRunning);
        } finally {
            lifecycle.endWork();
        }
    }

    private static void enqueue(String key, int priority) {
        queue.enqueue("collect", key, Map.of("key", key), priority, 5,
                Instant.now().minusSeconds(1));
    }

    private static String rowStatus(String key) {
        return jdbc.queryForObject(
                "SELECT status FROM runtime_work_items WHERE dedupe_key = ?", String.class, key);
    }

    private static void waitUntilStoppedAccepting(HotspotWorkerLifecycle lifecycle)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (lifecycle.isRunning() && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        Assert.assertFalse(lifecycle.isRunning());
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

    @FunctionalInterface
    private interface JobAction {
        void run(Job job);
    }
}
