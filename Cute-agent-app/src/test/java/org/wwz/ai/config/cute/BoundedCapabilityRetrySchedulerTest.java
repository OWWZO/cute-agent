package org.wwz.ai.config.cute;

import org.junit.Assert;
import org.junit.Test;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class BoundedCapabilityRetrySchedulerTest {

    @Test
    public void concurrentSchedulesNeverLoseOrStrandPendingEntries() throws Exception {
        BoundedCapabilityRetryScheduler scheduler = new BoundedCapabilityRetryScheduler();
        ExecutorService workers = Executors.newFixedThreadPool(4);
        AtomicInteger executed = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(200);
        try {
            for (int index = 0; index < 200; index++) {
                workers.submit(() -> scheduler.schedule("same-capability", Duration.ZERO, () -> {
                    executed.incrementAndGet();
                    done.countDown();
                }));
            }
            // 只有最后一次调度不会被后续调度取消；至少它必须执行，不能整组丢失。
            Assert.assertTrue("最后一次重试必须执行",
                    awaitTrue(() -> executed.get() > 0, 5_000));
            Assert.assertTrue("pending 中不应残留已完成的 future",
                    awaitTrue(() -> pendingMap(scheduler).isEmpty(), 5_000));
        } finally {
            workers.shutdownNow();
            scheduler.destroy();
        }
    }

    @Test
    public void schedulingAgainAfterImmediateRunStillExecutesTheNewRetry() throws Exception {
        BoundedCapabilityRetryScheduler scheduler = new BoundedCapabilityRetryScheduler();
        try {
            CountDownLatch first = new CountDownLatch(1);
            scheduler.schedule("cap", Duration.ZERO, first::countDown);
            Assert.assertTrue(first.await(5, TimeUnit.SECONDS));
            Assert.assertTrue(awaitTrue(() -> pendingMap(scheduler).isEmpty(), 5_000));

            CountDownLatch second = new CountDownLatch(1);
            scheduler.schedule("cap", Duration.ZERO, second::countDown);
            Assert.assertTrue(second.await(5, TimeUnit.SECONDS));
            Assert.assertTrue(awaitTrue(() -> pendingMap(scheduler).isEmpty(), 5_000));
        } finally {
            scheduler.destroy();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, ?> pendingMap(BoundedCapabilityRetryScheduler scheduler) {
        try {
            Field field = BoundedCapabilityRetryScheduler.class.getDeclaredField("pending");
            field.setAccessible(true);
            return (Map<String, ?>) field.get(scheduler);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static boolean awaitTrue(java.util.function.BooleanSupplier condition, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(10);
        }
        return condition.getAsBoolean();
    }
}
