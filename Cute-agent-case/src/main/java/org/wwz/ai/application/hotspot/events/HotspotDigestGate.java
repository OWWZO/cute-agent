package org.wwz.ai.application.hotspot.events;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.job.HotspotQueues;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.HotRankingRecord;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.StoryDigestRecord;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.model.Job;
import org.wwz.ai.domain.hotspot.model.Story;
import org.wwz.ai.domain.hotspot.reports.HotspotReportItem;
import org.wwz.ai.types.hotspot.enums.FactRole;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 综述触发门控：多来源才生成；首次 10 分钟去抖；来源里程碑/新事实按冷却时间延后，
 * 证据丢失或首篇一手报道到达时立即重写。
 */
@Service
public class HotspotDigestGate {

    public static final int DEBOUNCE_SECONDS = 600;
    private static final int[] MILESTONES = {4, 8, 16, 32};
    private static final long NEW_FACT_COOLDOWN_MS = 3 * 3_600_000L;
    private static final long HOT_NEW_FACT_COOLDOWN_MS = 3_600_000L;

    private final HotspotEventRepository events;
    private final HotspotJobQueuePort queue;

    public HotspotDigestGate(HotspotEventRepository events, HotspotJobQueuePort queue) {
        this.events = events;
        this.queue = queue;
    }

    public Decision evaluate(long storyId, Instant now) {
        return evaluate(storyId, false, now);
    }

    public Decision evaluate(long storyId, boolean corrected, Instant now) {
        Story story = events.findStoryById(storyId).orElse(null);
        if (story == null || story.getMergedInto() != null) {
            return new Decision(false, 0, "missing");
        }
        if (corrected && story.getDigest() != null) {
            return new Decision(true, 0, "corrected");
        }
        List<HotspotReportItem> reports = events.listStoryReports(storyId).stream()
                .filter(item -> item.getFactRole() != FactRole.MENTION)
                .toList();
        if (reports.isEmpty()) {
            return new Decision(story.getDigest() != null, 0, "empty");
        }
        Set<String> sources = new LinkedHashSet<>();
        for (HotspotReportItem report : reports) {
            if (report.getSourceId() != null) {
                sources.add(report.getSourceId());
            }
        }
        if (sources.size() < HotspotDigestService.DIGEST_MIN_SOURCES) {
            return new Decision(false, 0, "single-source");
        }
        if (story.getDigest() == null) {
            return new Decision(true, corrected ? 0 : DEBOUNCE_SECONDS, "first-multi-source");
        }
        StoryDigestRecord latest = events.findLatestStoryDigest(storyId).orElse(null);
        Set<String> known = new LinkedHashSet<>(latest == null
                ? List.of() : asStrings(latest.articleIds()));
        Set<String> liveIds = new LinkedHashSet<>();
        for (HotspotReportItem report : reports) {
            liveIds.add(report.getArticleId());
        }
        for (String id : known) {
            if (!liveIds.contains(id)) {
                return new Decision(true, 0, "evidence-dropped");
            }
        }
        boolean hasFirstParty = reports.stream().anyMatch(HotspotReportItem::isFirstParty);
        boolean hadFirstParty = reports.stream()
                .anyMatch(report -> report.isFirstParty() && known.contains(report.getArticleId()));
        if (hasFirstParty && !hadFirstParty) {
            return new Decision(true, 0, "first-party-arrived");
        }
        Set<String> prevSources = new LinkedHashSet<>();
        Set<Long> prevFacts = new LinkedHashSet<>();
        Instant prevUpdatedAt = story.getDigestUpdatedAt() != null
                ? story.getDigestUpdatedAt()
                : latest == null ? Instant.EPOCH : latest.createdAt();
        for (HotspotReportItem report : reports) {
            boolean previous = known.contains(report.getArticleId())
                    || (report.getGroupedAt() != null
                    && !report.getGroupedAt().isAfter(prevUpdatedAt));
            if (previous) {
                if (report.getSourceId() != null) {
                    prevSources.add(report.getSourceId());
                }
                if (report.getFactId() != null) {
                    prevFacts.add(report.getFactId());
                }
            }
        }
        if (milestone(sources.size()) > milestone(prevSources.size())) {
            return new Decision(true, DEBOUNCE_SECONDS, "milestone-" + milestone(sources.size()));
        }
        boolean hasNewFact = reports.stream()
                .anyMatch(report -> report.getFactId() != null && !prevFacts.contains(report.getFactId()));
        if (hasNewFact) {
            boolean hot = inLatestHotRanking(storyId);
            long cooldown = hot ? HOT_NEW_FACT_COOLDOWN_MS : NEW_FACT_COOLDOWN_MS;
            long elapsed = Math.max(0L, Duration.between(prevUpdatedAt, now).toMillis());
            if (elapsed >= cooldown) {
                return new Decision(true, DEBOUNCE_SECONDS, hot ? "new-fact-hot" : "new-fact");
            }
            long delaySeconds = Math.max(DEBOUNCE_SECONDS, (cooldown - elapsed + 999L) / 1000L);
            return new Decision(true, delaySeconds, hot ? "new-fact-hot-deferred" : "new-fact-deferred");
        }
        return new Decision(false, 0, "throttled");
    }

    public Decision enqueueIfNeeded(long storyId, Instant now) {
        return enqueueIfNeeded(storyId, false, now);
    }

    public Decision enqueueIfNeeded(long storyId, boolean corrected, Instant now) {
        Decision decision = evaluate(storyId, corrected, now);
        if (!decision.enqueue()) {
            return decision;
        }
        String dedupeKey = (decision.delaySeconds() > DEBOUNCE_SECONDS
                ? "story-cooldown:" : "story:") + storyId;
        JSONObject payload = new JSONObject();
        payload.put("storyId", storyId);
        queue.enqueue(HotspotQueues.EVENTS_DIGEST, dedupeKey, payload, 0, 5,
                now.plusSeconds(decision.delaySeconds()));
        return decision;
    }

    private boolean inLatestHotRanking(long storyId) {
        HotRankingRecord latest = events.findLatestHotRanking().orElse(null);
        if (latest == null || latest.entries() == null) {
            return false;
        }
        Object entries = latest.entries() instanceof JSONArray array ? array
                : JSON.parseArray(JSON.toJSONString(latest.entries()));
        if (!(entries instanceof List<?> list)) {
            return false;
        }
        for (Object entry : list) {
            if (entry instanceof JSONObject row) {
                Long id = row.getLong("storyId");
                if (id != null && id == storyId) {
                    return true;
                }
            } else if (entry instanceof java.util.Map<?, ?> row) {
                Object id = row.get("storyId");
                if (id instanceof Number number && number.longValue() == storyId) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int milestone(int count) {
        int reached = 0;
        for (int milestone : MILESTONES) {
            if (count >= milestone) {
                reached = milestone;
            }
        }
        return reached;
    }

    private static List<String> asStrings(Object raw) {
        if (raw instanceof JSONArray array) {
            return array.toJavaList(String.class);
        }
        if (raw instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return List.of();
    }

    public record Decision(boolean enqueue, long delaySeconds, String reason) {
    }
}
