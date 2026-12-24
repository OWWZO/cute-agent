package org.wwz.ai.application.hotspot.admin;

import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.application.hotspot.job.HotspotQueues;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.model.Job;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;
import org.wwz.ai.domain.hotspot.source.HotspotSourceAdapter;
import org.wwz.ai.domain.hotspot.source.SourceCandidate;
import org.wwz.ai.domain.hotspot.source.SourceConfigValidator;
import org.wwz.ai.domain.hotspot.source.SourceFetchResult;
import org.wwz.ai.domain.hotspot.source.port.HotspotSourceRepository;
import org.wwz.ai.types.hotspot.enums.ParticipationMode;
import org.wwz.ai.types.hotspot.enums.SourceHealth;
import org.wwz.ai.types.hotspot.enums.SourceKind;
import org.wwz.ai.types.hotspot.enums.Tier;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 信源后台：筛选、详情、试抓、创建、乐观锁编辑、启停、立即抓取与删除未使用信源。
 */
@Service
public class HotspotAdminSourceService {

    private static final Pattern ID_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,128}");

    private final HotspotAdminRepository adminRepository;
    private final HotspotSourceRepository sourceRepository;
    private final HotspotAuditService auditService;
    private final HotspotPublicationRepository publicationRepository;
    private final HotspotJobQueuePort queue;
    private final Map<SourceKind, HotspotSourceAdapter> adapters = new LinkedHashMap<>();

    public HotspotAdminSourceService(HotspotAdminRepository adminRepository,
                                     HotspotSourceRepository sourceRepository,
                                     HotspotAuditService auditService,
                                     HotspotPublicationRepository publicationRepository,
                                     HotspotJobQueuePort queue,
                                     List<HotspotSourceAdapter> adapters) {
        this.adminRepository = adminRepository;
        this.sourceRepository = sourceRepository;
        this.auditService = auditService;
        this.publicationRepository = publicationRepository;
        this.queue = queue;
        if (adapters != null) {
            for (HotspotSourceAdapter adapter : adapters) {
                this.adapters.put(adapter.kind(), adapter);
            }
        }
    }

    public Map<String, Object> list(Map<String, String> query) {
        int page = HotspotAdminParams.page(query);
        int pageSize = HotspotAdminParams.pageSize(query);
        Boolean enabled = query.get("enabled") == null || query.get("enabled").isBlank()
                ? null : Boolean.parseBoolean(query.get("enabled"));
        HotspotAdminRepository.SourceFilter filter = new HotspotAdminRepository.SourceFilter(
                query.get("q"), query.get("kind"), query.get("health"), query.get("tier"),
                query.get("participationMode"), enabled, (page - 1) * pageSize, pageSize);
        List<Source> rows = adminRepository.searchSources(filter);
        long total = adminRepository.countSources(filter);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("page", page);
        result.put("pageSize", pageSize);
        result.put("total", total);
        result.put("rows", rows);
        result.put("stats", adminRepository.sourceStats());
        result.put("useLabels", useLabels(rows));
        return result;
    }

    public Map<String, Object> detail(String id) {
        Source source = requireSource(id);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("source", source);
        result.put("fetchRuns", adminRepository.listFetchRuns(id, 20));
        result.put("recentArticles", adminRepository.listRecentArticlesBySource(id, 20));
        result.put("articleCount", adminRepository.countArticlesBySource(id));
        result.put("audit", adminRepository.listAudit("source:" + id, 30));
        result.put("useLabels", useLabels(List.of(source)));
        Job republish = adminRepository.findJobByDedupe(
                HotspotQueues.PUBLICATION_REPUBLISH_SOURCE, "republish:source:" + id).orElse(null);
        result.put("republish", republish == null ? null : Map.of(
                "jobId", republish.getId(), "status", republish.getStatus().value()));
        return result;
    }

    public Map<String, Object> previewDraft(Map<String, Object> body) {
        Source draft = sourceFromDraft(body, "preview");
        return preview(draft);
    }

    public Map<String, Object> previewSaved(String id) {
        return preview(requireSource(id));
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Source create(Map<String, Object> body, String actor, String requestId) {
        String id = HotspotAdminParams.requireText(body, "id");
        if (!ID_PATTERN.matcher(id).matches()) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "信源 id 只允许字母、数字、下划线和连字符");
        }
        if (sourceRepository.existsById(id)) {
            throw new HotspotException(HotspotErrorCode.DUPLICATE_SOURCE, "信源已存在：" + id);
        }
        Source source = sourceFromDraft(withId(body, id), id);
        validateSource(source);
        sourceRepository.insert(source);
        publicationRepository.incrementCacheVersion("sources");
        auditService.record(actor, "source.create", "source:" + id, HotspotAdminParams.requireReason(body),
                null, source, requestId);
        return requireSource(id);
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Source patch(String id, Map<String, Object> body, String actor, String requestId) {
        Source existing = requireSource(id);
        Instant expected = versionOf(body, "version");
        if (expected != null && !expected.equals(existing.getUpdatedAt())) {
            throw new HotspotException(HotspotErrorCode.VERSION_CONFLICT, "信源已被其他人修改，请刷新后重试");
        }
        Map<String, Object> patch = mapOf(body.get("patch"));
        if (patch.isEmpty()) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "patch 不能为空");
        }
        String reason = HotspotAdminParams.requireReason(body);
        Source updated = applyPatch(existing, patch);
        validateSource(updated);
        if (existing.getKind() != updated.getKind()) {
            try {
                SourceConfigValidator.assertReplaceable(existing.getKind(), updated.getKind());
            } catch (IllegalArgumentException e) {
                throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, e.getMessage());
            }
        }
        if (!adminRepository.updateSource(updated, existing.getUpdatedAt())) {
            throw new HotspotException(HotspotErrorCode.VERSION_CONFLICT, "信源已被其他人修改，请刷新后重试");
        }
        boolean republishNeeded = existing.getTier() != updated.getTier()
                || existing.getParticipationMode() != updated.getParticipationMode()
                || existing.isSiteFulltext() != updated.isSiteFulltext()
                || existing.isSyndicateFulltext() != updated.isSyndicateFulltext()
                || existing.getKind() != updated.getKind();
        if (republishNeeded) {
            queue.enqueue(HotspotQueues.PUBLICATION_REPUBLISH_SOURCE, "republish:source:" + id,
                    Map.of("sourceId", id), 2, 3, Instant.now());
        }
        publicationRepository.incrementCacheVersion("sources");
        Source saved = requireSource(id);
        auditService.record(actor, "source.update", "source:" + id, reason, existing, saved, requestId);
        return saved;
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> fetchNow(String id, Map<String, Object> body, String actor, String requestId) {
        Source source = requireSource(id);
        String queueName = source.getKind() == SourceKind.X_SEARCH
                ? HotspotQueues.SOURCES_FETCH_X : HotspotQueues.SOURCES_FETCH;
        String dedupeKey = "source:" + id;
        String reason = HotspotAdminParams.text(body, "reason", "manual fetch");
        queue.enqueue(queueName, dedupeKey, Map.of("sourceId", id, "force", true), 5, 3, Instant.now());
        Job job = adminRepository.findJobByDedupe(queueName, dedupeKey).orElse(null);
        auditService.record(actor, "source.fetch", "source:" + id, reason, null,
                Map.of("queue", queueName, "jobId", job == null ? -1 : job.getId()), requestId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("jobId", job == null ? null : job.getId());
        result.put("status", job == null ? null : job.getStatus().value());
        return result;
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> delete(String id, Map<String, Object> body, String actor, String requestId) {
        Source existing = requireSource(id);
        if (adminRepository.countArticlesBySource(id) > 0) {
            throw new HotspotException(HotspotErrorCode.CONFLICT, "该信源已有历史资料，请改为停用");
        }
        adminRepository.deleteSource(id);
        publicationRepository.incrementCacheVersion("sources");
        auditService.record(actor, "source.delete", "source:" + id,
                HotspotAdminParams.requireReason(body), existing, null, requestId);
        return Map.of("deleted", true, "id", id);
    }

    private Map<String, Object> preview(Source draft) {
        HotspotSourceAdapter adapter = adapters.get(draft.getKind());
        if (adapter == null) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST,
                    "没有适配器：" + draft.getKind());
        }
        long started = System.nanoTime();
        SourceFetchResult result;
        try {
            result = adapter.fetch(draft, true);
        } catch (RuntimeException e) {
            throw new HotspotException(HotspotErrorCode.UPSTREAM_UNAVAILABLE,
                    "试抓失败：" + HotspotJson.truncate(e.getMessage(), 300), e);
        }
        long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
        List<SourceCandidate> candidates = result == null || result.getCandidates() == null
                ? List.of() : result.getCandidates();
        List<Map<String, Object>> items = new ArrayList<>();
        for (SourceCandidate candidate : candidates.subList(0, Math.min(20, candidates.size()))) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("title", candidate.getTitle());
            item.put("url", candidate.getUrl());
            item.put("publishedAt", candidate.getPublishedAt());
            item.put("summary", HotspotJson.truncate(candidate.getExcerpt(), 200));
            items.add(item);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("elapsedMs", elapsedMs);
        out.put("count", candidates.size());
        out.put("notModified", result != null && result.isNotModified());
        out.put("items", items);
        return out;
    }

    private Source sourceFromDraft(Map<String, Object> body, String defaultId) {
        String rawKind = HotspotAdminParams.requireText(body, "kind");
        SourceKind kind;
        try {
            kind = parseKind(rawKind);
        } catch (IllegalArgumentException e) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "未知信源类型：" + rawKind);
        }
        Instant now = Instant.now();
        String name = HotspotAdminParams.text(body, "name", defaultId);
        return Source.builder()
                .id(HotspotAdminParams.text(body, "id", defaultId))
                .name(name)
                .kind(kind)
                .config(body.get("config") == null ? new JSONObject() : body.get("config"))
                .tags(body.get("tags") == null ? List.of() : body.get("tags"))
                .ownerEntityId(HotspotAdminParams.text(body, "ownerEntityId"))
                .tier(parseTier(HotspotAdminParams.text(body, "tier", "T2")))
                .selectionClass(HotspotAdminParams.text(body, "selectionClass"))
                .participationMode(parseParticipation(
                        HotspotAdminParams.text(body, "participationMode", "editorial")))
                .signalGroupId(HotspotAdminParams.text(body, "signalGroupId"))
                .uses(body.get("uses"))
                .intervalMinutes(HotspotAdminParams.integer(body, "intervalMinutes", 30))
                .siteFulltext(Boolean.TRUE.equals(HotspotAdminParams.bool(body, "siteFulltext"))
                        || !body.containsKey("siteFulltext"))
                .syndicateFulltext(Boolean.TRUE.equals(HotspotAdminParams.bool(body, "syndicateFulltext")))
                .enabled(Boolean.FALSE.equals(HotspotAdminParams.bool(body, "enabled")) ? false : true)
                .health(SourceHealth.UNKNOWN)
                .failCount(0)
                .nextFetchAt(now)
                .createdAt(now)
                .updatedAt(now)
                .build();
    }

    private Source applyPatch(Source existing, Map<String, Object> patch) {
        String name = HotspotAdminParams.text(patch, "name", existing.getName());
        SourceKind kind = patch.containsKey("kind")
                ? parseKind(HotspotAdminParams.requireText(patch, "kind")) : existing.getKind();
        Object config = patch.containsKey("config") ? patch.get("config") : existing.getConfig();
        if (patch.containsKey("config") || patch.containsKey("kind")) {
            assertNotWideningPublishedAfter(existing.getConfig(), config);
        }
        Tier tier = patch.containsKey("tier")
                ? parseTier(HotspotAdminParams.requireText(patch, "tier")) : existing.getTier();
        ParticipationMode mode = patch.containsKey("participationMode")
                ? parseParticipation(HotspotAdminParams.requireText(patch, "participationMode"))
                : existing.getParticipationMode();
        Boolean enabled = patch.containsKey("enabled") ? HotspotAdminParams.bool(patch, "enabled") : null;
        return Source.builder()
                .id(existing.getId())
                .name(name)
                .kind(kind)
                .config(config)
                .tags(patch.containsKey("tags") ? patch.get("tags") : existing.getTags())
                .ownerEntityId(patch.containsKey("ownerEntityId")
                        ? HotspotAdminParams.text(patch, "ownerEntityId") : existing.getOwnerEntityId())
                .tier(tier)
                .selectionClass(patch.containsKey("selectionClass")
                        ? HotspotAdminParams.text(patch, "selectionClass") : existing.getSelectionClass())
                .participationMode(mode)
                .signalGroupId(patch.containsKey("signalGroupId")
                        ? HotspotAdminParams.text(patch, "signalGroupId") : existing.getSignalGroupId())
                .uses(patch.containsKey("uses") ? patch.get("uses") : existing.getUses())
                .intervalMinutes(patch.containsKey("intervalMinutes")
                        ? HotspotAdminParams.integer(patch, "intervalMinutes", existing.getIntervalMinutes())
                        : existing.getIntervalMinutes())
                .siteFulltext(patch.containsKey("siteFulltext")
                        ? Boolean.TRUE.equals(HotspotAdminParams.bool(patch, "siteFulltext"))
                        : existing.isSiteFulltext())
                .syndicateFulltext(patch.containsKey("syndicateFulltext")
                        ? Boolean.TRUE.equals(HotspotAdminParams.bool(patch, "syndicateFulltext"))
                        : existing.isSyndicateFulltext())
                .enabled(enabled == null ? existing.isEnabled() : enabled)
                .health(existing.getHealth())
                .failCount(existing.getFailCount())
                .lastFetchAt(existing.getLastFetchAt())
                .lastOkAt(existing.getLastOkAt())
                .lastError(existing.getLastError())
                .cursor(existing.getCursor())
                .nextFetchAt(existing.getNextFetchAt())
                .iconUrl(existing.getIconUrl())
                .iconCheckedAt(existing.getIconCheckedAt())
                .createdAt(existing.getCreatedAt())
                .updatedAt(existing.getUpdatedAt())
                .build();
    }

    private void validateSource(Source source) {
        if (source.getIntervalMinutes() < 1 || source.getIntervalMinutes() > 1440 * 7) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "intervalMinutes 超出范围");
        }
        try {
            SourceConfigValidator.assertSupportedConfig(source.getKind(), source.getConfig());
        } catch (IllegalArgumentException e) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, e.getMessage());
        }
    }

    private void assertNotWideningPublishedAfter(Object oldConfig, Object newConfig) {
        String oldValue = SourceConfigValidator.asObject(oldConfig).getString("publishedAfter");
        String newValue = SourceConfigValidator.asObject(newConfig).getString("publishedAfter");
        if (oldValue == null || oldValue.isBlank()) {
            return;
        }
        if (newValue == null || newValue.isBlank() || Instant.parse(newValue).isBefore(Instant.parse(oldValue))) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "不能扩大既有 publishedAfter 范围");
        }
    }

    private Source requireSource(String id) {
        return sourceRepository.findById(id)
                .orElseThrow(() -> new HotspotException(HotspotErrorCode.NOT_FOUND, "信源不存在：" + id));
    }

    private static Map<String, Object> withId(Map<String, Object> body, String id) {
        Map<String, Object> copy = new LinkedHashMap<>(body);
        copy.put("id", id);
        return copy;
    }

    private static Instant versionOf(Map<String, Object> body, String key) {
        Object value = body == null ? null : body.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, key + " 不能为空");
        }
        try {
            return Instant.parse(String.valueOf(value));
        } catch (RuntimeException e) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, key + " 格式不正确");
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapOf(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    private static Set<String> useLabels(List<Source> sources) {
        Set<String> labels = new LinkedHashSet<>();
        for (Source source : sources) {
            Object uses = source.getUses();
            if (uses instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof Map<?, ?> map && map.get("label") != null) {
                        labels.add(String.valueOf(map.get("label")));
                    } else if (item != null) {
                        labels.add(String.valueOf(item));
                    }
                }
            }
        }
        return labels;
    }

    private static SourceKind parseKind(String raw) {
        for (SourceKind kind : SourceKind.values()) {
            if (kind.value().equalsIgnoreCase(raw) || kind.name().equalsIgnoreCase(raw)) {
                return kind;
            }
        }
        throw new IllegalArgumentException(raw);
    }

    private static Tier parseTier(String raw) {
        for (Tier tier : Tier.values()) {
            if (tier.value().equalsIgnoreCase(raw) || tier.name().equalsIgnoreCase(raw)) {
                return tier;
            }
        }
        throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "未知分级：" + raw);
    }

    private static ParticipationMode parseParticipation(String raw) {
        for (ParticipationMode mode : ParticipationMode.values()) {
            if (mode.value().equalsIgnoreCase(raw) || mode.name().equalsIgnoreCase(raw)) {
                return mode;
            }
        }
        throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "未知参与方式：" + raw);
    }
}
