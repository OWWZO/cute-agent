package org.wwz.ai.application.agent.favicon;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.conversation.favicon.FaviconFetchPort;
import org.wwz.ai.domain.agent.conversation.favicon.FaviconResolver;
import org.wwz.ai.domain.agent.conversation.favicon.FaviconResource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class FaviconApplicationServiceTest {

    private static final byte[] ICO_BYTES = new byte[]{0, 0, 1, 0, 1, 0, 16, 16};

    @Test
    public void cachesResolvedIconAcrossRepeatedLookups() throws Exception {
        List<String> requested = new ArrayList<>();
        FaviconFetchPort port = (url, maxRedirects, maxBytes) -> {
            requested.add(url);
            if ("https://example.com/favicon.ico".equals(url)) {
                return new FaviconFetchPort.Result(200, "image/x-icon", url, ICO_BYTES, false);
            }
            return new FaviconFetchPort.Result(404, "text/html", url, new byte[0], false);
        };
        FaviconApplicationService service =
                new FaviconApplicationService(new FaviconResolver(port), tempCacheDir());

        Optional<FaviconResource> first = service.resolve("example.com");
        int afterFirst = requested.size();
        Optional<FaviconResource> second = service.resolve("EXAMPLE.COM ");

        Assert.assertTrue(first.isPresent());
        Assert.assertTrue(second.isPresent());
        Assert.assertArrayEquals(ICO_BYTES, second.get().bytes());
        Assert.assertEquals(afterFirst, requested.size());
    }

    @Test
    public void negativeResultIsCachedAndBlankDomainDoesNotFetch() throws Exception {
        List<String> requested = new ArrayList<>();
        FaviconFetchPort port = (url, maxRedirects, maxBytes) -> {
            requested.add(url);
            return new FaviconFetchPort.Result(404, "text/html", url, new byte[0], false);
        };
        FaviconApplicationService service =
                new FaviconApplicationService(new FaviconResolver(port), tempCacheDir());

        Assert.assertTrue(service.resolve("example.com").isEmpty());
        int afterFirst = requested.size();
        Assert.assertTrue(afterFirst > 0);
        Assert.assertTrue(service.resolve("example.com").isEmpty());
        Assert.assertEquals(afterFirst, requested.size());

        Assert.assertTrue(service.resolve(" ").isEmpty());
        Assert.assertEquals(afterFirst, requested.size());
    }

    @Test
    public void persistsResolvedIconAcrossServiceInstances() throws Exception {
        String cacheDir = tempCacheDir();
        FaviconFetchPort firstPort = (url, maxRedirects, maxBytes) -> {
            if ("https://example.com/favicon.ico".equals(url)) {
                return new FaviconFetchPort.Result(200, "image/x-icon", url, ICO_BYTES, false);
            }
            return new FaviconFetchPort.Result(404, "text/html", url, new byte[0], false);
        };
        FaviconApplicationService first =
                new FaviconApplicationService(new FaviconResolver(firstPort), cacheDir);
        Assert.assertTrue(first.resolve("example.com").isPresent());

        FaviconFetchPort failingPort = (url, maxRedirects, maxBytes) -> {
            throw new AssertionError("disk cache should avoid outbound fetch: " + url);
        };
        FaviconApplicationService second =
                new FaviconApplicationService(new FaviconResolver(failingPort), cacheDir);
        Optional<FaviconResource> restored = second.resolve("example.com");

        Assert.assertTrue(restored.isPresent());
        Assert.assertArrayEquals(ICO_BYTES, restored.get().bytes());
        Assert.assertEquals("image/x-icon", restored.get().contentType());
    }

    @Test
    public void coalescesConcurrentLookupsForSameDomain() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        FaviconFetchPort port = (url, maxRedirects, maxBytes) -> {
            calls.incrementAndGet();
            entered.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new AssertionError("release latch timed out");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new java.io.IOException("interrupted", e);
            }
            if ("https://example.com/favicon.ico".equals(url)) {
                return new FaviconFetchPort.Result(200, "image/x-icon", url, ICO_BYTES, false);
            }
            return new FaviconFetchPort.Result(404, "text/html", url, new byte[0], false);
        };
        FaviconApplicationService service =
                new FaviconApplicationService(new FaviconResolver(port), tempCacheDir());
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Optional<FaviconResource>> first = executor.submit(() -> service.resolve("example.com"));
            Assert.assertTrue(entered.await(5, TimeUnit.SECONDS));
            CountDownLatch secondStarted = new CountDownLatch(1);
            Future<Optional<FaviconResource>> second = executor.submit(() -> {
                secondStarted.countDown();
                return service.resolve("example.com");
            });
            Assert.assertTrue(secondStarted.await(5, TimeUnit.SECONDS));
            Thread.sleep(100);
            release.countDown();

            Assert.assertTrue(first.get(5, TimeUnit.SECONDS).isPresent());
            Assert.assertTrue(second.get(5, TimeUnit.SECONDS).isPresent());
            Assert.assertEquals(1, calls.get());
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    private static String tempCacheDir() throws Exception {
        Path dir = Files.createTempDirectory("favicon-cache-test");
        return dir.toString();
    }
}
