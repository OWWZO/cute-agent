package org.wwz.ai.application.hotspot.events;

import com.alibaba.fastjson.JSON;
import lombok.Builder;
import lombok.Value;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.events.HotspotHeatService.HeatSnapshot;
import org.wwz.ai.application.hotspot.events.HotspotHeatService.Participant;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.HotRankingRecord;
import org.wwz.ai.domain.hotspot.model.Story;
import org.wwz.ai.domain.hotspot.reports.HotspotReportItem;
import org.wwz.ai.types.hotspot.enums.FactRole;
import org.wwz.ai.types.hotspot.enums.Tier;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 预计算热点榜：Top 10、独立参与者 >= 2 且至少一名编辑参与，与 6 小时前窗口比较生成趋势和徽章。
 */
@Service
public class HotspotHotRankingService {

    public static final int HOT_LIMIT = 10;
    public static final String RULE_VERSION = "heat-48h-decay24h-v1";
    private static final long DECAY_REFRESH_MS = 3_600_000L;

    private final HotspotEventRepository events;
    private final HotspotHeatService heatService;

    public HotspotHotRankingService(HotspotEventRepository events,
                                    HotspotHeatService heatService) {
        this.events = events;
        this.heatService = heatService;
    }

    public RankingResult compute(Instant at) {
        Map<Long, HeatSnapshot> heat = heatService.heatForAll(at);
        List<HeatSnapshot> rows = heat.values().stream()
                .filter(row -> row.participants() >= HotspotHeatService.MIN_PARTICIPANTS
                        && row.editorialParticipants() >= HotspotHeatService.MIN_EDITORIAL_PARTICIPANTS)
                .sorted(Comparator.comparingDouble(HeatSnapshot::heat).reversed()
                        .thenComparing(row -> latestOf(row, at), Comparator.reverseOrder())
                        .thenComparingLong(HeatSnapshot::storyId))
                .toList();
        List<Map<String, Object>> entries = new ArrayList<>();
        for (HeatSnapshot row : rows) {
            if (entries.size() >= HOT_LIMIT) {
                break;
            }
            Story story = events.findStoryById(row.storyId()).orElse(null);
            if (story == null || story.getMergedInto() != null) {
                continue;
            }
            List<HotspotReportItem> reports = events.listStoryReports(row.storyId()).stream()
                    .filter(item -> item.getFactRole() != FactRole.MENTION)
                    .toList();
            if (reports.isEmpty()) {
                continue;
            }
            HotspotReportItem representative = pickRepresentative(reports);
            Instant firstAt = story.getFirstReportAt();
            for (HotspotReportItem report : reports) {
                Instant time = reportTime(report);
                if (firstAt == null || time.isBefore(firstAt)) {
                    firstAt = time;
                }
            }
            if (firstAt == null) {
                firstAt = at;
            }
            Instant latestAt = story.getLatestAt();
            for (HotspotReportItem report : reports) {
                Instant time = reportTime(report);
                if (latestAt == null || time.isAfter(latestAt)) {
                    latestAt = time;
                }
            }
            if (latestAt == null) {
                latestAt = latestAtOf(row, at);
            }
            double pct = row.heatPrev() > 0d ? (row.heat() - row.heatPrev()) / row.heatPrev() : 0d;
            boolean newStory = at.toEpochMilli() - firstAt.toEpochMilli() < 6 * 3_600_000L;
            boolean surge = row.recent6h() >= 3
                    && row.participants() > 0
                    && (double) row.recent6h() / row.participants() >= 0.5d;
            List<String> badges = new ArrayList<>();
            if (surge) {
                badges.add("surge");
            }
            if (newStory) {
                badges.add("new");
            }
            if (!surge && row.heatPrev() > 0d && pct > 0.15d) {
                badges.add("rising");
            }
            List<Participant> participants = row.activeParticipants();
            Set<String> sourceNames = new LinkedHashSet<>();
            List<Map<String, Object>> participantMaps = new ArrayList<>();
            for (Participant participant : participants) {
                if (sourceNames.size() < 8 && "editorial".equals(participant.kind())) {
                    sourceNames.add(participant.name());
                }
                if (participantMaps.size() < 40) {
                    Map<String, Object> map = new LinkedHashMap<>();
                    map.put("sourceId", participant.sourceId());
                    map.put("name", participant.name());
                    map.put("kind", participant.kind());
                    map.put("tier", participant.tier());
                    participantMaps.add(map);
                }
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("rank", entries.size() + 1);
            entry.put("storyId", row.storyId());
            entry.put("storyPublicId", story.getPublicId());
            entry.put("title", story.getTitle());
            entry.put("heat", row.heat());
            String trend;
            if (row.heatPrev() <= 0d) {
                trend = "new";
            } else if (pct > 0.1d) {
                trend = "up";
            } else if (pct < -0.1d) {
                trend = "down";
            } else {
                trend = "flat";
            }
            entry.put("trend", trend);
            entry.put("trendPct", row.heatPrev() > 0d
                    ? Math.round(pct * 1000d) / 10d : null);
            entry.put("badges", badges);
            entry.put("participantCount", row.participants());
            entry.put("sourceCount", row.editorialParticipants());
            entry.put("signalCount", row.signalParticipants());
            entry.put("reportCount", reports.size());
            entry.put("sourceNames", List.copyOf(sourceNames));
            entry.put("latestAt", latestAt.toString());
            entry.put("firstReportAt", firstAt.toString());
            entry.put("representativeItemId", representative.getArticleId());
            entry.put("representativeUrl", representative.getUrl());
            entry.put("representativeSource", representative.getSourceName());
            entry.put("participants", participantMaps);
            entries.add(entry);
        }
        HotRankingRecord prior = events.findLatestHotRanking().orElse(null);
        boolean changed = prior == null || !RULE_VERSION.equals(prior.ruleVersion())
                || prior.computedAt() == null
                || at.toEpochMilli() - prior.computedAt().toEpochMilli() >= DECAY_REFRESH_MS
                || rankingChanged(prior.entries(), entries);
        if (changed) {
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("windowHours", HotspotHeatService.HEAT_WINDOW_HOURS);
            evidence.put("halfLifeHours", HotspotHeatService.HALF_LIFE_HOURS);
            evidence.put("minParticipants", HotspotHeatService.MIN_PARTICIPANTS);
            evidence.put("candidates", rows.size());
            events.insertHotRanking(at, RULE_VERSION, entries, evidence, true);
        }
        return new RankingResult(entries.size(), changed);
    }

    private static HotspotReportItem pickRepresentative(List<HotspotReportItem> reports) {
        return reports.stream()
                .sorted(Comparator.comparing((HotspotReportItem r) -> !r.isSelected())
                        .thenComparingInt(r -> tierOrder(r.getSourceTier()))
                        .thenComparing(r -> !r.isFirstParty())
                        .thenComparing(Comparator.comparing(
                                (HotspotReportItem r) -> r.getScore() == null
                                        ? -1d : r.getScore().doubleValue()).reversed())
                        .thenComparing(HotspotHotRankingService::reportTime)
                        .thenComparing(HotspotReportItem::getArticleId))
                .findFirst().orElseThrow();
    }

    private static int tierOrder(Tier tier) {
        if (tier == null) {
            return 3;
        }
        return switch (tier) {
            case T1 -> 0;
            case T1_5 -> 1;
            case T2 -> 2;
            case EXCLUDE_MP -> 3;
        };
    }

    private static Instant reportTime(HotspotReportItem item) {
        if (item.getTimelineAt() != null) {
            return item.getTimelineAt();
        }
        if (item.getPublishedAt() != null) {
            return item.getPublishedAt();
        }
        return Instant.EPOCH;
    }

    private static Instant latestOf(HeatSnapshot row, Instant fallback) {
        return row.activeParticipants().stream()
                .map(Participant::at)
                .max(Comparator.naturalOrder())
                .orElse(fallback);
    }

    private static Instant latestAtOf(HeatSnapshot row, Instant fallback) {
        return latestOf(row, fallback);
    }

    @SuppressWarnings("unchecked")
    private static boolean rankingChanged(Object previousRaw, List<Map<String, Object>> next) {
        if (previousRaw == null) {
            return true;
        }
        Object parsed = previousRaw instanceof List<?> ? previousRaw
                : JSON.parseArray(JSON.toJSONString(previousRaw));
        if (!(parsed instanceof List<?> previous) || previous.size() != next.size()) {
            return true;
        }
        for (int i = 0; i < next.size(); i++) {
            if (!(previous.get(i) instanceof Map<?, ?> prev)) {
                return true;
            }
            Map<String, Object> current = next.get(i);
            for (String key : List.of("rank", "storyId", "storyPublicId", "title", "trend",
                    "participantCount", "sourceCount", "signalCount", "reportCount",
                    "latestAt", "firstReportAt", "representativeItemId",
                    "representativeUrl", "representativeSource")) {
                if (!String.valueOf(prev.get(key)).equals(String.valueOf(current.get(key)))) {
                    return true;
                }
            }
            if (!String.valueOf(prev.get("badges")).equals(String.valueOf(current.get("badges")))
                    || !String.valueOf(prev.get("sourceNames")).equals(String.valueOf(current.get("sourceNames")))
                    || !String.valueOf(prev.get("participants")).equals(String.valueOf(current.get("participants")))) {
                return true;
            }
            double prevHeat = prev.get("heat") instanceof Number number ? number.doubleValue() : 0d;
            double nextHeat = current.get("heat") instanceof Number number ? number.doubleValue() : 0d;
            if (Math.round(prevHeat) != Math.round(nextHeat)) {
                return true;
            }
        }
        return false;
    }

    @Value
    @Builder
    public static class RankingResult {
        int entries;
        boolean changed;
    }
}
