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
import org.wwz.ai.types.hotspot.enums.ParticipationMode;
import org.wwz.ai.types.hotspot.enums.SourceHealth;
import org.wwz.ai.types.hotspot.enums.SourceKind;
import org.wwz.ai.types.hotspot.enums.Tier;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 信源采集：按游标条件请求、失败不推进游标、记录健康状态，并按产出调整下次抓取时间。
 */
@Service
public class HotspotSourceCollectService {

    private static final String JINA_PREFIX = "https://r.jina.ai/";
    private static final int PAID_LISTING_FLOOR = 60;
    private static final int DORMANT_30D_MINUTES = 1440;
    private static final Pattern X_HANDLE = Pattern.compile("from:([A-Za-z0-9_]{1,15})",
            Pattern.CASE_INSENSITIVE);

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

    public int adaptIntervals(Instant now) {
        int updated = 0;
        for (HotspotSourceRepository.AdaptiveRow row : sourceRepository.listAdaptiveRows(now)) {
            Source source = row.source();
            if (source == null) {
                continue;
            }
            int target = targetInterval(source, row.perDay(), row.dormant14d(), row.dormant30d());
            if (target != source.getIntervalMinutes()) {
                updated += sourceRepository.updateInterval(source.getId(), target, now);
            }
        }
        return updated;
    }

    static int targetInterval(Source source, double perDay,
                              boolean dormant14d, boolean dormant30d) {
        boolean paidListing = configUrl(source).regionMatches(true, 0, JINA_PREFIX, 0,
                JINA_PREFIX.length());
        boolean firstPartyFast = source.getTier() == Tier.T1
                && source.getParticipationMode() == ParticipationMode.EDITORIAL
                && source.getKind() != SourceKind.X_SEARCH
                && !paidListing;
        boolean canBackOff = !keepsReleasePace(source);
        boolean dormant = canBackOff && dormant14d;
        int max = firstPartyFast ? 10
                : source.getParticipationMode() == ParticipationMode.HOT_SIGNAL
                        ? (dormant ? 360 : 180)
                        : (source.getKind() == SourceKind.X_SEARCH || paidListing)
                                ? (dormant ? 240 : 120)
                                : (dormant ? 180 : 60);
        int min = paidListing ? PAID_LISTING_FLOOR : firstPartyFast ? 10 : 15;
        int own = perDay <= 0.15 ? max
                : (int) Math.round(Math.min(max, Math.max(min, (24 * 60) / (perDay * 3))));
        return canBackOff && dormant30d ? DORMANT_30D_MINUTES
                : Math.max(paidListing ? PAID_LISTING_FLOOR : 1, own);
    }

    private static boolean keepsReleasePace(Source source) {
        if (source.getTier() == Tier.T1) {
            return true;
        }
        if (source.getTier() != Tier.T1_5) {
            return false;
        }
        String role = SourceConfigValidator.asObject(source.getConfig()).getString("publisherRole");
        if ("organization".equals(role)) {
            return true;
        }
        return source.getKind() == SourceKind.X_SEARCH && role == null
                && !HotspotJson.stringList(source.getUses()).isEmpty();
    }

    private static String configUrl(Source source) {
        String url = SourceConfigValidator.asObject(source.getConfig()).getString("url");
        return url == null ? "" : url.trim();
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
            markFailure(source, startedAt, error, null);
            return CollectResult.builder().sourceId(sourceId).status(FetchRunStatus.FAILED)
                    .error(error).build();
        }
        try {
            SourceFetchResult result = adapter.fetch(source, force);
            if (result == null) {
                throw new IllegalStateException("adapter returned no result");
            }
            if (result.isNotModified()) {
                finishSuccess(source, startedAt, result, null);
                sourceRepository.finishFetchRun(runId, FetchRunStatus.SKIPPED, 0, 0, null,
                        Map.of("notModified", true));
                return CollectResult.builder().sourceId(sourceId).status(FetchRunStatus.SKIPPED)
                        .found(0).created(0).build();
            }
            List<SourceCandidate> candidates = applyInitialImportRules(source, result.getCandidates());
            int found = result.getCandidates() == null ? 0 : result.getCandidates().size();
            int created = 0;
            int revised = 0;
            int candidateFailures = 0;
            RuntimeException firstCandidateFailure = null;
            for (SourceCandidate candidate : candidates) {
                try {
                    HotspotArticleUpsertService.UpsertResult upsert =
                            articleService.upsert(source, candidate, "fetch");
                    if (upsert.isCreated()) {
                        created++;
                    }
                    if (upsert.isRevised()) {
                        revised++;
                    }
                } catch (RuntimeException e) {
                    // 单条坏数据只跳过自身；整批失败才按信源失败处理，避免游标越过未入库内容。
                    candidateFailures++;
                    if (firstCandidateFailure == null) {
                        firstCandidateFailure = e;
                    }
                }
            }
            if (!candidates.isEmpty() && candidateFailures == candidates.size()) {
                throw firstCandidateFailure;
            }
            finishSuccess(source, startedAt, result, learnXUserId(source, result.getCandidates()));
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("found", found);
            detail.put("created", created);
            detail.put("revised", revised);
            detail.put("admitted", candidates.size());
            detail.put("candidateFailures", candidateFailures);
            sourceRepository.finishFetchRun(runId, FetchRunStatus.OK, found, created, null, detail);
            return CollectResult.builder().sourceId(sourceId).status(FetchRunStatus.OK)
                    .found(found).created(created).revised(revised).build();
        } catch (RuntimeException e) {
            String error = HotspotJson.truncate(e.getMessage() == null
                    ? e.getClass().getSimpleName() : e.getMessage(), 2000);
            sourceRepository.finishFetchRun(runId, FetchRunStatus.FAILED, 0, 0, error,
                    Map.of("kind", String.valueOf(source.getKind())));
            markFailure(source, startedAt, error, e);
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
        if (aiHot != null) {
            int months = aiHot.getIntValue("initialBackfillMonths");
            if (months > 0) {
                floor = Instant.now().minus(Duration.ofDays(months * 30L));
            }
            limit = aiHot.getIntValue("initialBackfillLimit");
        }
        // 非首次抓取只接纳上次成功前后窗口内的新内容：RSS 全量存档在第二次抓取时
        // 若不限窗口，未导入过的历史条目会整批涌入淹没流水线（OpenAI 1482 篇即此因）。
        if (!firstImport) {
            Instant windowFloor = source.getLastOkAt().minus(Duration.ofDays(7));
            floor = floor == null || windowFloor.isAfter(floor) ? windowFloor : floor;
        }
        final Instant cutoff = floor;
        List<SourceCandidate> filtered = candidates.stream()
                .filter(candidate -> cutoff == null || candidate.getPublishedAt() == null
                        || !candidate.getPublishedAt().isBefore(cutoff))
                .sorted(java.util.Comparator.comparing(SourceCandidate::getPublishedAt,
                        java.util.Comparator.nullsLast(java.util.Comparator.reverseOrder())))
                .toList();
        if (firstImport && limit > 0 && filtered.size() > limit) {
            return filtered.subList(0, limit);
        }
        return filtered;
    }

    private void finishSuccess(Source source, Instant now, SourceFetchResult result,
                               String learnedXUserId) {
        int minutes = Math.max(1, source.getIntervalMinutes());
        Source.SourceBuilder next = copy(source)
                .cursor(result.getCursor() == null ? source.getCursor() : result.getCursor())
                .lastFetchAt(now)
                .lastOkAt(now)
                .lastError(null)
                .failCount(0)
                .health(source.isEnabled() ? SourceHealth.OK : SourceHealth.PAUSED)
                .nextFetchAt(now.plus(Duration.ofMinutes(minutes)))
                .updatedAt(now);
        if (learnedXUserId != null && !learnedXUserId.isBlank()) {
            JSONObject config = new JSONObject(SourceConfigValidator.asObject(source.getConfig()));
            config.put("xUserId", learnedXUserId);
            next.config(config);
        }
        sourceRepository.update(next.build());
    }

    private static String learnXUserId(Source source, List<SourceCandidate> candidates) {
        if (source.getKind() != SourceKind.X_SEARCH || candidates == null || candidates.isEmpty()) {
            return null;
        }
        JSONObject config = SourceConfigValidator.asObject(source.getConfig());
        String pinned = config.getString("xUserId");
        if (pinned != null && !pinned.isBlank()) {
            return null;
        }
        String query = config.getString("query");
        if (query == null || query.isBlank()) {
            return null;
        }
        Matcher matcher = X_HANDLE.matcher(query);
        if (!matcher.find()) {
            return null;
        }
        String expected = matcher.group(1).toLowerCase(Locale.ROOT);
        for (SourceCandidate candidate : candidates) {
            JSONObject post = candidate.getXPost() == null
                    ? null : HotspotJson.object(candidate.getXPost());
            if (post == null) {
                continue;
            }
            String authorUserId = post.getString("authorUserId");
            String handle = post.getString("handle");
            if (authorUserId != null && !authorUserId.isBlank()
                    && handle != null && handle.equalsIgnoreCase(expected)) {
                return authorUserId;
            }
        }
        return null;
    }

    private void markFailure(Source source, Instant now, String error, Throwable cause) {
        boolean budget = isBudget(cause);
        boolean provider = !budget && isProvider(cause);
        int failures = budget ? source.getFailCount() : source.getFailCount() + 1;
        int interval = Math.max(1, source.getIntervalMinutes());
        long minutes;
        if (budget) {
            minutes = 15;
        } else if (provider) {
            minutes = Math.min((long) interval * (1L + failures / 3L), 360L);
        } else {
            minutes = Math.max(interval,
                    Math.min((long) interval * (source.getFailCount() + 2L), 360));
        }
        SourceHealth health;
        if (!source.isEnabled()) {
            health = SourceHealth.PAUSED;
        } else if (budget) {
            health = source.getHealth() == null ? SourceHealth.UNKNOWN : source.getHealth();
        } else {
            health = failures >= 5 ? SourceHealth.FAILING : SourceHealth.DEGRADED;
        }
        sourceRepository.update(copy(source)
                .failCount(failures)
                .health(health)
                .lastFetchAt(now)
                .lastError(error)
                .nextFetchAt(now.plus(Duration.ofMinutes(minutes)))
                .updatedAt(now)
                .build());
    }

    private static boolean isBudget(Throwable error) {
        return error instanceof HotspotException hotspot
                && hotspot.getErrorCode() == HotspotErrorCode.BUDGET_EXHAUSTED;
    }

    private static boolean isProvider(Throwable error) {
        if (error == null) {
            return false;
        }
        if (error instanceof HotspotException hotspot) {
            return hotspot.getErrorCode() == HotspotErrorCode.UPSTREAM_UNAVAILABLE;
        }
        String message = error.getMessage() == null ? "" : error.getMessage().toLowerCase();
        return message.matches(".*\\bhttp\\s*(429|5\\d\\d)\\b.*")
                || message.contains("timeout") || message.contains("timed out");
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
