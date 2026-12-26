package org.wwz.ai.application.hotspot.publication;

import org.wwz.ai.application.hotspot.events.HotspotDigestService;
import org.wwz.ai.application.hotspot.events.HotspotHeatService;
import org.wwz.ai.domain.hotspot.model.Story;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.SourceClock;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.StoryDigestSnapshot;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.StoryHeatRow;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.StorySignalRow;
import org.wwz.ai.domain.hotspot.reports.HotspotReportItem;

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
 * 事件公开读取共享语义：当前综述校验、最新公开报道、当前热度序列与观察完整性。
 */
final class HotspotStoryReads {

    private static final int HEAT_WINDOW_HOURS = 48;
    private static final int HALF_LIFE_HOURS = 24;

    private HotspotStoryReads() {
    }

    record StoryText(String digest, Instant digestUpdatedAt, String summary,
                     PublicItem latest, PublicItem latestAny) {
    }

    static StoryText resolveText(HotspotPublicQueryRepository repository, Story story,
                                 List<PublicItem> reports, Instant now) {
        String digest = null;
        Instant digestUpdatedAt = null;
        if (story != null && story.getId() != null && story.getDigest() != null
                && !story.getDigest().isBlank()) {
            StoryDigestSnapshot saved = repository.findStoryDigest(
                    story.getId(), story.getDigestVersion()).orElse(null);
            if (saved != null && story.getDigest().equals(saved.digest())
                    && saved.articleIds() != null && !saved.articleIds().isEmpty()
                    && saved.inputsHash() != null && !saved.inputsHash().isBlank()) {
                Set<String> savedIds = new LinkedHashSet<>(saved.articleIds());
                List<PublicItem> savedReports = reports.stream()
                        .filter(report -> !"mention".equals(report.getFactRole()))
                        .filter(report -> HotspotReportQueryService.listed(report, now))
                        .filter(report -> savedIds.contains(report.getArticleId()))
                        .toList();
                if (savedReports.size() == savedIds.size()) {
                    List<HotspotReportItem> digestReports = savedReports.stream()
                            .map(HotspotStoryReads::digestItem)
                            .toList();
                    if (HotspotDigestService.inputsHash(digestReports).equals(saved.inputsHash())) {
                        digest = story.getDigest();
                        digestUpdatedAt = story.getDigestUpdatedAt();
                    }
                }
            }
        }
        String summary = null;
        if (story != null && story.getSummary() != null && !story.getSummary().isBlank()) {
            boolean supported = reports.stream()
                    .filter(report -> !"mention".equals(report.getFactRole()))
                    .filter(report -> HotspotReportQueryService.listed(report, now))
                    .anyMatch(report -> story.getSummary().equals(report.getSummary()));
            if (supported) {
                summary = story.getSummary();
            }
        }
        List<PublicItem> sorted = sortedReports(reports);
        PublicItem latest = sorted.stream()
                .filter(report -> !"mention".equals(report.getFactRole()))
                .filter(report -> HotspotReportQueryService.listed(report, now))
                .findFirst().orElse(null);
        PublicItem latestAny = sorted.stream()
                .filter(report -> !"mention".equals(report.getFactRole()))
                .findFirst().orElse(null);
        return new StoryText(digest, digestUpdatedAt, summary, latest, latestAny);
    }

    static List<PublicItem> sortedReports(List<PublicItem> reports) {
        return reports.stream()
                .sorted(Comparator.comparing(HotspotStoryReads::reportTime).reversed()
                        .thenComparing(PublicItem::getArticleId,
                                Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
    }

    static List<StoryHeatRow> heatSeries(HotspotPublicQueryRepository repository, long storyId,
                                         Instant now) {
        List<StoryHeatRow> hours = repository.listStoryHeatHours(
                storyId, now.minus(Duration.ofDays(7)), now);
        if (hours.isEmpty()) {
            return List.of();
        }
        Instant since = hours.get(0).hour().minus(Duration.ofHours(HEAT_WINDOW_HOURS));
        List<StorySignalRow> signals = repository.listStorySignals(storyId, now).stream()
                .filter(signal -> signal.observedAt() != null
                        && signal.observedAt().isAfter(since)
                        && !signal.observedAt().isAfter(now))
                .toList();
        Set<String> late = new LinkedHashSet<>();
        for (StorySignalRow signal : signals) {
            if (signal.sourceSince() != null && signal.sourceSince().isAfter(since)) {
                late.add(signal.participantKey());
            }
        }
        Map<String, List<Instant>> times = new LinkedHashMap<>();
        for (StorySignalRow signal : signals) {
            if (late.contains(signal.participantKey())) {
                continue;
            }
            times.computeIfAbsent(signal.participantKey(), ignored -> new ArrayList<>())
                    .add(signal.observedAt());
        }
        List<StoryHeatRow> out = new ArrayList<>();
        boolean positive = false;
        for (StoryHeatRow hour : hours) {
            Instant at = hour.hour();
            Instant windowStart = at.minus(Duration.ofHours(HEAT_WINDOW_HOURS));
            double heat = 0d;
            int participants = 0;
            for (List<Instant> observed : times.values()) {
                Instant last = null;
                for (Instant value : observed) {
                    if (!value.isAfter(at) && value.isAfter(windowStart)
                            && (last == null || value.isAfter(last))) {
                        last = value;
                    }
                }
                if (last == null) {
                    continue;
                }
                double hoursAgo = Duration.between(last, at).toMillis() / 3_600_000d;
                heat += Math.pow(0.5d, hoursAgo / HALF_LIFE_HOURS);
                participants++;
            }
            double rounded = HotspotHeatService.heatIndex(heat);
            positive |= rounded > 0d;
            out.add(new StoryHeatRow(at, rounded, participants));
        }
        return positive ? List.copyOf(out) : List.of();
    }

    static boolean observationComplete(HotspotPublicQueryRepository repository,
                                       List<StorySignalRow> signals, Instant now) {
        Set<String> behind = behindSources(repository.listSourceClocks(), now);
        if (behind.isEmpty()) {
            return true;
        }
        Instant from = now.minus(Duration.ofHours(48));
        for (StorySignalRow signal : signals) {
            if (signal.sourceId() != null && behind.contains(signal.sourceId())
                    && signal.observedAt() != null && signal.observedAt().isAfter(from)
                    && !signal.observedAt().isAfter(now)) {
                return false;
            }
        }
        return true;
    }

    static boolean firstParty(PublicItem report) {
        return "T1".equalsIgnoreCase(report.getSourceTier());
    }

    static Instant reportTime(PublicItem report) {
        if (report.getPublishedAt() != null) {
            return report.getPublishedAt();
        }
        return report.getDiscoveredAt() == null ? Instant.EPOCH : report.getDiscoveredAt();
    }

    private static Set<String> behindSources(List<SourceClock> clocks, Instant at) {
        Set<String> behind = new LinkedHashSet<>();
        for (SourceClock clock : clocks) {
            long graceMinutes = Math.max(clock.intervalMinutes() * 3L, 90L);
            if (clock.lastOkAt() == null
                    || clock.lastOkAt().isBefore(at.minus(Duration.ofMinutes(graceMinutes)))) {
                behind.add(clock.id());
            }
        }
        return behind;
    }

    private static HotspotReportItem digestItem(PublicItem item) {
        return HotspotReportItem.builder()
                .articleId(item.getArticleId())
                .factId(item.getFactId())
                .title(item.getTitle())
                .summary(item.getSummary())
                .sourceId(item.getSourceId())
                .sourceName(item.getSourceName())
                .firstParty(item.isFirstParty())
                .timelineAt(item.getTimelineAt())
                .publishedAt(item.getPublishedAt())
                .discoveredAt(item.getDiscoveredAt())
                .factSubject(item.getFactSubject())
                .factAction(item.getFactAction())
                .factObject(item.getFactObject())
                .factConditions(item.isSuppressOriginal() ? null : item.getFactConditions())
                .evidence(item.isSuppressOriginal() ? null : item.getFactEvidence())
                .structuredFact(item.isSuppressOriginal() ? null : item.getFactStructured())
                .build();
    }
}
