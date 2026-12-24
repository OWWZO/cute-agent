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
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 事件归档、事件详情与热点榜，全部读预计算事件与公开投影。
 */
@Service
public class HotspotStoryQueryService {

    private static final int ARCHIVE_PAGE_SIZE = 12;

    private final HotspotPublicQueryRepository repository;
    private final HotspotProperties properties;
    private final HotspotTopicCatalog catalog;

    public HotspotStoryQueryService(HotspotPublicQueryRepository repository,
                                    HotspotProperties properties,
                                    HotspotTopicCatalog catalog) {
        this.repository = repository;
        this.properties = properties;
        this.catalog = catalog == null ? HotspotTopicCatalog.empty() : catalog;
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
        Instant latestAt = null;
        for (StoryArchiveRow row : rows) {
            if (row.latestAt() != null
                    && (latestAt == null || row.latestAt().isAfter(latestAt))) {
                latestAt = row.latestAt();
            }
            entries.add(new StoryArchiveEntry(
                    row.publicId(), row.title(), row.summary(), status(row.latestAt(), now),
                    row.sourceCount(), row.reportCount(),
                    HotspotTime.format(row.firstReportAt()),
                    HotspotTime.format(row.latestAt()),
                    topicsFor(List.of(row.title()))));
        }
        return new StoriesArchiveResponse(List.copyOf(entries), page, pageCount,
                ARCHIVE_PAGE_SIZE, (int) total, HotspotTime.format(latestAt));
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
        List<PublicItem> reports = new ArrayList<>(repository.listStoryReports(lookup.getStoryId()));
        if (reports.isEmpty()) {
            throw new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                    "story not public");
        }
        reports.sort(Comparator.comparing(HotspotStoryQueryService::reportTime).reversed()
                .thenComparing(PublicItem::getArticleId, Comparator.reverseOrder()));
        Instant now = Instant.now();
        Set<String> sourceIds = new LinkedHashSet<>();
        List<StoryReportView> timeline = new ArrayList<>();
        List<StoryReportView> officialReports = new ArrayList<>();
        for (PublicItem report : reports) {
            if (report.getSourceId() != null) {
                sourceIds.add(report.getSourceId());
            }
            StoryReportView view = new StoryReportView(
                    report.getArticleId(), report.getTitle(), report.getSummary(),
                    new StorySource(report.getSourceId(), report.getSourceName(),
                            report.isFirstParty() || "T1".equalsIgnoreCase(report.getSourceTier())),
                    HotspotTime.format(reportTime(report)),
                    HotspotSiteMapper.selected(report));
            timeline.add(view);
            if (view.source().firstParty() && officialReports.size() < 10) {
                officialReports.add(view);
            }
        }
        Instant firstAt = reports.stream().map(HotspotStoryQueryService::reportTime)
                .min(Comparator.naturalOrder()).orElse(story.getFirstReportAt());
        Instant latestAt = reports.stream().map(HotspotStoryQueryService::reportTime)
                .max(Comparator.naturalOrder()).orElse(story.getLatestAt());
        String digest = story.getDigest() == null || story.getDigest().isBlank()
                ? story.getSummary() : story.getDigest();
        String summary = story.getSummary();
        StoryExcerpt excerpt = null;
        if ((digest == null || digest.isBlank()) && (summary == null || summary.isBlank())) {
            PublicItem first = reports.get(reports.size() - 1);
            excerpt = new StoryExcerpt(first.getArticleId(), first.getSummary(),
                    first.getSourceId(), first.getSourceName());
        }
        Integer rank = hotRank(story.getPublicId());
        int participants48h = distinctSources(reports, now.minus(Duration.ofHours(48)), now);
        int newParticipants6h = distinctSources(reports, now.minus(Duration.ofHours(6)), now);
        int recentReports24h = (int) reports.stream()
                .filter(report -> !reportTime(report).isBefore(now.minus(Duration.ofHours(24))))
                .count();
        List<StoryFactView> developments = factViews(reports);
        List<HeatPoint> heat = heatPoints(reports, now);
        List<RelatedStory> related = new ArrayList<>();
        for (StoryLinkRecord link : repository.listStoryLinks(lookup.getStoryId())) {
            related.add(new RelatedStory(link.otherPublicId(), link.otherTitle(),
                    "storyline".equals(link.relation()) ? "storyline" : "related"));
        }
        List<String> titles = reports.stream().map(PublicItem::getTitle).toList();
        return new StoryDetail(
                story.getPublicId(), story.getTitle(), status(latestAt, now),
                reports.size(), sourceIds.size(),
                HotspotTime.format(firstAt), HotspotTime.format(latestAt),
                digest, HotspotTime.format(story.getDigestUpdatedAt()), summary,
                excerpt, reports.get(0).getTitle(), reports.get(0).getArticleId(),
                new StoryWhyHot(participants48h, newParticipants6h, recentReports24h,
                        true, rank),
                developments, List.copyOf(officialReports), List.copyOf(timeline),
                heat, List.copyOf(related), topicsFor(titles), List.of());
    }

    private List<StoryFactView> factViews(List<PublicItem> reports) {
        Map<String, List<PublicItem>> byFact = new LinkedHashMap<>();
        for (PublicItem report : reports) {
            String key = report.getFactPublicId() != null ? report.getFactPublicId()
                    : report.getFactId() != null ? "fact-" + report.getFactId()
                    : "item-" + report.getArticleId();
            byFact.computeIfAbsent(key, k -> new ArrayList<>()).add(report);
        }
        List<StoryFactView> out = new ArrayList<>();
        for (Map.Entry<String, List<PublicItem>> entry : byFact.entrySet()) {
            List<PublicItem> members = entry.getValue();
            PublicItem rep = members.get(0);
            Instant firstAt = members.stream().map(HotspotStoryQueryService::reportTime)
                    .min(Comparator.naturalOrder()).orElse(null);
            out.add(new StoryFactView(entry.getKey(), rep.getTitle(),
                    HotspotTime.format(firstAt), members.size(),
                    new StoryReportView(rep.getArticleId(), rep.getTitle(), rep.getSummary(),
                            new StorySource(rep.getSourceId(), rep.getSourceName(),
                                    rep.isFirstParty()
                                            || "T1".equalsIgnoreCase(rep.getSourceTier())),
                            HotspotTime.format(reportTime(rep)),
                            HotspotSiteMapper.selected(rep))));
        }
        return out;
    }

    private List<HeatPoint> heatPoints(List<PublicItem> reports, Instant now) {
        Instant start = now.truncatedTo(ChronoUnit.HOURS).minus(23, ChronoUnit.HOURS);
        List<HeatPoint> out = new ArrayList<>();
        for (int hour = 0; hour < 24; hour++) {
            Instant from = start.plus(hour, ChronoUnit.HOURS);
            Instant to = from.plus(1, ChronoUnit.HOURS);
            List<PublicItem> bucket = reports.stream()
                    .filter(report -> !reportTime(report).isBefore(from)
                            && reportTime(report).isBefore(to))
                    .toList();
            long participants = bucket.stream().map(PublicItem::getSourceId)
                    .filter(java.util.Objects::nonNull).distinct().count();
            out.add(new HeatPoint(HotspotTime.format(from), bucket.size(), (int) participants));
        }
        return List.copyOf(out);
    }

    private Integer hotRank(String publicId) {
        HotRankingRecord ranking = repository.findLatestHotRanking().orElse(null);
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

    private List<TopicLink> topicsFor(List<String> titles) {
        String text = String.join(" ", titles);
        List<TopicLink> out = new ArrayList<>();
        for (String slug : catalog.matchSlugs(text)) {
            catalog.find(slug).ifPresent(topic ->
                    out.add(new TopicLink(topic.getSlug(), topic.getName())));
        }
        return List.copyOf(out);
    }

    private static int distinctSources(List<PublicItem> reports, Instant from, Instant to) {
        return (int) reports.stream()
                .filter(report -> !reportTime(report).isBefore(from)
                        && !reportTime(report).isAfter(to))
                .map(PublicItem::getSourceId).filter(java.util.Objects::nonNull)
                .distinct().count();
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

    private static Instant reportTime(PublicItem item) {
        if (item.getTimelineAt() != null) {
            return item.getTimelineAt();
        }
        if (item.getPublishedAt() != null) {
            return item.getPublishedAt();
        }
        return item.getDiscoveredAt() == null ? Instant.EPOCH : item.getDiscoveredAt();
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
