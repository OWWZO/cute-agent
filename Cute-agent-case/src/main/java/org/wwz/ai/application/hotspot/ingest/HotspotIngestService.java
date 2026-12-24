package org.wwz.ai.application.hotspot.ingest;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.content.HotspotArticleUpsertService;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.content.ArticleIdentity;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.operations.HotspotIngestRepository;
import org.wwz.ai.domain.hotspot.source.SourceCandidate;
import org.wwz.ai.domain.hotspot.source.port.HotspotSourceRepository;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.BodyStatus;
import org.wwz.ai.types.hotspot.enums.ParticipationMode;
import org.wwz.ai.types.hotspot.enums.SourceHealth;
import org.wwz.ai.types.hotspot.enums.SourceKind;
import org.wwz.ai.types.hotspot.enums.Tier;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 外部推送入口：令牌、客户端限流、批量上限、自动创建 isolated 信源并落 ingest 事件。
 */
@Service
public class HotspotIngestService {

    public static final int MAX_ITEMS = 50;
    public static final int DEFAULT_REQUESTS_PER_MINUTE = 10;
    public static final int MIN_TOKEN_LENGTH = 16;
    private static final Set<String> PLACEHOLDER_TOKENS = Set.of(
            "change-me", "changeme", "replace-me", "placeholder", "test",
            "dev", "your-token", "your-ingest-token", "secret", "token");

    private final HotspotProperties properties;
    private final HotspotSourceRepository sourceRepository;
    private final HotspotArticleUpsertService articleService;
    private final HotspotIngestRepository ingestRepository;
    private final Map<String, Deque<Long>> clientWindows = new ConcurrentHashMap<>();

    public HotspotIngestService(HotspotProperties properties,
                                HotspotSourceRepository sourceRepository,
                                HotspotArticleUpsertService articleService,
                                HotspotIngestRepository ingestRepository) {
        this.properties = properties;
        this.sourceRepository = sourceRepository;
        this.articleService = articleService;
        this.ingestRepository = ingestRepository;
    }

    public int ingest(String authorization, String client, JSONObject body) {
        String clientKey = client == null || client.isBlank() ? "unknown" : HotspotJson.truncate(client.trim(), 128);
        try {
            assertAuthorized(authorization);
            assertRateLimit(clientKey);
            String sourceId = body == null ? null : body.getString("sourceId");
            if (sourceId == null || sourceId.isBlank()) {
                throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "sourceId and items[] required");
            }
            JSONArray items = body.getJSONArray("items");
            if (items == null || items.isEmpty()) {
                throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "sourceId and items[] required");
            }
            if (items.size() > MAX_ITEMS) {
                throw new HotspotException(HotspotErrorCode.PAYLOAD_TOO_LARGE,
                        "items[] exceeds max " + MAX_ITEMS + " per request");
            }
            Source source = ensureSource(sourceId.trim(), body.getString("sourceName"));
            Set<String> seen = new LinkedHashSet<>();
            int created = 0;
            for (Object entry : items) {
                if (!(entry instanceof JSONObject item)) {
                    continue;
                }
                String title = HotspotJson.collapse(item.getString("title"));
                String rawUrl = item.getString("url") == null ? "" : item.getString("url").trim();
                if (title.isBlank() || rawUrl.isBlank()) {
                    continue;
                }
                String normalized = ArticleIdentity.normalizeUrl(rawUrl, false);
                if (normalized == null || !seen.add(normalized)) {
                    continue;
                }
                Instant publishedAt = parseInstant(item.getString("publishedAt"));
                JSONObject raw = item.getJSONObject("raw");
                JSONObject meta = raw == null ? null : raw.getJSONObject("_aihot");
                String backfillReason = null;
                if (meta != null && meta.getBooleanValue("backfill")) {
                    backfillReason = "ingest-backfill";
                } else if (meta != null && meta.getBooleanValue("baseline")) {
                    backfillReason = "ingest-baseline";
                }
                HotspotArticleUpsertService.UpsertResult result = articleService.upsert(source,
                        SourceCandidate.builder()
                                .url(rawUrl)
                                .title(title)
                                .author(HotspotJson.truncate(item.getString("author"), 200))
                                .publishedAt(publishedAt)
                                .bodyStatus(BodyStatus.PENDING)
                                .backfillReason(backfillReason)
                                .raw(raw)
                                .build(), "ingest");
                if (result.isCreated()) {
                    created++;
                }
            }
            Instant now = Instant.now();
            Source refreshed = copy(source).lastFetchAt(now).lastOkAt(now).updatedAt(now).build();
            sourceRepository.update(refreshed);
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("sourceId", source.getId());
            summary.put("received", items.size());
            summary.put("created", created);
            ingestRepository.insertEvent("ingest-items", "items", "ok", summary, null);
            return created;
        } catch (HotspotException e) {
            if (e.getErrorCode() != HotspotErrorCode.UNAUTHORIZED) {
                ingestRepository.insertEvent(clientKey, "items", "failed", null, e.getMessage());
            }
            throw e;
        } catch (RuntimeException e) {
            ingestRepository.insertEvent(clientKey, "items", "failed", null,
                    HotspotJson.truncate(e.getMessage(), 2000));
            throw e;
        }
    }

    private void assertAuthorized(String authorization) {
        String configured = properties.getIngestToken();
        if (configured == null || configured.isBlank()
                || configured.trim().length() < MIN_TOKEN_LENGTH
                || PLACEHOLDER_TOKENS.contains(configured.trim().toLowerCase())) {
            throw new HotspotException(HotspotErrorCode.UNAUTHORIZED, "ingest token is not configured");
        }
        if (authorization == null || authorization.length() < 8
                || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            throw new HotspotException(HotspotErrorCode.UNAUTHORIZED, "Bearer token required");
        }
        String token = authorization.substring(7).trim();
        if (token.isEmpty() || PLACEHOLDER_TOKENS.contains(token.toLowerCase())
                || !MessageDigest.isEqual(
                token.getBytes(StandardCharsets.UTF_8),
                configured.trim().getBytes(StandardCharsets.UTF_8))) {
            throw new HotspotException(HotspotErrorCode.UNAUTHORIZED, "invalid ingest token");
        }
    }

    private void assertRateLimit(String client) {
        int limit = properties.getIngestRateLimitPerMinute() > 0
                ? properties.getIngestRateLimitPerMinute() : DEFAULT_REQUESTS_PER_MINUTE;
        long now = System.currentTimeMillis();
        Deque<Long> window = clientWindows.computeIfAbsent(client, key -> new ArrayDeque<>());
        synchronized (window) {
            while (!window.isEmpty() && now - window.peekFirst() >= 60_000L) {
                window.pollFirst();
            }
            if (window.size() >= limit) {
                throw new HotspotException(HotspotErrorCode.RATE_LIMITED, "ingest rate limit exceeded");
            }
            window.addLast(now);
        }
    }

    private Source ensureSource(String sourceId, String sourceName) {
        String id = HotspotJson.truncate(sourceId, 120);
        var existing = sourceRepository.findById(id);
        if (existing.isPresent()) {
            if (!existing.get().isEnabled()) {
                throw new HotspotException(HotspotErrorCode.CONFLICT, "source paused");
            }
            return existing.get();
        }
        Instant now = Instant.now();
        String name = sourceName == null || sourceName.isBlank()
                ? id : HotspotJson.truncate(sourceName.trim(), 200);
        Source source = Source.builder()
                .id(id)
                .name(name)
                .kind(SourceKind.EXTERNAL)
                .config(Map.of())
                .tags(List.of("ingest:auto-created"))
                .tier(Tier.T2)
                .participationMode(ParticipationMode.ISOLATED)
                .intervalMinutes(1440)
                .enabled(true)
                .health(SourceHealth.OK)
                .failCount(0)
                .createdAt(now)
                .updatedAt(now)
                .build();
        sourceRepository.insert(source);
        return source;
    }

    private static Instant parseInstant(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(value.trim());
        } catch (DateTimeParseException ignored) {
            try {
                return OffsetDateTime.parse(value.trim()).toInstant();
            } catch (DateTimeParseException ignoredAgain) {
                return null;
            }
        }
    }

    private static Source.SourceBuilder copy(Source source) {
        return Source.builder()
                .id(source.getId())
                .name(source.getName())
                .kind(source.getKind())
                .config(source.getConfig())
                .tags(source.getTags())
                .ownerEntityId(source.getOwnerEntityId())
                .tier(source.getTier())
                .selectionClass(source.getSelectionClass())
                .participationMode(source.getParticipationMode())
                .signalGroupId(source.getSignalGroupId())
                .uses(source.getUses())
                .intervalMinutes(source.getIntervalMinutes())
                .siteFulltext(source.isSiteFulltext())
                .syndicateFulltext(source.isSyndicateFulltext())
                .enabled(source.isEnabled())
                .health(source.getHealth())
                .failCount(source.getFailCount())
                .lastFetchAt(source.getLastFetchAt())
                .lastOkAt(source.getLastOkAt())
                .lastError(source.getLastError())
                .cursor(source.getCursor())
                .nextFetchAt(source.getNextFetchAt())
                .iconUrl(source.getIconUrl())
                .iconCheckedAt(source.getIconCheckedAt())
                .createdAt(source.getCreatedAt())
                .updatedAt(source.getUpdatedAt());
    }
}
