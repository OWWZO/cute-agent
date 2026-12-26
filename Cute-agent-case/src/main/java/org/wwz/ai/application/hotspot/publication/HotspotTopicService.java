package org.wwz.ai.application.hotspot.publication;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Service;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.Brand;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.FeedItemSummary;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.HotSuggestion;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.LatestTopicItem;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.SearchSuggestions;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.TopicGroup;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.TopicPage;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.TopicPageRow;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.TopicSuggestion;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.TopicSummary;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.TopicsResponse;
import org.wwz.ai.application.hotspot.support.HotspotTime;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.HotRankingRecord;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.ItemQuery;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog.Group;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog.Topic;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 站点主题目录与主题页：按 topics.json 与公开投影的标题/标签映射生成。
 */
@Service
public class HotspotTopicService {

    private static final int TOPIC_PAGE_SIZE = 20;
    private static final int SCAN_LIMIT = 1000;

    private final HotspotPublicQueryRepository repository;
    private final HotspotTopicCatalog catalog;
    private final HotspotProperties properties;

    public HotspotTopicService(HotspotPublicQueryRepository repository,
                               HotspotTopicCatalog catalog,
                               HotspotProperties properties) {
        this.repository = repository;
        this.catalog = catalog == null ? HotspotTopicCatalog.empty() : catalog;
        this.properties = properties;
    }

    public TopicsResponse topics() {
        Instant now = Instant.now();
        List<PublicItem> rows = repository.listPublicItems(ItemQuery.builder()
                .sitePool(true).mode("selected").now(now).limit(SCAN_LIMIT).build());
        List<TopicGroup> groups = new ArrayList<>();
        for (Group group : catalog.getGroups()) {
            groups.add(new TopicGroup(group.getKey(), group.getName(), group.getBlurb()));
        }
        List<TopicSummary> summaries = new ArrayList<>();
        Instant recentCutoff = now.minus(Duration.ofDays(30));
        for (Topic topic : catalog.getTopics()) {
            List<PublicItem> matched = matched(rows, topic);
            int recent = (int) matched.stream()
                    .filter(item -> item.getTimelineAt() != null
                            && !item.getTimelineAt().isBefore(recentCutoff))
                    .count();
            PublicItem newest = matched.stream()
                    .max(Comparator.comparing(HotspotTopicService::timelineValue))
                    .orElse(null);
            LatestTopicItem latest = newest == null ? null
                    : new LatestTopicItem(newest.getArticleId(), newest.getTitle(),
                    HotspotTime.format(newest.getTimelineAt()));
            summaries.add(new TopicSummary(
                    topic.getSlug(), topic.getName(), topic.getGroup(),
                    topic.getDefinition(), brand(topic), matched.size(), recent,
                    matched.size() >= 5, latest, null, null));
        }
        summaries.sort(Comparator.comparingInt(TopicSummary::total).reversed()
                .thenComparing(TopicSummary::slug));
        return new TopicsResponse(List.copyOf(groups), List.copyOf(summaries));
    }

    public TopicPage topicPage(String slug, int page) {
        Topic topic = catalog.find(slug).orElseThrow(() ->
                new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                        "topic page not found"));
        if (page < 1) {
            throw new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                    "topic page not found");
        }
        Instant now = Instant.now();
        List<PublicItem> poolRows = repository.listPublicItems(ItemQuery.builder()
                .sitePool(true).mode("all").now(now).limit(SCAN_LIMIT).build());
        List<PublicItem> topicRows = matched(poolRows, topic);
        List<PublicItem> selected = topicRows.stream()
                .filter(HotspotSiteMapper::selected).toList();
        List<PublicItem> listed = selected.isEmpty() ? topicRows : selected;
        int pageCount = Math.max(1, (int) Math.ceil(listed.size() / (double) TOPIC_PAGE_SIZE));
        if (page > pageCount) {
            throw new HotspotPublicException(HotspotPublicException.Code.REDIRECT,
                    "topic page not found", null,
                    "/api/hotspot/site/topics/" + slug + "?page=" + pageCount);
        }
        int from = (page - 1) * TOPIC_PAGE_SIZE;
        int to = Math.min(listed.size(), from + TOPIC_PAGE_SIZE);
        List<PublicItem> pageRows = from >= listed.size() ? List.of() : listed.subList(from, to);
        List<FeedItemSummary> items = pageRows.stream()
                .map(item -> HotspotSiteMapper.feedItem(item, properties, now, null)).toList();
        List<TopicPageRow> rows = pageRows.stream()
                .map(item -> new TopicPageRow(HotspotTime.format(item.getTimelineAt()),
                        null, List.of()))
                .toList();
        String groupName = catalog.group(topic.getGroup())
                .map(Group::getName).orElse(topic.getGroup());
        PublicItem newest = listed.stream()
                .max(Comparator.comparing(HotspotTopicService::timelineValue))
                .orElse(null);
        LatestTopicItem latest = newest == null ? null
                : new LatestTopicItem(newest.getArticleId(), newest.getTitle(),
                HotspotTime.format(newest.getTimelineAt()));
        Instant recentCutoff = now.minus(Duration.ofDays(30));
        int recent = (int) listed.stream()
                .filter(item -> item.getTimelineAt() != null
                        && !item.getTimelineAt().isBefore(recentCutoff))
                .count();
        TopicSummary summary = new TopicSummary(
                topic.getSlug(), topic.getName(), topic.getGroup(), topic.getDefinition(),
                brand(topic), listed.size(), recent, listed.size() >= 5, latest,
                groupName, topicRows.size());
        Map<String, String> tagTopics = HotspotSiteMapper.tagTopics(catalog, pageRows);
        Map<String, Object> modules = new LinkedHashMap<>();
        modules.put("grid", Map.of("pageSize", TOPIC_PAGE_SIZE));
        return new TopicPage(summary, modules, items, rows, tagTopics,
                page, pageCount, TOPIC_PAGE_SIZE);
    }

    public SearchSuggestions suggestions() {
        List<TopicSuggestion> topics = catalog.getTopics().stream()
                .map(topic -> new TopicSuggestion(topic.getSlug(), topic.getName(),
                        topic.getGroup()))
                .toList();
        List<HotSuggestion> hot = new ArrayList<>();
        HotRankingRecord ranking = HotspotPublicRanking.current(repository, Instant.now());
        if (ranking != null) {
            for (Object raw : array(ranking.entries())) {
                if (!(raw instanceof JSONObject entry) || hot.size() >= 10) {
                    continue;
                }
                String storyPublicId = entry.getString("storyPublicId");
                String target = storyPublicId != null
                        ? "/hotspot/story/" + storyPublicId
                        : "/hotspot/items/" + entry.getString("representativeItemId");
                hot.add(new HotSuggestion(hot.size() + 1, entry.getString("title"), target));
            }
        }
        return new SearchSuggestions(topics, List.copyOf(hot));
    }

    private List<PublicItem> matched(List<PublicItem> rows, Topic topic) {
        List<PublicItem> out = new ArrayList<>();
        for (PublicItem row : rows) {
            if (catalog.match(row.getTitle(), row.getOriginalTitle(), row.getTags()).contains(topic)) {
                out.add(row);
            }
        }
        out.sort(Comparator.comparing(HotspotTopicService::timelineValue).reversed());
        return out;
    }

    private static Instant timelineValue(PublicItem item) {
        if (item.getTimelineAt() != null) {
            return item.getTimelineAt();
        }
        if (item.getPublishedAt() != null) {
            return item.getPublishedAt();
        }
        return item.getDiscoveredAt() == null ? Instant.EPOCH : item.getDiscoveredAt();
    }

    private static Brand brand(Topic topic) {
        if (topic.getEntityId() == null) {
            return null;
        }
        String name = topic.getName() == null ? topic.getSlug() : topic.getName();
        String monogram = name.isEmpty() ? "A" : name.substring(0, 1).toUpperCase();
        return new Brand(null, monogram, false, false);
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
