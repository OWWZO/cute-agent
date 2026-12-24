package org.wwz.ai.infrastructure.hotspot.cache;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

public class HotspotReadCacheTest {

    @Test
    public void freshEntryIsServedWithoutReloading() {
        HotspotReadCache cache = cache();
        AtomicInteger loads = new AtomicInteger();

        Object first = cache.get("home", () -> {
            loads.incrementAndGet();
            return Map.of("items", 1);
        });
        Object second = cache.get("home", () -> {
            loads.incrementAndGet();
            return Map.of("items", 2);
        });

        Assert.assertSame(first, second);
        Assert.assertEquals(1, loads.get());
    }

    @Test
    public void invalidateForcesReloadAndScopeInvalidationClearsAllKeys() {
        HotspotReadCache cache = cache();
        AtomicInteger loads = new AtomicInteger();

        cache.get("home", () -> loads.incrementAndGet());
        cache.invalidate("home");
        cache.get("home", () -> loads.incrementAndGet());
        Assert.assertEquals(2, loads.get());

        cache.get("hot", () -> loads.incrementAndGet());
        cache.get("stories", () -> loads.incrementAndGet());
        cache.invalidateScope("all");
        cache.get("hot", () -> loads.incrementAndGet());
        cache.get("stories", () -> loads.incrementAndGet());
        Assert.assertEquals(6, loads.get());
    }

    private static HotspotReadCache cache() {
        HotspotProperties properties = new HotspotProperties();
        properties.getCache().setTtlSeconds(30);
        properties.getCache().setStaleSeconds(60);
        properties.getCache().setMaxEntries(100);
        return new HotspotReadCache(properties);
    }
}
