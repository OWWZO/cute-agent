package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tool.common.WebFetchPageCache;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

public class WebFetchPageCacheTest {

    @Before
    public void clearCache() {
        WebFetchPageCache.invalidateAll();
    }

    @Test
    public void reusesSnapshotForSameUrl() throws Exception {
        AtomicInteger loads = new AtomicInteger();
        WebFetchPageCache.FetchedPageSnapshot first = WebFetchPageCache.getOrFetch(
                "https://example.com/a",
                () -> snapshot("https://example.com/a", loads), null);
        WebFetchPageCache.FetchedPageSnapshot second = WebFetchPageCache.getOrFetch(
                "https://example.com/a",
                () -> {
                    loads.incrementAndGet();
                    throw new AssertionError("命中缓存后不应再次加载");
                }, null);

        Assert.assertSame(first, second);
        Assert.assertEquals(1, loads.get());
    }

    @Test
    public void fragmentIsNormalizedButQueryIsNot() throws Exception {
        WebFetchPageCache.FetchedPageSnapshot snapshot = WebFetchPageCache.getOrFetch(
                "https://Example.com/a?x=1#top",
                () -> snapshot("https://example.com/a?x=1", new AtomicInteger()), null);

        Assert.assertSame(snapshot,
                WebFetchPageCache.getIfPresent("https://example.com/a?x=1"));
        Assert.assertNull(WebFetchPageCache.getIfPresent("https://example.com/a?x=2"));
    }

    @Test
    public void concurrentSameKeyLoadsOnce() throws Exception {
        AtomicInteger loads = new AtomicInteger();
        int threads = 8;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<?>[] futures = new Future<?>[threads];
            for (int i = 0; i < threads; i++) {
                futures[i] = executor.submit(() -> {
                    start.await();
                    WebFetchPageCache.FetchedPageSnapshot loaded = WebFetchPageCache.getOrFetch(
                            "https://example.com/concurrent",
                            () -> {
                                Thread.sleep(50);
                                return snapshot("https://example.com/concurrent", loads);
                            }, null);
                    Assert.assertEquals("body", loaded.content());
                    return null;
                });
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get();
            }
        } finally {
            executor.shutdownNow();
        }

        Assert.assertEquals(1, loads.get());
    }

    @Test
    public void loaderFailureIsNotCached() throws Exception {
        AtomicInteger loads = new AtomicInteger();
        for (int i = 0; i < 2; i++) {
            try {
                WebFetchPageCache.getOrFetch("https://example.com/failed", () -> {
                    loads.incrementAndGet();
                    throw new IllegalStateException("network down");
                }, null);
                Assert.fail("loader failure should propagate");
            } catch (IllegalStateException expected) {
                Assert.assertEquals("network down", expected.getMessage());
            }
        }

        Assert.assertEquals(2, loads.get());
        Assert.assertNull(WebFetchPageCache.getIfPresent("https://example.com/failed"));
    }

    @Test
    public void localHostIsNotCached() throws Exception {
        WebFetchPageCache.FetchedPageSnapshot snapshot = WebFetchPageCache.getOrFetch(
                "http://localhost/a",
                () -> snapshot("http://localhost/a", new AtomicInteger()), null);

        WebFetchPageCache.putSnapshot("http://localhost/a", snapshot);
        Assert.assertNull(WebFetchPageCache.getIfPresent("http://localhost/a"));
    }

    @Test
    public void publicFinalUrlIsCachedAsAlias() {
        WebFetchPageCache.FetchedPageSnapshot snapshot = snapshot(
                "https://example.com/final",
                new AtomicInteger());

        WebFetchPageCache.putSnapshot("https://example.com/original", snapshot);

        Assert.assertSame(snapshot,
                WebFetchPageCache.getIfPresent("https://example.com/original"));
        Assert.assertSame(snapshot,
                WebFetchPageCache.getIfPresent("https://example.com/final"));
    }

    @Test
    public void localFinalUrlIsNotCachedAsAlias() {
        WebFetchPageCache.FetchedPageSnapshot snapshot = snapshot(
                "http://localhost/final",
                new AtomicInteger());

        WebFetchPageCache.putSnapshot("https://example.com/original", snapshot);

        Assert.assertSame(snapshot,
                WebFetchPageCache.getIfPresent("https://example.com/original"));
        Assert.assertNull(WebFetchPageCache.getIfPresent("http://localhost/final"));
    }

    private static WebFetchPageCache.FetchedPageSnapshot snapshot(String finalUrl, AtomicInteger loads) {
        loads.incrementAndGet();
        return new WebFetchPageCache.FetchedPageSnapshot(
                finalUrl,
                200,
                "OK",
                "body",
                "markdown",
                "trafilatura",
                1,
                null,
                System.currentTimeMillis()
        );
    }
}
