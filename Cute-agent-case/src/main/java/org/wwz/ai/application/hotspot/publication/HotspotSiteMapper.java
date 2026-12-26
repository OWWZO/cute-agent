package org.wwz.ai.application.hotspot.publication;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.FeedItemSummary;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.GroupInfo;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.GroupReport;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.HotCover;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.HotEntryView;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.HotParticipant;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.HotResponse;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.HotStripEntry;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.SameEvent;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.SourceRef;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.StoryRef;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.TopicLink;
import org.wwz.ai.application.hotspot.support.HotspotTime;
import org.wwz.ai.application.hotspot.support.HotspotPublicText;
import org.wwz.ai.domain.hotspot.model.Story;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.HotRankingEvidence;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.HotRankingRecord;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.StoryHeatRow;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.StoryLookup;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.StoryParticipantFace;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 站点响应映射：保持卡片、分组和热点榜使用同一份公开投影。
 */
public final class HotspotSiteMapper {

    private HotspotSiteMapper() {
    }

    public static FeedItemSummary feedItem(PublicItem p, HotspotProperties properties,
                                           Instant now, String quotedTranslation) {
        return feedItem(p, properties, now, quotedTranslation, null, null, null);
    }

    public static FeedItemSummary feedItem(PublicItem p, HotspotProperties properties,
                                           Instant now, String quotedTranslation,
                                           SameEvent sameEvent) {
        return feedItem(p, properties, now, quotedTranslation, sameEvent, null, null);
    }

    public static FeedItemSummary feedItem(PublicItem p, HotspotProperties properties,
                                           Instant now, String quotedTranslation,
                                           SameEvent sameEvent, GroupInfo group,
                                           List<GroupReport> developments) {
        return feedItem(p, properties, now, quotedTranslation, sameEvent, group, developments,
                Map.of());
    }

    public static FeedItemSummary feedItem(PublicItem p, HotspotProperties properties,
                                           Instant now, String quotedTranslation,
                                           SameEvent sameEvent, GroupInfo group,
                                           List<GroupReport> developments,
                                           Map<String, String> english) {
        Map<String, Object> xView = HotspotPublicViews.showsPost(p)
                ? HotspotPublicViews.xView(p, null, quotedTranslation, properties, now, true, true)
                : null;
        String summary = p.getSummary();
        if ((summary == null || summary.isBlank()) && xView != null) {
            summary = text(xView.get("text"));
        }
        Map<String, Object> x = compactX(xView);
        return new FeedItemSummary(
                p.getArticleId(),
                translate(english, p.getTitle()),
                translate(english, summary),
                sameEvent == null && selected(p) ? translate(english, p.getReason()) : null,
                source(p),
                HotspotTime.format(p.getPublishedAt()),
                HotspotTime.format(p.getTimelineAt()),
                p.getCategory(),
                HotspotTopicCatalog.displayTags(p.getTags()),
                score(p),
                selected(p),
                p.getChannel() == null ? "news" : p.getChannel(),
                x,
                sameEvent,
                group,
                developments);
    }

    public static GroupReport groupReport(PublicItem p) {
        return groupReport(p, Map.of());
    }

    public static GroupReport groupReport(PublicItem p, Map<String, String> english) {
        return new GroupReport(
                p.getArticleId(),
                translate(english, p.getTitle()),
                source(p),
                HotspotTime.format(p.getTimelineAt()),
                p.getUrl());
    }

    public static String translate(Map<String, String> english, String text) {
        if (text == null || english == null || english.isEmpty()) {
            return text;
        }
        return english.getOrDefault(text, text);
    }

    public static SourceRef source(PublicItem p) {
        return new SourceRef(p.getSourceId(), HotspotPublicText.publicSourceName(p.getSourceName()));
    }

    public static boolean selected(PublicItem p) {
        return p.isSelected();
    }

    public static boolean seated(PublicItem p) {
        return p.isSelected() && p.isSeat();
    }

    public static Integer score(PublicItem p) {
        return p.getScore() == null ? null : Math.round(p.getScore().floatValue());
    }

    public static StoryRef storyRef(PublicItem p) {
        if (p.getStoryPublicId() == null) {
            return null;
        }
        return new StoryRef(p.getStoryPublicId(), p.getStoryTitle(), p.isStoryIndexable());
    }

    public static GroupInfo groupInfo(PublicItem lead, List<PublicItem> reports,
                                      List<String> alsoFactIds) {
        return groupInfo(lead, reports, alsoFactIds, false);
    }

    public static GroupInfo groupInfo(PublicItem lead, List<PublicItem> reports,
                                      List<String> alsoFactIds, boolean listedEvidence) {
        if (lead.getFactPublicId() == null && lead.getFactId() == null) {
            return null;
        }
        Set<String> sourceIds = new LinkedHashSet<>();
        Set<String> memberIds = new LinkedHashSet<>();
        for (PublicItem report : reports) {
            if (report.getSourceId() != null) {
                sourceIds.add(report.getSourceId());
            }
            memberIds.add(report.getArticleId());
        }
        if (memberIds.isEmpty()) {
            memberIds.add(lead.getArticleId());
            if (lead.getSourceId() != null) {
                sourceIds.add(lead.getSourceId());
            }
        }
        return new GroupInfo(
                lead.getFactPublicId(),
                alsoFactIds == null ? List.of() : List.copyOf(alsoFactIds),
                (int) reports.stream()
                        .map(PublicItem::getSourceId)
                        .filter(id -> id != null && !id.equals(lead.getSourceId()))
                        .distinct().count(),
                listedEvidence ? reports.size()
                        : (int) reports.stream().map(PublicItem::getArticleId).distinct().count(),
                memberIds.stream().sorted().toList());
    }

    public static List<TopicLink> topics(HotspotTopicCatalog catalog, PublicItem p) {
        if (catalog == null) {
            return List.of();
        }
        List<TopicLink> out = new ArrayList<>();
        for (HotspotTopicCatalog.Topic topic : catalog.match(
                p.getTitle(), p.getOriginalTitle(), p.getTags())) {
            out.add(new TopicLink(topic.getSlug(), topic.getName()));
        }
        return List.copyOf(out);
    }

    public static Map<String, String> tagTopics(HotspotTopicCatalog catalog, List<PublicItem> items) {
        if (catalog == null) {
            return Map.of();
        }
        Set<String> tags = new LinkedHashSet<>();
        for (PublicItem item : items) {
            if (item.getTags() != null) {
                tags.addAll(item.getTags());
            }
        }
        return catalog.tagTopics(List.copyOf(tags));
    }

    public static HotResponse hotResponse(HotRankingRecord ranking, HotspotProperties properties,
                                          Instant now,
                                          HotspotPublicQueryRepository repository) {
        if (ranking == null) {
            return new HotResponse(null, 48, List.of());
        }
        List<?> rawEntries = array(ranking.entries());
        Map<String, Long> storyIds = new LinkedHashMap<>();
        for (Object raw : rawEntries) {
            if (raw instanceof JSONObject entry) {
                String storyPublicId = entry.getString("storyPublicId");
                if (storyPublicId != null && !storyPublicId.isBlank()) {
                    storyIds.put(storyPublicId, resolveStoryId(repository,
                            storyPublicId, entry.getLongValue("storyId")));
                }
            }
        }
        Map<Long, Map<String, StoryParticipantFace>> facesByStory = participantFaces(
                repository, storyIds.values().stream().filter(id -> id > 0).distinct().toList());
        List<HotEntryView> entries = new ArrayList<>();
        int fallbackLookups = 0;
        for (Object raw : rawEntries) {
            if (!(raw instanceof JSONObject entry)) {
                continue;
            }
            String storyPublicId = entry.getString("storyPublicId");
            if (storyPublicId == null || storyPublicId.isBlank()) {
                continue;
            }
            long storyId = storyIds.getOrDefault(storyPublicId, 0L);
            List<PublicItem> reports = List.of();
            if (repository != null && storyId > 0) {
                reports = repository.listStoryReports(storyId);
            }
            List<HotParticipant> participants = participants(entry.get("participants"),
                    properties, now, facesByStory.getOrDefault(storyId, Map.of()));
            List<String> sourceNames = strings(entry.get("sourceNames")).stream()
                    .map(HotspotPublicText::publicSourceName).distinct().toList();
            String summary = null;
            String latest = null;
            List<Double> spark = doubles(entry.get("spark"));
            HotCover cover = null;
            if (repository != null && storyId > 0) {
                Story story = repository.findStory(storyId).orElse(null);
                HotspotStoryReads.StoryText text = story == null ? null
                        : HotspotStoryReads.resolveText(repository, story, reports, now);
                if (text != null) {
                    summary = text.digest() != null ? text.digest() : text.summary();
                    latest = text.latest() == null ? null : text.latest().getTitle();
                }
                if (summary == null && fallbackLookups < 10) {
                    String representativeId = entry.getString("representativeItemId");
                    if (representativeId != null) {
                        fallbackLookups++;
                        for (PublicItem row : repository.findItemsByIds(
                                List.of(representativeId))) {
                            if ("public".equals(row.getVisibility())
                                    && row.getSummary() != null) {
                                summary = row.getSummary();
                                break;
                            }
                        }
                    }
                }
                cover = coverFromReports(reports,
                        entry.getString("representativeItemId"), properties, now);
                spark = sparkline(storyId, ranking.computedAt(), repository);
            }
            summary = cardText(summary, 480);
            entries.add(new HotEntryView(
                    entries.size() + 1,
                    new StoryRef(storyPublicId, entry.getString("title"), null),
                    entry.getDoubleValue("heat"),
                    entry.getString("trend") == null ? "unknown" : entry.getString("trend"),
                    entry.get("trendPct") == null ? null : entry.getDouble("trendPct"),
                    strings(entry.get("badges")),
                    entry.getIntValue("participantCount"),
                    entry.getIntValue("sourceCount"),
                    sourceNames,
                    participants,
                    spark,
                    summary,
                    latest,
                    cover));
        }
        return new HotResponse(HotspotTime.format(ranking.computedAt()), 48, entries);
    }

    public static List<HotStripEntry> hotStrip(HotRankingRecord ranking,
                                               HotspotProperties properties, Instant now) {
        return hotStrip(ranking, properties, now, null);
    }

    public static List<HotStripEntry> hotStrip(HotRankingRecord ranking,
                                               HotspotProperties properties, Instant now,
                                               HotspotPublicQueryRepository repository) {
        if (ranking == null || array(ranking.entries()).size() < 3) {
            return List.of();
        }
        List<?> rawEntries = array(ranking.entries());
        Map<String, Long> storyIds = new LinkedHashMap<>();
        for (Object raw : rawEntries) {
            if (raw instanceof JSONObject entry) {
                String storyPublicId = entry.getString("storyPublicId");
                if (storyPublicId != null && !storyPublicId.isBlank()) {
                    storyIds.put(storyPublicId, resolveStoryId(repository,
                            storyPublicId, entry.getLongValue("storyId")));
                }
            }
        }
        Map<Long, Map<String, StoryParticipantFace>> facesByStory = participantFaces(
                repository, storyIds.values().stream().filter(id -> id > 0).distinct().toList());
        List<HotStripEntry> out = new ArrayList<>();
        for (Object raw : rawEntries) {
            if (out.size() >= 5) {
                break;
            }
            if (!(raw instanceof JSONObject entry)) {
                continue;
            }
            String storyPublicId = entry.getString("storyPublicId");
            long storyId = storyPublicId == null ? 0L
                    : storyIds.getOrDefault(storyPublicId, 0L);
            out.add(new HotStripEntry(
                    out.size() + 1,
                    entry.getString("title"),
                    entry.getDoubleValue("heat"),
                    entry.getString("trend") == null ? "unknown" : entry.getString("trend"),
                    storyPublicId,
                    entry.getString("representativeItemId"),
                    participants(entry.get("participants"), properties, now,
                            facesByStory.getOrDefault(storyId, Map.of())),
                    entry.getIntValue("participantCount")));
        }
        return out;
    }

    public static HotRankingRecord currentRanking(HotRankingRecord ranking,
                                                  List<HotRankingEvidence> evidence) {
        if (ranking == null) {
            return null;
        }
        Map<String, HotRankingEvidence> byStoryItem = new LinkedHashMap<>();
        for (HotRankingEvidence item : evidence) {
            if (item.storyPublicId() != null) {
                byStoryItem.putIfAbsent(item.storyPublicId() + ":" + item.articleId(), item);
            }
        }
        JSONArray visible = new JSONArray();
        for (Object raw : array(ranking.entries())) {
            if (!(raw instanceof JSONObject entry)) {
                continue;
            }
            String storyPublicId = entry.getString("storyPublicId");
            String representativeId = entry.getString("representativeItemId");
            HotRankingEvidence current = storyPublicId == null || representativeId == null
                    ? null : byStoryItem.get(storyPublicId + ":" + representativeId);
            if (current == null) {
                continue;
            }
            JSONObject merged = new JSONObject(new LinkedHashMap<>(entry));
            if (current.storyTitle() != null) {
                merged.put("title", current.storyTitle());
            }
            if (current.latestAt() != null) {
                merged.put("latestAt", HotspotTime.format(current.latestAt()));
            }
            merged.put("representativeUrl", current.url());
            merged.put("representativeSource", current.sourceName());
            visible.add(merged);
        }
        return new HotRankingRecord(ranking.id(), ranking.computedAt(), ranking.ruleVersion(),
                visible, ranking.evidence());
    }

    public static List<?> rankingEntries(HotRankingRecord ranking) {
        return ranking == null ? List.of() : array(ranking.entries());
    }

    private static HotCover coverFromReports(List<PublicItem> reports, String representativeId,
                                             HotspotProperties properties, Instant now) {
        List<PublicItem> candidates = new ArrayList<>();
        for (PublicItem report : reports) {
            if (listed(report, now) && !"summary".equals(report.getBodyMode())
                    && HotspotMediaUrls.usableImage(report) != null) {
                candidates.add(report);
            }
        }
        candidates.sort(Comparator
                .comparing((PublicItem row) -> !Objects.equals(representativeId,
                        row.getArticleId()))
                .thenComparing(row -> !row.isFirstParty())
                .thenComparing(row -> !row.isSelected())
                .thenComparing(row -> row.getScore() == null
                        ? BigDecimal.ZERO : row.getScore(), Comparator.reverseOrder())
                .thenComparing(PublicItem::getArticleId,
                        Comparator.nullsLast(Comparator.naturalOrder())));
        for (PublicItem candidate : candidates) {
            HotspotMediaUrls.Image image = HotspotMediaUrls.usableImage(candidate);
            String url = HotspotMediaUrls.proxied(image.url(), "full", properties, now);
            if (url == null) {
                continue;
            }
            return new HotCover(url,
                    HotspotMediaUrls.srcSet(image.url(), "hero", properties, now),
                    image.width(), image.height());
        }
        return null;
    }

    private static List<Double> sparkline(long storyId, Instant computedAt,
                                          HotspotPublicQueryRepository repository) {
        if (computedAt == null) {
            return List.of();
        }
        Instant end = Instant.ofEpochMilli(
                (computedAt.toEpochMilli() / 3_600_000L) * 3_600_000L);
        Instant start = end.minus(Duration.ofHours(24));
        List<StoryHeatRow> rows = repository.listStoryHeatHours(storyId,
                start.minusSeconds(1), end);
        List<Double> out = new ArrayList<>(Collections.nCopies(25, null));
        for (StoryHeatRow row : rows) {
            if (row.hour() == null) {
                continue;
            }
            long slot = (row.hour().toEpochMilli() - start.toEpochMilli()) / 3_600_000L;
            if (slot >= 0 && slot <= 24) {
                out.set((int) slot, row.heat());
            }
        }
        return out;
    }

    private static List<HotParticipant> participants(Object value,
                                                     HotspotProperties properties, Instant now,
                                                     Map<String, StoryParticipantFace> faces) {
        List<Person> people = new ArrayList<>();
        int index = 0;
        for (Object raw : array(value)) {
            if (!(raw instanceof JSONObject row)) {
                continue;
            }
            String sourceId = row.getString("sourceId");
            StoryParticipantFace live = sourceId == null ? null : faces.get(sourceId);
            String name = live != null && live.name() != null
                    ? live.name() : row.getString("name");
            String icon = live == null ? null : live.icon();
            people.add(new Person(sourceId, index++, name, icon,
                    row.getString("kind") == null ? "editorial" : row.getString("kind"),
                    row.getString("tier")));
        }
        people.sort(Comparator
                .comparing((Person person) -> !"editorial".equals(person.kind()))
                .thenComparingInt(person -> tierRank(person.tier()))
                .thenComparing(person -> person.icon() == null)
                .thenComparingInt(Person::index));
        Map<String, Person> named = new LinkedHashMap<>();
        for (Person person : people) {
            String name = HotspotPublicText.publicSourceName(person.name());
            named.putIfAbsent(name, person);
        }
        List<HotParticipant> out = new ArrayList<>();
        int position = 0;
        for (Map.Entry<String, Person> entry : named.entrySet()) {
            Person person = entry.getValue();
            String icon = null;
            String iconSrcSet = null;
            if ("editorial".equals(person.kind()) && position < 6
                    && person.icon() != null) {
                icon = HotspotMediaUrls.proxied(person.icon(), "avatar", properties, now);
                iconSrcSet = HotspotMediaUrls.srcSet(person.icon(), "avatar",
                        properties, now);
            }
            out.add(new HotParticipant(
                    person.sourceId(), entry.getKey(), person.kind(), icon, iconSrcSet));
            position++;
        }
        return List.copyOf(out);
    }

    private static long resolveStoryId(HotspotPublicQueryRepository repository,
                                       String storyPublicId, long storedId) {
        if (repository == null) {
            return storedId;
        }
        if (storedId > 0) {
            return storedId;
        }
        StoryLookup lookup = repository.resolveStory(storyPublicId)
                .orElse(new StoryLookup(StoryLookup.Kind.NOT_FOUND, null, null, null));
        return lookup.getStoryId() == null ? 0L : lookup.getStoryId();
    }

    private static Map<Long, Map<String, StoryParticipantFace>> participantFaces(
            HotspotPublicQueryRepository repository, List<Long> storyIds) {
        if (repository == null || storyIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Map<String, StoryParticipantFace>> out = new LinkedHashMap<>();
        for (StoryParticipantFace face : repository.listStoryParticipantFaces(storyIds)) {
            out.computeIfAbsent(face.storyId(), ignored -> new LinkedHashMap<>())
                    .put(face.sourceId(), face);
        }
        return out;
    }

    private static int tierRank(String tier) {
        if ("T1".equalsIgnoreCase(tier)) {
            return 0;
        }
        if ("T1_5".equalsIgnoreCase(tier)) {
            return 1;
        }
        if ("T2".equalsIgnoreCase(tier)) {
            return 2;
        }
        return 3;
    }

    private static List<?> array(Object value) {
        if (value instanceof JSONArray array) {
            return array;
        }
        if (value instanceof List<?> list) {
            return list;
        }
        if (value instanceof Map<?, ?> map) {
            return new ArrayList<>(map.values());
        }
        return List.of();
    }


    private static List<String> strings(Object value) {
        List<String> out = new ArrayList<>();
        for (Object raw : array(value)) {
            if (raw != null) {
                out.add(String.valueOf(raw));
            }
        }
        return List.copyOf(out);
    }

    private static List<Double> doubles(Object value) {
        List<Double> out = new ArrayList<>();
        for (Object raw : array(value)) {
            if (raw instanceof Number number) {
                out.add(number.doubleValue());
            } else {
                out.add(null);
            }
        }
        return out;
    }

    private static boolean listed(PublicItem row, Instant now) {
        return "public".equals(row.getVisibility()) && row.isEligible()
                && (!row.isSelected() || (row.getVisibleAfter() != null
                && !row.getVisibleAfter().isAfter(now)));
    }

    private static Instant reportTime(PublicItem item) {
        return item.getPublishedAt() != null ? item.getPublishedAt() : item.getDiscoveredAt();
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first;
        }
        return second != null && !second.isBlank() ? second : null;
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

    public static Map<String, Object> emptyModules() {
        return new LinkedHashMap<>();
    }

    private static Map<String, Object> compactX(Map<String, Object> view) {
        if (view == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("authorName", view.get("authorName"));
        out.put("handle", view.get("handle"));
        out.put("avatarUrl", view.get("avatarUrl"));
        if (view.get("avatarSrcSet") != null) {
            out.put("avatarSrcSet", view.get("avatarSrcSet"));
        }
        out.put("media", view.get("media"));
        out.put("article", view.get("article"));
        Object rawQuoted = view.get("quoted");
        if (rawQuoted instanceof Map<?, ?> quoted) {
            Map<String, Object> q = new LinkedHashMap<>();
            q.put("authorName", quoted.get("authorName"));
            q.put("handle", quoted.get("handle"));
            q.put("text", quoted.get("text"));
            q.put("translation", quoted.get("translation"));
            out.put("quoted", q);
        } else {
            out.put("quoted", null);
        }
        return out;
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private record Person(String sourceId, int index, String name, String icon,
                          String kind, String tier) {
    }
}
