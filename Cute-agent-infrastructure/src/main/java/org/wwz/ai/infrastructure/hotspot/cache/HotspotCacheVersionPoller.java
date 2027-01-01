package org.wwz.ai.infrastructure.hotspot.cache;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotCacheVersionMapper;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotCacheVersionPO;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 每 1 秒读取 runtime_derived_versions，版本变化时清本地缓存。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotCacheVersionPoller {

    private final HotspotCacheVersionMapper mapper;
    private final HotspotReadCache cache;
    private final HotspotResponseCache responseCache;
    private final Map<String, Long> versions = new HashMap<>();
    private boolean initialized;

    public HotspotCacheVersionPoller(HotspotCacheVersionMapper mapper, HotspotReadCache cache,
                                     HotspotResponseCache responseCache) {
        this.mapper = mapper;
        this.cache = cache;
        this.responseCache = responseCache;
    }

    @Scheduled(fixedDelayString = "${hotspot.cache.version-poll-interval-ms:1000}")
    public synchronized void poll() {
        try {
            List<HotspotCacheVersionPO> rows = mapper.selectAllVersions();
            Map<String, Long> currentVersions = new HashMap<>();
            for (HotspotCacheVersionPO row : rows) {
                currentVersions.put(row.getScope(), row.getVersion());
            }
            if (!initialized) {
                responseCache.updateVersions(currentVersions);
                versions.putAll(currentVersions);
                initialized = true;
            } else if (!versions.equals(currentVersions)) {
                responseCache.updateVersions(currentVersions);
                Set<String> scopes = new HashSet<>(versions.keySet());
                scopes.addAll(currentVersions.keySet());
                for (String scope : scopes) {
                    if (!Objects.equals(versions.get(scope), currentVersions.get(scope))) {
                        cache.invalidateScope(scope);
                        responseCache.invalidateScope(scope);
                        log.debug("Hotspot cache invalidated scope={} version={}", scope,
                                currentVersions.get(scope));
                    }
                }
                versions.clear();
                versions.putAll(currentVersions);
            }
        } catch (Exception e) {
            log.warn("Hotspot cache version poll failed: {}", e.getMessage());
        }
    }
}
