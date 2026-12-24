package org.wwz.ai.domain.hotspot.publication;

import java.time.Instant;
import java.util.Optional;

/**
 * 公开响应的进程内/L0 缓存端口。缓存条目必须携带绝对过期时间，读取时只重算剩余 TTL。
 */
public interface HotspotResponseCachePort {

    Optional<CachedResponse> get(String key, Instant now);

    void put(CachedResponse response);

    long remainingTtlSeconds(String key, Instant now);

    /**
     * 降级读取：允许返回已过期但在配置 stale 窗口内的条目，数据库短暂不可用时公开读使用。
     */
    default Optional<CachedResponse> getStale(String key, Instant now) {
        return get(key, now);
    }

    void invalidate(String key);

    void invalidateScope(String scope);

    record CachedResponse(String key, String scope, byte[] body, String contentType,
                          String etag, Instant expiresAt) {
    }
}
