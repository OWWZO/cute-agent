package org.wwz.ai.infrastructure.hotspot.cache;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotCacheVersionMapper;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotCacheVersionPO;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 每 1 秒读取 hotspot_cache_version，版本变化时清本地缓存。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotCacheVersionPoller {

    private final HotspotCacheVersionMapper mapper;
    private final HotspotReadCache cache;
    private final HotspotResponseCache responseCache;
    private final ConcurrentHashMap<String, Long> versions = new ConcurrentHashMap<>();

    public HotspotCacheVersionPoller(HotspotCacheVersionMapper mapper, HotspotReadCache cache,
                                     HotspotResponseCache responseCache) {
        this.mapper = mapper;
        this.cache = cache;
        this.responseCache = responseCache;
    }

    @Scheduled(fixedDelayString = "${hotspot.cache.version-poll-interval-ms:1000}")
    public void poll() {
        try {
            List<HotspotCacheVersionPO> rows = mapper.selectAllVersions();
            for (HotspotCacheVersionPO row : rows) {
                Long previous = versions.put(row.getScope(), row.getVersion());
                if (previous == null || !previous.equals(row.getVersion())) {
                    cache.invalidateScope(row.getScope());
                    responseCache.invalidateScope(row.getScope());
                    log.debug("Hotspot cache invalidated scope={} version={}", row.getScope(), row.getVersion());
                }
            }
        } catch (Exception e) {
            log.warn("Hotspot cache version poll failed: {}", e.getMessage());
        }
    }
}
