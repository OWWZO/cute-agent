package org.wwz.ai.application.hotspot.publication;

import com.alibaba.fastjson.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos;
import org.wwz.ai.application.hotspot.support.HotspotTime;
import org.wwz.ai.application.hotspot.job.HotspotQueues;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.SelectedLedgerRow;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.SelectedStateRow;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 精选同步账本：写入快照/增量载荷，并实现公开 API v1 的 snapshot/changes 读取。
 */
@Service
public class HotspotSelectedSyncService {

    private static final String EPOCH = "v1";

    private final HotspotPublicQueryRepository repository;
    private final HotspotProperties properties;
    private final HotspotJobQueuePort queue;

    public HotspotSelectedSyncService(HotspotPublicQueryRepository repository,
                                      HotspotProperties properties) {
        this(repository, properties, null);
    }

    @Autowired
    public HotspotSelectedSyncService(HotspotPublicQueryRepository repository,
                                      HotspotProperties properties,
                                      HotspotJobQueuePort queue) {
        this.repository = repository;
        this.properties = properties;
        this.queue = queue;
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public void sync(String articleId) {
        Optional<PublicItem> found = repository.findPublicItem(articleId);
        boolean inSet = found.isPresent() && found.get().isSelected() && found.get().isSeat();
        Optional<SelectedStateRow> previous = repository.findSelectedState(articleId);
        if (!inSet) {
            if (previous.isPresent() && previous.get().inSet()) {
                long seq = repository.appendSelectedLedger(articleId, "remove", null, Instant.now());
                repository.upsertSelectedState(articleId, false, null, seq);
            }
            return;
        }
        String payload = payloadJson(found.get());
        String hash = sha256(payload);
        if (previous.isPresent() && previous.get().inSet()
                && hash.equals(previous.get().payloadHash())) {
            return;
        }
        long seq = repository.appendSelectedLedger(articleId, "upsert", payload, Instant.now());
        repository.upsertSelectedState(articleId, true, hash, seq);
        boolean newlySelected = previous.isEmpty() || !previous.get().inSet();
        if (newlySelected && queue != null) {
            queue.enqueue(HotspotQueues.NOTIFY_SELECTED, "notify:" + articleId + ":" + seq,
                    Map.of("articleId", articleId), 2, 3, Instant.now());
            if (!found.get().isSuppressOriginal()) {
                queue.enqueue(HotspotQueues.MEDIA_PREPARE, "media:" + articleId,
                        Map.of("articleId", articleId), 2, 3, Instant.now());
            }
        }
    }

    public HotspotV1Dtos.SelectedSnapshotResponse snapshot(String fields, int limit, String page) {
        boolean minimal = "minimal".equals(fields);
        if (!minimal && fields != null && !"default".equals(fields)) {
            throw new HotspotPublicException(HotspotPublicException.Code.INVALID_REQUEST,
                    "fields must be 'default' or 'minimal'.");
        }
        if (limit < 1 || limit > 1000) {
            throw new HotspotPublicException(HotspotPublicException.Code.INVALID_REQUEST,
                    "limit must be an integer from 1 to 1000.");
        }
        long watermark;
        String asOf;
        String afterId = null;
        boolean effectiveMinimal = minimal;
        Instant now = Instant.now();
        if (page != null) {
            JSONObject token = HotspotCursorCodec.decode(page);
            if (token == null || !"page".equals(token.getString("k"))
                    || !EPOCH.equals(token.getString("e"))) {
                throw new HotspotPublicException(HotspotPublicException.Code.SNAPSHOT_REQUIRED,
                        "Missing or invalid v1 cursor; fetch /api/hotspot/v1/selected/snapshot first.");
            }
            Long w = token.getLong("w");
            String tokenFields = token.getString("f");
            String articleId = token.getString("a");
            String asOfToken = token.getString("t");
            long currentWatermark = repository.maxSelectedLedgerSeq();
            if (w == null || w < 0 || w > currentWatermark || articleId == null
                    || articleId.isBlank() || asOfToken == null) {
                throw new HotspotPublicException(HotspotPublicException.Code.SNAPSHOT_REQUIRED,
                        "Missing or invalid v1 cursor; fetch /api/hotspot/v1/selected/snapshot first.");
            }
            if (!"default".equals(tokenFields) && !"minimal".equals(tokenFields)) {
                throw new HotspotPublicException(HotspotPublicException.Code.SNAPSHOT_REQUIRED,
                        "Missing or invalid v1 cursor; fetch /api/hotspot/v1/selected/snapshot first.");
            }
            if (fields != null && !fields.equals(tokenFields)) {
                throw new HotspotPublicException(HotspotPublicException.Code.INVALID_CURSOR,
                        "page token belongs to another projection.");
            }
            effectiveMinimal = "minimal".equals(tokenFields);
            watermark = w;
            asOf = asOfToken;
            afterId = articleId;
        } else {
            watermark = repository.maxSelectedLedgerSeq();
            asOf = HotspotTime.format(now);
        }
        List<PublicItem> rows = repository.listSelectedItems(limit + 1, afterId, now);
        boolean hasMore = rows.size() > limit;
        List<PublicItem> pageRows = hasMore ? rows.subList(0, limit) : rows;
        List<HotspotV1Dtos.SelectedItem> items = new ArrayList<>();
        for (PublicItem row : pageRows) {
            items.add(HotspotV1Mapper.selectedItem(row, effectiveMinimal,
                    properties.getSiteUrl(), properties.getSiteName()));
        }
        JSONObject sync = new JSONObject(true);
        sync.put("k", "sync");
        sync.put("e", EPOCH);
        sync.put("w", watermark);
        sync.put("f", effectiveMinimal ? "minimal" : "default");
        String cursor = HotspotCursorCodec.encode(sync);
        String nextPage = null;
        if (hasMore && !pageRows.isEmpty()) {
            JSONObject next = new JSONObject(true);
            next.put("k", "page");
            next.put("e", EPOCH);
            next.put("w", watermark);
            next.put("f", effectiveMinimal ? "minimal" : "default");
            next.put("a", pageRows.get(pageRows.size() - 1).getArticleId());
            next.put("t", asOf);
            nextPage = HotspotCursorCodec.encode(next);
        }
        return new HotspotV1Dtos.SelectedSnapshotResponse(1, asOf,
                effectiveMinimal ? "minimal" : "default", cursor, items.size(), hasMore,
                nextPage, items);
    }

    public HotspotV1Dtos.SelectedChangesResponse changes(String cursor, int limit) {
        if (limit < 1 || limit > 100) {
            throw new HotspotPublicException(HotspotPublicException.Code.INVALID_REQUEST,
                    "limit must be an integer from 1 to 100.");
        }
        if (cursor == null || cursor.isBlank()) {
            throw new HotspotPublicException(HotspotPublicException.Code.SNAPSHOT_REQUIRED,
                    "Missing or invalid v1 cursor; fetch /api/hotspot/v1/selected/snapshot first.");
        }
        JSONObject token = HotspotCursorCodec.decode(cursor);
        if (token == null || !"sync".equals(token.getString("k"))
                || !EPOCH.equals(token.getString("e"))) {
            throw new HotspotPublicException(HotspotPublicException.Code.SNAPSHOT_REQUIRED,
                    "Missing or invalid v1 cursor; fetch /api/hotspot/v1/selected/snapshot first.");
        }
        Long watermark = token.getLong("w");
        String fields = token.getString("f");
        long currentWatermark = repository.maxSelectedLedgerSeq();
        if (watermark == null || watermark < 0 || watermark > currentWatermark
                || (!"default".equals(fields) && !"minimal".equals(fields))) {
            throw new HotspotPublicException(HotspotPublicException.Code.SNAPSHOT_REQUIRED,
                    "Missing or invalid v1 cursor; fetch /api/hotspot/v1/selected/snapshot first.");
        }
        boolean minimal = "minimal".equals(fields);
        List<SelectedLedgerRow> rows = repository.listSelectedLedgerAfter(watermark, limit + 1);
        boolean hasMore = rows.size() > limit;
        List<SelectedLedgerRow> page = hasMore ? rows.subList(0, limit) : rows;
        List<HotspotV1Dtos.SelectedChange> changes = new ArrayList<>();
        for (SelectedLedgerRow row : page) {
            String changedAt = HotspotTime.format(row.changedAt());
            if ("upsert".equals(row.op())) {
                Optional<PublicItem> current = repository.findPublicItem(row.articleId());
                if (current.isPresent() && current.get().isSelected() && current.get().isSeat()) {
                    changes.add(new HotspotV1Dtos.SelectedChange("upsert", changedAt,
                            HotspotV1Mapper.selectedItem(current.get(), minimal,
                                    properties.getSiteUrl(), properties.getSiteName()), null));
                } else {
                    changes.add(new HotspotV1Dtos.SelectedChange("remove", changedAt,
                            null, row.articleId()));
                }
            } else {
                changes.add(new HotspotV1Dtos.SelectedChange("remove", changedAt, null,
                        row.articleId()));
            }
        }
        long nextWatermark = page.isEmpty() ? watermark : page.get(page.size() - 1).seq();
        JSONObject next = new JSONObject(true);
        next.put("k", "sync");
        next.put("e", EPOCH);
        next.put("w", nextWatermark);
        next.put("f", fields);
        return new HotspotV1Dtos.SelectedChangesResponse(1, fields,
                HotspotCursorCodec.encode(next), changes.size(), hasMore, changes);
    }

    private String payloadJson(PublicItem p) {
        Map<String, Object> map = new LinkedHashMap<>();
        String aihot = properties.getSiteUrl() + "/hotspot/items/" + p.getArticleId();
        boolean selected = p.isSelected() && p.isSeat();
        map.put("id", p.getArticleId());
        map.put("title", p.getTitle());
        map.put("originalTitle", p.getOriginalTitle());
        map.put("summary", p.getSummary());
        map.put("source", Map.of("name", p.getSourceName() == null ? "" : p.getSourceName()));
        Map<String, Object> links = new LinkedHashMap<>();
        links.put("aihot", aihot);
        links.put("original", p.getUrl());
        map.put("links", links);
        map.put("publishedAt", HotspotTime.format(p.getPublishedAt()));
        map.put("discoveredAt", HotspotTime.format(p.getDiscoveredAt()));
        map.put("category", p.getCategory());
        map.put("score", p.getScore() == null ? null : Math.round(p.getScore().floatValue()));
        map.put("selected", selected);
        map.put("reason", selected ? p.getReason() : null);
        map.put("attribution", Map.of(
                "name", properties.getSiteName(),
                "url", aihot));
        return JSONObject.toJSONString(map);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
