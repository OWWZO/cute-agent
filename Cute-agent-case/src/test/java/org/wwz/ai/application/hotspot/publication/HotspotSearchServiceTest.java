package org.wwz.ai.application.hotspot.publication;

import org.junit.Assert;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class HotspotSearchServiceTest {

    @Test
    public void allowsFourConcurrentAndEightQueuedThenRejects() throws Exception {
        HotspotSearchService service = new HotspotSearchService();
        ExecutorService pool = Executors.newFixedThreadPool(12);
        CountDownLatch running = new CountDownLatch(4);
        CountDownLatch release = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < HotspotSearchService.CONCURRENT; i++) {
                futures.add(pool.submit(() -> service.execute(() -> {
                    running.countDown();
                    await(release);
                    return null;
                })));
            }
            Assert.assertTrue(running.await(5, TimeUnit.SECONDS));
            for (int i = 0; i < HotspotSearchService.MAX_QUEUED; i++) {
                futures.add(pool.submit(() -> service.execute(() -> null)));
            }
            waitForQueued(service, HotspotSearchService.MAX_QUEUED);

            try {
                service.execute(() -> null);
                Assert.fail("expected SEARCH_BUSY when queue is full");
            } catch (HotspotPublicException expected) {
                Assert.assertEquals(HotspotPublicException.Code.SEARCH_BUSY, expected.code());
                Assert.assertEquals(5, expected.retryAfterSeconds().intValue());
            }

            release.countDown();
            for (Future<?> future : futures) {
                future.get(5, TimeUnit.SECONDS);
            }
            Assert.assertEquals("ok", service.execute(() -> "ok"));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    private static void waitForQueued(HotspotSearchService service, int expected)
            throws Exception {
        Field field = HotspotSearchService.class.getDeclaredField("queued");
        field.setAccessible(true);
        AtomicInteger queued = (AtomicInteger) field.get(service);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (queued.get() < expected && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        Assert.assertEquals(expected, queued.get());
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
