package org.wwz.ai.infrastructure.hotspot.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * 进程内读缓存：fresh TTL + stale-while-revalidate + singleflight。
 */
@Slf4j
@Component
public class HotspotReadCache {

    private final Cache<String, Entry> cache;
    private final ConcurrentHashMap<String, CompletableFuture<Entry>> inFlight = new ConcurrentHashMap<>();
    private final long freshTtlMs;
    private final long staleTtlMs;

    public HotspotReadCache(HotspotProperties properties) {
        this.freshTtlMs = Math.max(1000L, properties.getCache().getTtlSeconds() * 1000L);
        this.staleTtlMs = Math.max(freshTtlMs, properties.getCache().getStaleSeconds() * 1000L);
        this.cache = Caffeine.newBuilder()
                .maximumSize(Math.max(1L, properties.getCache().getMaxEntries()))
                .expireAfterWrite(staleTtlMs, TimeUnit.MILLISECONDS)
                .build();
    }

    public Object get(String key, Supplier<Object> loader) {
        long now = System.currentTimeMillis();
        Entry entry = cache.getIfPresent(key);
        if (entry != null && entry.freshUntil() > now) {
            return entry.value();
        }
        if (entry != null && entry.staleUntil() > now) {
            refreshAsync(key, loader);
            return entry.value();
        }
        return load(key, loader).value();
    }

    public void invalidate(String key) {
        cache.invalidate(key);
    }

    public void invalidateScope(String scope) {
        cache.invalidateAll();
    }

    public long estimatedSize() {
        cache.cleanUp();
        return cache.estimatedSize();
    }

    private Entry load(String key, Supplier<Object> loader) {
        CompletableFuture<Entry> future = new CompletableFuture<>();
        CompletableFuture<Entry> existing = inFlight.putIfAbsent(key, future);
        if (existing != null) {
            return existing.join();
        }
        try {
            Entry loaded = newEntry(loader.get());
            cache.put(key, loaded);
            future.complete(loaded);
            return loaded;
        } catch (RuntimeException e) {
            future.completeExceptionally(e);
            throw e;
        } finally {
            inFlight.remove(key, future);
        }
    }

    private void refreshAsync(String key, Supplier<Object> loader) {
        if (inFlight.containsKey(key)) {
            return;
        }
        CompletableFuture<Entry> future = new CompletableFuture<>();
        if (inFlight.putIfAbsent(key, future) != null) {
            return;
        }
        CompletableFuture.runAsync(() -> {
            try {
                Entry loaded = newEntry(loader.get());
                cache.put(key, loaded);
                future.complete(loaded);
            } catch (RuntimeException e) {
                future.completeExceptionally(e);
                log.warn("Hotspot cache refresh failed for key {}: {}", key, e.getMessage());
            } finally {
                inFlight.remove(key, future);
            }
        });
    }

    private Entry newEntry(Object value) {
        long now = System.currentTimeMillis();
        return new Entry(value, now + freshTtlMs, now + staleTtlMs);
    }

    private record Entry(Object value, long freshUntil, long staleUntil) {
    }
}
