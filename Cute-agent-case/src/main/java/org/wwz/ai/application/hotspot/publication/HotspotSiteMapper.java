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
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.SourceRef;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.StoryRef;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.TopicLink;
import org.wwz.ai.application.hotspot.support.HotspotTime;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.HotRankingRecord;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 站点响应映射：保持卡片、分组和热点榜使用同一份公开投影。
 */
public final class HotspotSiteMapper {

    private HotspotSiteMapper() {
    }

    public static FeedItemSummary feedItem(PublicItem p) {
        return new FeedItemSummary(
                p.getArticleId(),
                p.getTitle(),
                p.getSummary(),
                selected(p) ? p.getReason() : null,
                source(p),
                HotspotTime.format(p.getPublishedAt()),
                HotspotTime.format(p.getTimelineAt()),
                p.getCategory(),
                HotspotTopicCatalog.displayTags(p.getTags()),
                score(p),
                selected(p),
                p.getChannel() == null ? "news" : p.getChannel(),
                null,
                null);
    }

    public static GroupReport groupReport(PublicItem p) {
        return new GroupReport(
                p.getArticleId(),
                p.getTitle(),
                source(p),
                HotspotTime.format(p.getTimelineAt()),
                p.getUrl());
    }

    public static SourceRef source(PublicItem p) {
        return new SourceRef(p.getSourceId(), p.getSourceName());
    }

    public static boolean selected(PublicItem p) {
        return p.isSelected() && p.isSeat();
    }

    public static Integer score(PublicItem p) {
        return p.getScore() == null ? null : Math.round(p.getScore().floatValue());
    }

    public static StoryRef storyRef(PublicItem p) {
        if (p.getStoryPublicId() == null) {
            return null;
        }
        return new StoryRef(p.getStoryPublicId(), p.getStoryTitle(), null);
    }

    public static GroupInfo groupInfo(PublicItem lead, List<PublicItem> reports,
                                      List<String> alsoFactIds) {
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
                Math.max(0, sourceIds.size() - 1),
                memberIds.size(),
                List.copyOf(memberIds));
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

    public static HotResponse hotResponse(HotRankingRecord ranking) {
        if (ranking == null) {
            return new HotResponse(null, 48, List.of());
        }
        List<HotEntryView> entries = new ArrayList<>();
        for (Object raw : array(ranking.entries())) {
            if (!(raw instanceof JSONObject entry)) {
                continue;
            }
            String storyPublicId = entry.getString("storyPublicId");
            if (storyPublicId == null || storyPublicId.isBlank()) {
                continue;
            }
            List<HotParticipant> participants = participants(entry.get("participants"));
            List<String> sourceNames = strings(entry.get("sourceNames"));
            String coverUrl = entry.getString("cover");
            HotCover cover = coverUrl == null || coverUrl.isBlank()
                    ? null : new HotCover(coverUrl, null, null);
            entries.add(new HotEntryView(
                    entries.size() + 1,
                    new StoryRef(storyPublicId, entry.getString("title"), null),
                    (int) Math.round(entry.getDoubleValue("heat")),
                    entry.getString("trend") == null ? "unknown" : entry.getString("trend"),
                    entry.get("trendPct") == null ? null : entry.getDouble("trendPct"),
                    strings(entry.get("badges")),
                    entry.getIntValue("participantCount"),
                    entry.getIntValue("sourceCount"),
                    sourceNames,
                    participants,
                    ints(entry.get("spark")),
                    entry.getString("summary"),
                    entry.getString("latestAt"),
                    cover));
        }
        return new HotResponse(HotspotTime.format(ranking.computedAt()), 48, entries);
    }

    public static List<HotStripEntry> hotStrip(HotRankingRecord ranking) {
        if (ranking == null) {
            return List.of();
        }
        List<HotStripEntry> out = new ArrayList<>();
        for (Object raw : array(ranking.entries())) {
            if (!(raw instanceof JSONObject entry)) {
                continue;
            }
            out.add(new HotStripEntry(
                    out.size() + 1,
                    entry.getString("title"),
                    (int) Math.round(entry.getDoubleValue("heat")),
                    entry.getString("trend") == null ? "unknown" : entry.getString("trend"),
                    entry.getString("storyPublicId"),
                    entry.getString("representativeItemId"),
                    participants(entry.get("participants")),
                    entry.getIntValue("participantCount")));
        }
        return out;
    }

    private static List<HotParticipant> participants(Object value) {
        List<HotParticipant> out = new ArrayList<>();
        for (Object raw : array(value)) {
            if (!(raw instanceof JSONObject row)) {
                continue;
            }
            out.add(new HotParticipant(
                    row.getString("sourceId"),
                    row.getString("name"),
                    row.getString("kind") == null ? "editorial" : row.getString("kind"),
                    row.getString("iconUrl")));
        }
        return List.copyOf(out);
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

    private static List<Integer> ints(Object value) {
        List<Integer> out = new ArrayList<>();
        for (Object raw : array(value)) {
            if (raw instanceof Number number) {
                out.add(number.intValue());
            } else {
                out.add(null);
            }
        }
        return out;
    }

    public static Map<String, Object> emptyModules() {
        return new LinkedHashMap<>();
    }
}
