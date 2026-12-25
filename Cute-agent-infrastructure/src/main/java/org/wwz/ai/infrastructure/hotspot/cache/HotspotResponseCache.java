package org.wwz.ai.infrastructure.hotspot.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.publication.HotspotResponseCachePort;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 公开响应缓存：绝对过期时间 + L0 磁盘快照。读取缓存不会延长原始 TTL。
 */
@Component
public class HotspotResponseCache implements HotspotResponseCachePort {

    private final Cache<String, CacheEntry> cache;
    private final HotspotSnapshotStore snapshots;
    private final ConcurrentHashMap<String, String> scopes = new ConcurrentHashMap<>();
    private final long staleSeconds;
    private volatile Map<String, Long> versions = Map.of();
    private volatile boolean versionsInitialized;

    public HotspotResponseCache(HotspotProperties properties, HotspotSnapshotStore snapshots) {
        this.snapshots = snapshots;
        this.staleSeconds = Math.max(0L, properties.getCache().getStaleSeconds());
        this.cache = Caffeine.newBuilder()
                .maximumSize(Math.max(1L, properties.getCache().getMaxEntries()))
                .expireAfterWrite(7, TimeUnit.DAYS)
                .build();
    }

    @Override
    public Optional<CachedResponse> get(String key, Instant now) {
        CacheEntry entry = cache.getIfPresent(key);
        if (entry != null && !matches(entry.response().scope(), entry.versions(),
                entry.versioned())) {
            invalidate(key);
            entry = null;
        }
        if (entry != null) {
            CachedResponse current = entry.response();
            if (current.expiresAt().isAfter(now)) {
                return Optional.of(current);
            }
            // 过期条目保留在内存与 L0 中，数据库短暂不可用时由 getStale 兜底。
            return Optional.empty();
        }
        Optional<HotspotSnapshotStore.Snapshot> snapshot = snapshots.read(key, now);
        if (snapshot.isEmpty()) {
            return Optional.empty();
        }
        HotspotSnapshotStore.Snapshot value = snapshot.get();
        if (!matches(value.scope(), value.versions(), value.versions() != null)) {
            return Optional.empty();
        }
        CachedResponse restored = new CachedResponse(value.key(), value.scope(),
                value.body(), value.contentType(), value.etag(), value.expiresAt());
        cache.put(key, new CacheEntry(restored, value.versions(), value.versions() != null));
        if (value.scope() != null) {
            scopes.put(key, value.scope());
        }
        return Optional.of(restored);
    }

    @Override
    public Optional<CachedResponse> getStale(String key, Instant now) {
        Instant earliest = now.minusSeconds(staleSeconds);
        CacheEntry entry = cache.getIfPresent(key);
        if (entry != null && !matches(entry.response().scope(), entry.versions(),
                entry.versioned())) {
            invalidate(key);
            entry = null;
        }
        CachedResponse current = entry == null ? null : entry.response();
        if (current != null && !current.expiresAt().isBefore(earliest)) {
            return Optional.of(current);
        }
        return snapshots.readStale(key, now, staleSeconds)
                .filter(value -> matches(value.scope(), value.versions(),
                        value.versions() != null))
                .map(value -> new CachedResponse(value.key(), value.scope(), value.body(),
                        value.contentType(), value.etag(), value.expiresAt()));
    }

    @Override
    public void put(CachedResponse response) {
        if (response == null || response.key() == null || response.expiresAt() == null
                || !response.expiresAt().isAfter(Instant.now())) {
            return;
        }
        Map<String, Long> versionStamp = versionsInitialized
                ? versionStampFor(response.scope()) : Map.of();
        cache.put(response.key(), new CacheEntry(response, versionStamp, versionsInitialized));
        if (response.scope() != null) {
            scopes.put(response.key(), response.scope());
        }
        snapshots.write(response.key(), response.scope(), response.contentType(),
                response.etag(), response.expiresAt(), response.body(), versionStamp);
    }

    @Override
    public long remainingTtlSeconds(String key, Instant now) {
        CacheEntry entry = cache.getIfPresent(key);
        CachedResponse response = entry == null ? null : entry.response();
        if (response == null || !response.expiresAt().isAfter(now)) {
            return 0L;
        }
        return Math.max(0L, Duration.between(now, response.expiresAt()).getSeconds());
    }

    @Override
    public void invalidate(String key) {
        cache.invalidate(key);
        scopes.remove(key);
        snapshots.delete(key);
    }

    public void updateVersions(Map<String, Long> currentVersions) {
        versions = Map.copyOf(currentVersions);
        if (!versionsInitialized) {
            versionsInitialized = true;
            for (Map.Entry<String, CacheEntry> entry : cache.asMap().entrySet()) {
                CacheEntry cached = entry.getValue();
                if (!matches(cached.response().scope(), cached.versions(), cached.versioned())) {
                    invalidate(entry.getKey());
                }
            }
        }
    }

    @Override
    public void invalidateScope(String scope) {
        if (scope == null || scope.isBlank() || "all".equals(scope)) {
            cache.invalidateAll();
            for (String key : scopes.keySet()) {
                snapshots.delete(key);
            }
            scopes.clear();
            return;
        }
        scopes.entrySet().removeIf(entry -> {
            if (scope.equals(entry.getValue()) || "all".equals(entry.getValue())) {
                cache.invalidate(entry.getKey());
                snapshots.delete(entry.getKey());
                return true;
            }
            return false;
        });
    }

    private boolean matches(String scope, Map<String, Long> stamp, boolean versioned) {
        return !versionsInitialized || versioned && stamp.equals(versionStampFor(scope));
    }

    private Map<String, Long> versionStampFor(String scope) {
        if (scope == null || scope.isBlank() || "all".equals(scope)) {
            return versions;
        }
        Map<String, Long> stamp = new HashMap<>();
        stamp.put(scope, versions.getOrDefault(scope, 0L));
        stamp.put("all", versions.getOrDefault("all", 0L));
        return Map.copyOf(stamp);
    }

    private record CacheEntry(CachedResponse response, Map<String, Long> versions,
                              boolean versioned) {
    }
}
