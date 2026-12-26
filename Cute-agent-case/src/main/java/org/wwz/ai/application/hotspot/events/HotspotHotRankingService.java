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
import org.wwz.ai.types.hotspot.enums.Tier;

import java.time.Duration;
import java.time.Instant;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 预计算热点榜：Top 10、独立参与者 >= 2 且至少一名编辑参与，与 6 小时前窗口比较生成趋势和徽章。
 */
@Service
public class HotspotHotRankingService {

    public static final int HOT_LIMIT = 10;
    public static final String RULE_VERSION = "heat-v1-48h-halflife24h";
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
        List<HeatSnapshot> candidates = heat.values().stream()
                .filter(row -> row.participants() >= HotspotHeatService.MIN_PARTICIPANTS
                        && row.editorialParticipants() >= HotspotHeatService.MIN_EDITORIAL_PARTICIPANTS)
                .toList();
        Map<Long, Story> stories = new LinkedHashMap<>();
        for (HeatSnapshot row : candidates) {
            Story story = events.findStoryById(row.storyId()).orElse(null);
            if (story != null && story.getMergedInto() == null) {
                stories.put(row.storyId(), story);
            }
        }
        List<HeatSnapshot> rows = candidates.stream()
                .filter(row -> stories.containsKey(row.storyId()))
                .sorted(Comparator.comparingDouble(HeatSnapshot::heat).reversed()
                        .thenComparing(row -> stories.get(row.storyId()).getLatestAt(),
                                Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparingLong(HeatSnapshot::storyId))
                .toList();
        List<Map<String, Object>> entries = new ArrayList<>();
        for (HeatSnapshot row : rows) {
            if (entries.size() >= HOT_LIMIT) {
                break;
            }
            Story story = stories.get(row.storyId());
            List<HotspotReportItem> reports = events.listStoryReports(row.storyId());
            if (reports.isEmpty()) {
                continue;
            }
            HotspotReportItem representative = pickStoryRepresentative(reports);
            Instant firstAt = story.getFirstReportAt() != null
                    ? story.getFirstReportAt() : reportAt(reports.get(0));
            Instant latestAt = story.getLatestAt() != null ? story.getLatestAt()
                    : reports.stream().map(HotspotHotRankingService::reportAt)
                            .max(Comparator.naturalOrder()).orElse(at);
            double heatValue = HotspotHeatService.heatIndex(row.heat());
            double prevAll = HotspotHeatService.heatIndex(row.heatPrev());
            double current = row.uncomparable() > 0
                    ? HotspotHeatService.heatIndex(row.heatObs()) : heatValue;
            double previous = row.uncomparable() > 0
                    ? HotspotHeatService.heatIndex(row.heatPrevObs()) : prevAll;
            Double pct = previous > 0d ? (current - previous) / previous : null;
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
            if (!surge && pct != null && pct > 0.15d) {
                badges.add("rising");
            }
            List<Participant> participants = row.activeParticipants();
            List<String> sourceNames = participants.stream()
                    .filter(participant -> "editorial".equals(participant.kind()))
                    .sorted(Comparator.comparing(Participant::at).reversed())
                    .map(Participant::name)
                    .distinct()
                    .limit(8)
                    .toList();
            List<Map<String, Object>> participantMaps = new ArrayList<>();
            for (Participant participant : participants) {
                if (participantMaps.size() >= 40) {
                    break;
                }
                Map<String, Object> map = new LinkedHashMap<>();
                map.put("sourceId", participant.sourceId());
                map.put("name", participant.name());
                map.put("kind", participant.kind());
                map.put("tier", participant.tier());
                participantMaps.add(map);
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("rank", entries.size() + 1);
            entry.put("storyId", row.storyId());
            entry.put("storyPublicId", story.getPublicId());
            entry.put("title", story.getTitle());
            entry.put("heat", heatValue);
            String trend;
            if (prevAll <= 0d) {
                trend = "new";
            } else if (pct == null) {
                trend = "unknown";
            } else if (pct > 0.1d) {
                trend = "up";
            } else if (pct < -0.1d) {
                trend = "down";
            } else {
                trend = "flat";
            }
            entry.put("trend", trend);
            entry.put("trendPct", pct != null
                    ? Math.round(pct * 1000d) / 10d : null);
            entry.put("badges", badges);
            entry.put("participantCount", row.participants());
            entry.put("sourceCount", row.editorialParticipants());
            entry.put("signalCount", row.signalParticipants());
            entry.put("reportCount", reports.size());
            entry.put("sourceNames", sourceNames);
            entry.put("latestAt", latestAt.toString());
            entry.put("firstReportAt", firstAt.toString());
            entry.put("representativeItemId", representative.getArticleId());
            entry.put("representativeUrl", representative.getUrl());
            entry.put("representativeSource", representative.getSourceName());
            entry.put("participants", participantMaps);
            entries.add(entry);
        }
        HotRankingRecord prior = events.findLatestHotRanking().orElse(null);
        boolean decayRefresh = prior != null && !entries.isEmpty()
                && prior.computedAt() != null
                && at.toEpochMilli() - prior.computedAt().toEpochMilli() >= DECAY_REFRESH_MS;
        boolean changed = prior == null || !RULE_VERSION.equals(prior.ruleVersion())
                || decayRefresh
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

    private static HotspotReportItem pickStoryRepresentative(List<HotspotReportItem> reports) {
        Map<Long, List<HotspotReportItem>> byFact = new LinkedHashMap<>();
        for (HotspotReportItem report : reports) {
            byFact.computeIfAbsent(report.getFactId(), ignored -> new ArrayList<>()).add(report);
        }
        List<HotspotReportItem> members = byFact.values().stream()
                .sorted(Comparator
                        .comparingInt((List<HotspotReportItem> list) -> distinctSources(list))
                        .reversed()
                        .thenComparing(list -> list.stream()
                                .map(HotspotHotRankingService::timelineAt)
                                .min(Comparator.naturalOrder()).orElse(Instant.MAX))
                        .thenComparing(list -> list.get(0).getFactId() == null
                                ? Long.MAX_VALUE : list.get(0).getFactId()))
                .findFirst().orElse(reports);
        List<HotspotReportItem> selected = members.stream()
                .filter(HotspotReportItem::isSelected).toList();
        return pickRepresentative(selected.isEmpty() ? members : selected);
    }

    private static int distinctSources(List<HotspotReportItem> reports) {
        Set<String> sources = new LinkedHashSet<>();
        for (HotspotReportItem report : reports) {
            sources.add(report.getSourceId());
        }
        return sources.size();
    }

    private static HotspotReportItem pickRepresentative(List<HotspotReportItem> reports) {
        return reports.stream()
                .sorted(Comparator.comparingInt(HotspotHotRankingService::representativePriority)
                        .thenComparingInt(r -> "full".equals(r.getBodyMode()) ? 0 : 1)
                        .thenComparing(Comparator.comparing(
                                (HotspotReportItem r) -> r.getScore() == null
                                        ? 0d : r.getScore().doubleValue()).reversed())
                        .thenComparing(HotspotHotRankingService::timelineAt)
                        .thenComparing(r -> r.getArticleId() == null ? "" : r.getArticleId()))
                .findFirst().orElseThrow();
    }

    private static int representativePriority(HotspotReportItem report) {
        if (report.getSourceTier() == Tier.T1) {
            return 0;
        }
        String owner = normalizeEntity(report.getOwnerEntityId());
        if (owner == null || report.getFactSubject() == null
                || report.getFactSubject().isBlank()) {
            return 3;
        }
        String[] subjects = report.getFactSubject().split("[,，、;；+＋&＆/]");
        boolean anyBlank = false;
        boolean containsOwner = false;
        for (String subject : subjects) {
            String identity = normalizeEntity(subject);
            if (identity == null) {
                anyBlank = true;
            } else if (identity.equals(owner)) {
                containsOwner = true;
            }
        }
        if (anyBlank || !containsOwner) {
            return 3;
        }
        if ("organization".equals(report.getPublisherRole())) {
            return 1;
        }
        if ("person".equals(report.getPublisherRole())) {
            return 2;
        }
        return 3;
    }

    private static String normalizeEntity(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return Normalizer.normalize(value, Normalizer.Form.NFKC)
                .trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
    }

    private static Instant timelineAt(HotspotReportItem item) {
        if (item.getTimelineAt() != null) {
            return item.getTimelineAt();
        }
        return Instant.MAX;
    }

    private static Instant reportAt(HotspotReportItem item) {
        if (item.getPublishedAt() != null) {
            return item.getPublishedAt();
        }
        return item.getDiscoveredAt() == null ? Instant.EPOCH : item.getDiscoveredAt();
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
            if (Math.round(nextHeat) > Math.round(prevHeat)) {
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
