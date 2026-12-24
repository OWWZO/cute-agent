package org.wwz.ai.infrastructure.hotspot.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.publication.HotspotResponseCachePort;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 公开响应缓存：绝对过期时间 + L0 磁盘快照。读取缓存不会延长原始 TTL。
 */
@Component
public class HotspotResponseCache implements HotspotResponseCachePort {

    private final Cache<String, CachedResponse> cache;
    private final HotspotSnapshotStore snapshots;
    private final ConcurrentHashMap<String, String> scopes = new ConcurrentHashMap<>();
    private final long staleSeconds;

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
        CachedResponse current = cache.getIfPresent(key);
        if (current != null) {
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
        CachedResponse restored = new CachedResponse(value.key(), value.scope(),
                value.body(), value.contentType(), value.etag(), value.expiresAt());
        cache.put(key, restored);
        if (value.scope() != null) {
            scopes.put(key, value.scope());
        }
        return Optional.of(restored);
    }

    @Override
    public Optional<CachedResponse> getStale(String key, Instant now) {
        Instant earliest = now.minusSeconds(staleSeconds);
        CachedResponse current = cache.getIfPresent(key);
        if (current != null && !current.expiresAt().isBefore(earliest)) {
            return Optional.of(current);
        }
        return snapshots.readStale(key, now, staleSeconds).map(value -> new CachedResponse(
                value.key(), value.scope(), value.body(), value.contentType(), value.etag(),
                value.expiresAt()));
    }

    @Override
    public void put(CachedResponse response) {
        if (response == null || response.key() == null || response.expiresAt() == null
                || !response.expiresAt().isAfter(Instant.now())) {
            return;
        }
        cache.put(response.key(), response);
        if (response.scope() != null) {
            scopes.put(response.key(), response.scope());
        }
        snapshots.write(response.key(), response.scope(), response.contentType(),
                response.etag(), response.expiresAt(), response.body());
    }

    @Override
    public long remainingTtlSeconds(String key, Instant now) {
        CachedResponse response = cache.getIfPresent(key);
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
}
