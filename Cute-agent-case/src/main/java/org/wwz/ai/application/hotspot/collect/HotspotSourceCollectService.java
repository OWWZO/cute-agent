package org.wwz.ai.application.hotspot.collect;

import com.alibaba.fastjson.JSONObject;
import lombok.Builder;
import lombok.Value;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.content.HotspotArticleUpsertService;
import org.wwz.ai.application.hotspot.job.HotspotQueues;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.source.HotspotSourceAdapter;
import org.wwz.ai.domain.hotspot.source.SourceCandidate;
import org.wwz.ai.domain.hotspot.source.SourceConfigValidator;
import org.wwz.ai.domain.hotspot.source.SourceFetchResult;
import org.wwz.ai.domain.hotspot.source.port.HotspotSourceRepository;
import org.wwz.ai.types.hotspot.enums.FetchRunStatus;
import org.wwz.ai.types.hotspot.enums.SourceHealth;
import org.wwz.ai.types.hotspot.enums.SourceKind;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 信源采集：按游标条件请求、失败不推进游标、记录健康状态，并按产出调整下次抓取时间。
 */
@Service
public class HotspotSourceCollectService {

    private final HotspotSourceRepository sourceRepository;
    private final HotspotArticleUpsertService articleService;
    private final HotspotJobQueuePort queue;
    private final Map<SourceKind, HotspotSourceAdapter> adapters = new LinkedHashMap<>();

    public HotspotSourceCollectService(HotspotSourceRepository sourceRepository,
                                       HotspotArticleUpsertService articleService,
                                       HotspotJobQueuePort queue,
                                       List<HotspotSourceAdapter> adapters) {
        this.sourceRepository = sourceRepository;
        this.articleService = articleService;
        this.queue = queue;
        if (adapters != null) {
            for (HotspotSourceAdapter adapter : adapters) {
                this.adapters.put(adapter.kind(), adapter);
            }
        }
    }

    public int enqueueDue(Instant now) {
        List<Source> due = sourceRepository.listDue(now);
        int queued = 0;
        for (Source source : due) {
            String queueName = source.getKind() == SourceKind.X_SEARCH
                    ? HotspotQueues.SOURCES_FETCH_X : HotspotQueues.SOURCES_FETCH;
            JSONObject payload = new JSONObject();
            payload.put("sourceId", source.getId());
            payload.put("force", false);
            queue.enqueue(queueName, "source:" + source.getId(), payload,
                    source.getKind() == SourceKind.X_SEARCH ? 1 : 0, 3, now);
            queued++;
        }
        return queued;
    }

    public CollectResult collect(String sourceId, boolean force) {
        Source source = sourceRepository.findById(sourceId).orElse(null);
        if (source == null) {
            return CollectResult.builder().sourceId(sourceId).status(FetchRunStatus.FAILED)
                    .error("source not found").build();
        }
        if (!source.isEnabled()) {
            return CollectResult.builder().sourceId(sourceId).status(FetchRunStatus.SKIPPED)
                    .error("source disabled").build();
        }
        Instant startedAt = Instant.now();
        Long runId = sourceRepository.insertFetchRun(sourceId, startedAt);
        HotspotSourceAdapter adapter = adapters.get(source.getKind());
        if (adapter == null) {
            String error = "no adapter for source kind " + source.getKind();
            sourceRepository.finishFetchRun(runId, FetchRunStatus.FAILED, 0, 0, error,
                    Map.of("kind", String.valueOf(source.getKind())));
            markFailure(source, startedAt, error);
            return CollectResult.builder().sourceId(sourceId).status(FetchRunStatus.FAILED)
                    .error(error).build();
        }
        try {
            SourceFetchResult result = adapter.fetch(source, force);
            if (result == null) {
                throw new IllegalStateException("adapter returned no result");
            }
            if (result.isNotModified()) {
                finishSuccess(source, startedAt, result, 0, 0, true);
                sourceRepository.finishFetchRun(runId, FetchRunStatus.SKIPPED, 0, 0, null,
                        Map.of("notModified", true));
                return CollectResult.builder().sourceId(sourceId).status(FetchRunStatus.SKIPPED)
                        .found(0).created(0).build();
            }
            List<SourceCandidate> candidates = applyInitialImportRules(source, result.getCandidates());
            int found = result.getCandidates() == null ? 0 : result.getCandidates().size();
            int created = 0;
            int revised = 0;
            for (SourceCandidate candidate : candidates) {
                HotspotArticleUpsertService.UpsertResult upsert =
                        articleService.upsert(source, candidate, "fetch");
                if (upsert.isCreated()) {
                    created++;
                }
                if (upsert.isRevised()) {
                    revised++;
                }
            }
            finishSuccess(source, startedAt, result, found, created, false);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("found", found);
            detail.put("created", created);
            detail.put("revised", revised);
            detail.put("admitted", candidates.size());
            sourceRepository.finishFetchRun(runId, FetchRunStatus.OK, found, created, null, detail);
            return CollectResult.builder().sourceId(sourceId).status(FetchRunStatus.OK)
                    .found(found).created(created).revised(revised).build();
        } catch (RuntimeException e) {
            String error = HotspotJson.truncate(e.getMessage() == null
                    ? e.getClass().getSimpleName() : e.getMessage(), 2000);
            sourceRepository.finishFetchRun(runId, FetchRunStatus.FAILED, 0, 0, error,
                    Map.of("kind", String.valueOf(source.getKind())));
            markFailure(source, startedAt, error);
            return CollectResult.builder().sourceId(sourceId).status(FetchRunStatus.FAILED)
                    .error(error).build();
        }
    }

    private List<SourceCandidate> applyInitialImportRules(Source source, List<SourceCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        boolean firstImport = source.getLastOkAt() == null;
        JSONObject config = SourceConfigValidator.asObject(source.getConfig());
        JSONObject aiHot = config.getJSONObject("_aihot");
        Instant floor = null;
        int limit = 0;
        if (firstImport && aiHot != null) {
            int months = aiHot.getIntValue("initialBackfillMonths");
            if (months > 0) {
                floor = Instant.now().minus(Duration.ofDays(months * 30L));
            }
            limit = aiHot.getIntValue("initialBackfillLimit");
        }
        final Instant cutoff = floor;
        List<SourceCandidate> filtered = candidates.stream()
                .filter(candidate -> cutoff == null || candidate.getPublishedAt() == null
                        || !candidate.getPublishedAt().isBefore(cutoff))
                .toList();
        if (limit > 0 && filtered.size() > limit) {
            return filtered.subList(0, limit);
        }
        return filtered;
    }

    private void finishSuccess(Source source, Instant now, SourceFetchResult result,
                               int found, int created, boolean notModified) {
        int base = source.getIntervalMinutes() > 0 ? source.getIntervalMinutes() : 30;
        int minutes = notModified || created == 0 ? Math.min(base * 2, 24 * 60) : base;
        sourceRepository.update(copy(source)
                .cursor(result.getCursor() == null ? source.getCursor() : result.getCursor())
                .lastFetchAt(now)
                .lastOkAt(now)
                .lastError(null)
                .failCount(0)
                .health(SourceHealth.OK)
                .nextFetchAt(now.plus(Duration.ofMinutes(minutes)))
                .updatedAt(now)
                .build());
    }

    private void markFailure(Source source, Instant now, String error) {
        int failures = source.getFailCount() + 1;
        int base = source.getIntervalMinutes() > 0 ? source.getIntervalMinutes() : 30;
        long minutes = Math.min(60, Math.max(5, (long) base * (1L << Math.min(failures - 1, 3))));
        sourceRepository.update(copy(source)
                .failCount(failures)
                .health(failures >= 3 ? SourceHealth.FAILING : SourceHealth.DEGRADED)
                .lastFetchAt(now)
                .lastError(error)
                .nextFetchAt(now.plus(Duration.ofMinutes(minutes)))
                .updatedAt(now)
                .build());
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

    @Value
    @Builder
    public static class CollectResult {
        String sourceId;
        FetchRunStatus status;
        int found;
        int created;
        int revised;
        String error;
    }
}
