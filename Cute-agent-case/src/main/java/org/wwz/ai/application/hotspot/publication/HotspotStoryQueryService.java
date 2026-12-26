package org.wwz.ai.application.hotspot.publication;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Service;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.HeatPoint;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.RelatedStory;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.StoryArchiveEntry;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.StoriesArchiveResponse;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.StoryDetail;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.StoryExcerpt;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.StoryFactView;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.StoryReportView;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.StorySource;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.StoryWhyHot;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.TopicLink;
import org.wwz.ai.application.hotspot.support.HotspotTime;
import org.wwz.ai.domain.hotspot.model.Story;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.HotRankingRecord;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.StoryArchiveRow;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.StoryLinkRecord;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.StoryLookup;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.StorySignalRow;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 事件归档、事件详情与热点榜，全部读预计算事件与公开投影。
 */
@Service
public class HotspotStoryQueryService {

    private static final int ARCHIVE_PAGE_SIZE = 30;

    private final HotspotPublicQueryRepository repository;
    private final HotspotProperties properties;
    private final HotspotTopicCatalog catalog;
    private final HotspotMentions mentions;

    public HotspotStoryQueryService(HotspotPublicQueryRepository repository,
                                    HotspotProperties properties,
                                    HotspotTopicCatalog catalog) {
        this.repository = repository;
        this.properties = properties;
        this.catalog = catalog == null ? HotspotTopicCatalog.empty() : catalog;
        this.mentions = new HotspotMentions(this.catalog);
    }

    public StoriesArchiveResponse archive(int page) {
        if (page < 1) {
            throw new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                    "stories page not found");
        }
        long total = repository.countPublicStories();
        int pageCount = Math.max(1, (int) Math.ceil(total / (double) ARCHIVE_PAGE_SIZE));
        if (page > pageCount) {
            throw new HotspotPublicException(HotspotPublicException.Code.REDIRECT,
                    "stories page not found", null,
                    "/api/hotspot/site/stories?page=" + pageCount);
        }
        Instant now = Instant.now();
        List<StoryArchiveRow> rows = repository.listPublicStories(
                ARCHIVE_PAGE_SIZE, (page - 1) * ARCHIVE_PAGE_SIZE);
        List<StoryArchiveEntry> entries = new ArrayList<>();
        String firstLatest = null;
        for (int i = 0; i < rows.size(); i++) {
            StoryArchiveRow row = rows.get(i);
            List<PublicItem> reports = repository.listStoryReports(row.id());
            List<PublicItem> evidence = reports.stream()
                    .filter(report -> !"mention".equals(report.getFactRole())).toList();
            Story story = repository.findStory(row.id()).orElse(null);
            HotspotStoryReads.StoryText text = HotspotStoryReads.resolveText(
                    repository, story, reports, now);
            Instant latest = row.latestAt();
            if (latest == null && text.latest() != null) {
                latest = HotspotStoryReads.reportTime(text.latest());
            }
            String summary = text.digest() != null ? text.digest() : text.summary();
            if ((summary == null || summary.isBlank()) && !evidence.isEmpty()) {
                summary = originSummary(evidence);
            }
            if (i == 0) {
                firstLatest = HotspotTime.format(latest);
            }
            entries.add(new StoryArchiveEntry(
                    row.publicId(), row.title(), cardText(summary, 240),
                    status(latest, now),
                    row.sourceCount(), row.reportCount(),
                    HotspotTime.format(row.firstReportAt()),
                    HotspotTime.format(latest),
                    topicsOf(evidence, 3)));
        }
        return new StoriesArchiveResponse(List.copyOf(entries), page, pageCount,
                ARCHIVE_PAGE_SIZE, (int) total, firstLatest);
    }

    private static String originSummary(List<PublicItem> evidence) {
        Map<String, List<PublicItem>> byFact = new LinkedHashMap<>();
        for (PublicItem report : evidence) {
            String key = report.getFactPublicId() != null ? report.getFactPublicId()
                    : report.getFactId() != null ? "fact-" + report.getFactId()
                    : "item-" + report.getArticleId();
            byFact.computeIfAbsent(key, k -> new ArrayList<>()).add(report);
        }
        Instant earliest = null;
        String summary = null;
        for (List<PublicItem> members : byFact.values()) {
            Instant first = members.stream().map(HotspotStoryQueryService::publishedOrDiscovered)
                    .min(Comparator.naturalOrder()).orElse(Instant.EPOCH);
            if (earliest == null || !first.isAfter(earliest)) {
                List<PublicItem> selected = members.stream()
                        .filter(HotspotSiteMapper::selected).toList();
                PublicItem rep = pickRepresentative(selected.isEmpty() ? members : selected);
                earliest = first;
                summary = rep.getSummary();
            }
        }
        return summary;
    }

    public StoryDetail detail(String publicId) {
        StoryLookup lookup = repository.resolveStory(publicId).orElse(
                new StoryLookup(StoryLookup.Kind.NOT_FOUND, null, null, null));
        if (lookup.getKind() == StoryLookup.Kind.NOT_FOUND || lookup.getStoryId() == null) {
            throw new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                    "story not found");
        }
        if (lookup.getKind() == StoryLookup.Kind.MERGED) {
            throw new HotspotPublicException(HotspotPublicException.Code.MERGED,
                    "story was merged", null,
                    "/api/hotspot/site/stories/" + lookup.getTargetPublicId());
        }
        Story story = repository.findStory(lookup.getStoryId()).orElseThrow(
                () -> new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                        "story not found"));
        List<PublicItem> reports = new ArrayList<>(HotspotStoryReads.sortedReports(
                repository.listStoryReports(lookup.getStoryId())));
        if (reports.isEmpty()) {
            throw new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                    "story not public");
        }
        Instant now = Instant.now();
        List<PublicItem> primaryReports = reports.stream()
                .filter(report -> !"mention".equals(report.getFactRole())).toList();
        if (primaryReports.isEmpty()) {
            throw new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                    "story not public");
        }
        HotspotStoryReads.StoryText text = HotspotStoryReads.resolveText(
                repository, story, reports, now);
        PublicItem latest = text.latest() != null ? text.latest() : text.latestAny();
        if (latest == null) {
            throw new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                    "story not public");
        }
        Set<String> sourceIds = new LinkedHashSet<>();
        for (PublicItem report : reports) {
            if (report.getSourceId() != null) {
                sourceIds.add(report.getSourceId());
            }
        }
        Instant firstAt = primaryReports.stream().map(HotspotStoryQueryService::publishedOrDiscovered)
                .min(Comparator.naturalOrder()).orElse(story.getFirstReportAt());
        Instant latestAt = publishedOrDiscovered(latest);
        String digest = text.digest();
        String summary = text.summary();
        List<StoryFactView> developments = factViews(primaryReports);
        StoryExcerpt excerpt = null;
        if ((digest == null || digest.isBlank()) && (summary == null || summary.isBlank())
                && !developments.isEmpty()) {
            String originFact = developments.get(developments.size() - 1).factId();
            List<PublicItem> members = primaryReports.stream()
                    .filter(p -> factKey(p).equals(originFact)).toList();
            List<PublicItem> selectedMembers = members.stream()
                    .filter(HotspotSiteMapper::selected).toList();
            PublicItem origin = members.isEmpty() ? null
                    : pickRepresentative(selectedMembers.isEmpty() ? members : selectedMembers);
            if (origin != null && origin.getSummary() != null
                    && !origin.getSummary().isBlank()) {
                excerpt = new StoryExcerpt(origin.getArticleId(), origin.getSummary(),
                        origin.getSourceId(), origin.getSourceName());
            }
        }
        Integer rank = hotRank(story.getPublicId(), now);
        List<StorySignalRow> signals = repository.listStorySignals(lookup.getStoryId(), now);
        StoryWhyHot whyHot = whyHot(now, rank, signals);
        List<HeatPoint> heat = HotspotStoryReads.heatSeries(
                repository, lookup.getStoryId(), now).stream()
                .map(row -> new HeatPoint(HotspotTime.format(row.hour()), row.heat(),
                        row.participants()))
                .toList();
        List<RelatedStory> related = new ArrayList<>();
        for (StoryLinkRecord link : repository.listVisibleStoryLinks(
                lookup.getStoryId(), now)) {
            related.add(new RelatedStory(link.otherPublicId(), link.otherTitle(),
                    "storyline".equals(link.relation()) ? "storyline" : "related"));
        }
        List<StoryReportView> officialReports = reports.stream()
                .filter(report -> !"mention".equals(report.getFactRole()))
                .filter(HotspotStoryReads::firstParty)
                .limit(12)
                .map(HotspotStoryQueryService::reportView)
                .toList();
        List<StoryReportView> timeline = reports.stream().limit(100)
                .map(HotspotStoryQueryService::reportView).toList();
        String mentionText = digest != null ? digest
                : summary != null ? summary : excerpt == null ? null : excerpt.text();
        return new StoryDetail(
                story.getPublicId(), story.getTitle(), status(latestAt, now),
                reports.size(), sourceIds.size(),
                HotspotTime.format(firstAt), HotspotTime.format(latestAt),
                digest, HotspotTime.format(story.getDigestUpdatedAt()), summary,
                excerpt, latest.getTitle(), latest.getArticleId(),
                whyHot, developments, officialReports, timeline,
                heat, List.copyOf(related), topicsOf(primaryReports, 6),
                mentions.mentionsIn(mentionText));
    }

    private static StoryReportView reportView(PublicItem report) {
        return new StoryReportView(
                report.getArticleId(), report.getTitle(), report.getSummary(),
                new StorySource(report.getSourceId(), report.getSourceName(),
                        HotspotStoryReads.firstParty(report)),
                HotspotTime.format(publishedOrDiscovered(report)),
                HotspotSiteMapper.selected(report));
    }

    private StoryWhyHot whyHot(Instant now, Integer rank, List<StorySignalRow> signals) {
        Instant from48 = now.minus(Duration.ofHours(48));
        Instant from6 = now.minus(Duration.ofHours(6));
        Instant from24 = now.minus(Duration.ofHours(24));
        Set<String> participants48 = new LinkedHashSet<>();
        Set<String> prior6 = new HashSet<>();
        Set<String> new6 = new LinkedHashSet<>();
        int recentReports = 0;
        for (StorySignalRow signal : signals) {
            if (signal.observedAt() == null || !signal.observedAt().isAfter(from48)
                    || signal.observedAt().isAfter(now)) {
                continue;
            }
            String key = signal.participantKey();
            participants48.add(key);
            if ("editorial".equals(signal.kind()) && signal.observedAt().isAfter(from24)) {
                recentReports++;
            }
        }
        for (StorySignalRow signal : signals) {
            if (signal.observedAt() != null && !signal.observedAt().isAfter(from6)) {
                prior6.add(signal.participantKey());
            }
        }
        for (StorySignalRow signal : signals) {
            if (signal.observedAt() != null && signal.observedAt().isAfter(from6)
                    && !signal.observedAt().isAfter(now)
                    && !prior6.contains(signal.participantKey())) {
                new6.add(signal.participantKey());
            }
        }
        return new StoryWhyHot(participants48.size(), new6.size(), recentReports,
                HotspotStoryReads.observationComplete(repository, signals, now), rank);
    }

    private List<StoryFactView> factViews(List<PublicItem> reports) {
        Map<String, List<PublicItem>> byFact = new LinkedHashMap<>();
        for (PublicItem report : reports) {
            byFact.computeIfAbsent(factKey(report), k -> new ArrayList<>()).add(report);
        }
        List<StoryFactView> out = new ArrayList<>();
        for (Map.Entry<String, List<PublicItem>> entry : byFact.entrySet()) {
            List<PublicItem> members = entry.getValue();
            List<PublicItem> selected = members.stream()
                    .filter(HotspotSiteMapper::selected).toList();
            PublicItem rep = pickRepresentative(selected.isEmpty() ? members : selected);
            Instant firstAt = members.stream().map(HotspotStoryQueryService::publishedOrDiscovered)
                    .min(Comparator.naturalOrder()).orElse(null);
            out.add(new StoryFactView(entry.getKey(), rep.getTitle(),
                    HotspotTime.format(firstAt), members.size(),
                    reportView(rep)));
        }
        out.sort(Comparator.comparing(StoryFactView::firstReportAt,
                Comparator.nullsLast(Comparator.reverseOrder())));
        return out;
    }

    private static String factKey(PublicItem report) {
        return report.getFactPublicId() != null ? report.getFactPublicId()
                : report.getFactId() != null ? "fact-" + report.getFactId()
                : "item-" + report.getArticleId();
    }

    private Integer hotRank(String publicId, Instant now) {
        HotRankingRecord ranking = HotspotPublicRanking.current(repository, now);
        if (ranking == null) {
            return null;
        }
        for (Object raw : array(ranking.entries())) {
            if (raw instanceof JSONObject entry
                    && publicId.equals(entry.getString("storyPublicId"))) {
                return entry.getIntValue("rank");
            }
        }
        return null;
    }

    private List<TopicLink> topicsOf(List<PublicItem> reports, int limit) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (PublicItem report : reports) {
            for (String slug : catalog.matchSlugs(report.getTitle(),
                    report.getOriginalTitle(), report.getTags())) {
                counts.merge(slug, 1, Integer::sum);
            }
        }
        List<String> ordered = new ArrayList<>(counts.keySet());
        List<String> order = catalog.getTopics().stream()
                .map(HotspotTopicCatalog.Topic::getSlug).toList();
        ordered.sort(Comparator.comparing((String slug) -> counts.get(slug)).reversed()
                .thenComparingInt(order::indexOf));
        List<TopicLink> out = new ArrayList<>();
        for (String slug : ordered.stream().limit(limit).toList()) {
            catalog.find(slug).ifPresent(topic ->
                    out.add(new TopicLink(topic.getSlug(), topic.getName())));
        }
        return List.copyOf(out);
    }

    private static PublicItem pickRepresentative(List<PublicItem> members) {
        return members.stream().min(Comparator
                        .comparingInt(HotspotStoryQueryService::representativePriority)
                        .thenComparingInt(item -> "full".equals(item.getBodyMode()) ? 0 : 1)
                        .thenComparing(item -> item.getScore() == null
                                ? java.math.BigDecimal.ZERO : item.getScore(),
                                Comparator.reverseOrder())
                        .thenComparing(PublicItem::getTimelineAt,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(item -> item.getArticleId() == null
                                ? "" : item.getArticleId()))
                .orElseThrow();
    }

    private static int representativePriority(PublicItem item) {
        if ("T1".equalsIgnoreCase(item.getSourceTier())) {
            return 0;
        }
        String owner = normalizeEntity(item.getOwnerEntityId());
        if (owner == null || item.getFactSubject() == null
                || item.getFactSubject().isBlank()) {
            return 3;
        }
        boolean anyBlank = false;
        boolean containsOwner = false;
        for (String subject : item.getFactSubject().split("[,，、;；+＋&＆/]")) {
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
        if ("organization".equals(item.getPublisherRole())) {
            return 1;
        }
        if ("person".equals(item.getPublisherRole())) {
            return 2;
        }
        return 3;
    }

    private static String normalizeEntity(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC)
                .trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
    }

    private static Instant publishedOrDiscovered(PublicItem item) {
        if (item.getPublishedAt() != null) {
            return item.getPublishedAt();
        }
        return item.getDiscoveredAt() == null ? Instant.EPOCH : item.getDiscoveredAt();
    }

    private static String cardText(String text, int max) {
        if (text == null) {
            return null;
        }
        int[] cps = text.codePoints().toArray();
        if (cps.length <= max) {
            return text;
        }
        return new String(cps, 0, max) + "…";
    }

    private static String status(Instant latestAt, Instant now) {
        if (latestAt == null) {
            return "settled";
        }
        long ageHours = Duration.between(latestAt, now).toHours();
        if (ageHours < 24) {
            return "active";
        }
        return ageHours < 72 ? "watching" : "settled";
    }

    private static List<?> array(Object value) {
        if (value instanceof JSONArray array) {
            return array;
        }
        if (value instanceof List<?> list) {
            return list;
        }
        return List.of();
    }
}
