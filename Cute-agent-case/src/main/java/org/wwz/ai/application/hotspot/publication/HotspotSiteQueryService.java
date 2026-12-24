package org.wwz.ai.application.hotspot.publication;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Service;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ChangelogRelease;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ChangelogResponse;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.DailyRef;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.DayStats;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.FeedItemSummary;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.GroupReport;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.GroupReportsResponse;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ItemAvailability;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ItemBody;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ItemLinks;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.LatestSelected;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.MentionTarget;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.OutlineEntry;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.PoolFilters;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.PoolResponse;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.SampleSource;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.SiteContactResponse;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.SiteItemDetail;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.SiteMetaResponse;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.SiteStatsResponse;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.StoryFollowup;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.StoryFollowupsResponse;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.StoryRef;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.TimelineCard;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.TimelineFilters;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.TimelineResponse;
import org.wwz.ai.application.hotspot.support.HotspotTime;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.model.Report;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.HotRankingRecord;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.ItemQuery;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.SourceSummary;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.StoryLinkRecord;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.StoryLookup;
import org.wwz.ai.domain.hotspot.site.HotspotSiteContent;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.ReportKind;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 公开站点读取编排：只查公开投影与预计算表，不调用模型、不触发归组或报告生成。
 */
@Service
public class HotspotSiteQueryService {

    private static final Pattern ARTICLE_ID = Pattern.compile("[a-zA-Z0-9_-]{1,80}");
    private static final Pattern FACT_ID = Pattern.compile("[A-Za-z0-9_-]{1,80}");
    private static final Pattern HEADING = Pattern.compile(
            "<h([1-6])[^>]*>(.*?)</h\\1>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern TAG = Pattern.compile("<[^>]+>");
    private static final List<String> CHANNELS = List.of("all", "news", "x", "firstParty");

    private final HotspotPublicQueryRepository repository;
    private final HotspotSearchService searchService;
    private final HotspotProperties properties;
    private final HotspotIndustryPack industry;
    private final HotspotTopicCatalog catalog;
    private final HotspotSiteContent siteContent;

    public HotspotSiteQueryService(HotspotPublicQueryRepository repository,
                                   HotspotSearchService searchService,
                                   HotspotProperties properties,
                                   HotspotIndustryPack industry,
                                   HotspotTopicCatalog catalog,
                                   HotspotSiteContent siteContent) {
        this.repository = repository;
        this.searchService = searchService;
        this.properties = properties;
        this.industry = industry;
        this.catalog = catalog == null ? HotspotTopicCatalog.empty() : catalog;
        this.siteContent = siteContent;
    }

    public SiteMetaResponse meta() {
        return new SiteMetaResponse(siteContent == null ? "" : siteContent.getChangelogVersion());
    }

    public SiteContactResponse contact() {
        return new SiteContactResponse(null, null, null);
    }

    public ChangelogResponse changelog() {
        List<ChangelogRelease> releases = new ArrayList<>();
        if (siteContent != null && siteContent.getReleases() != null) {
            for (HotspotSiteContent.ChangelogRelease release : siteContent.getReleases()) {
                releases.add(new ChangelogRelease(release.getId(), release.getDate(),
                        release.getTime(), release.getKind(), release.getTitle(),
                        release.getBody() == null ? List.of() : release.getBody(),
                        release.isUrgent()));
            }
        }
        releases.sort(Comparator.comparing(ChangelogRelease::date, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(ChangelogRelease::time, Comparator.nullsLast(Comparator.reverseOrder())));
        return new ChangelogResponse(
                siteContent == null ? "" : siteContent.getChangelogVersion(), releases);
    }

    public SiteStatsResponse stats() {
        Instant now = Instant.now();
        ItemQuery pool = ItemQuery.builder().sitePool(true).mode("all").now(now).limit(1).build();
        ItemQuery selected = ItemQuery.builder().sitePool(true).mode("selected").now(now).limit(1).build();
        long items = repository.countPublicItems(pool);
        long selectedCount = repository.countPublicItems(selected);
        long dayCollected = repository.countTodayPublicItems(pool);
        long daySelected = repository.countTodayPublicItems(selected);
        List<SampleSource> samples = new ArrayList<>();
        for (SourceSummary source : repository.listEnabledSources(12)) {
            samples.add(new SampleSource(source.name(), source.kind(),
                    !"editorial".equalsIgnoreCase(source.participationMode())));
        }
        List<LatestSelected> latest = new ArrayList<>();
        List<PublicItem> latestRows = repository.listPublicItems(
                ItemQuery.builder().sitePool(true).mode("selected").now(now).limit(5).build());
        for (PublicItem row : latestRows) {
            latest.add(new LatestSelected(row.getArticleId(), row.getTitle(), row.getSourceName()));
        }
        return new SiteStatsResponse((int) repository.countEnabledSources(),
                repository.countEnabledSourcesByKind(), items, selectedCount,
                repository.countDailies(), new DayStats(dayCollected, daySelected),
                List.copyOf(samples), List.copyOf(latest));
    }

    public TimelineResponse timeline(String channel, String category, String tag,
                                     String cursor, int limit) {
        String normalizedChannel = normalizeChannel(channel);
        String normalizedCategory = normalizeCategory(category);
        String normalizedTag = normalizeTag(tag);
        int pageSize = Math.min(40, Math.max(1, limit));
        Instant now = Instant.now();
        String binding = HotspotCursorCodec.queryBinding("site-timeline", "all", "timeline",
                normalizedCategory, normalizedChannel + "|" + String.valueOf(normalizedTag));
        Instant afterSortAt = null;
        String afterId = null;
        if (cursor != null && !cursor.isBlank()) {
            JSONObject token = HotspotCursorCodec.decode(cursor);
            if (token == null || !"tl3".equals(token.getString("k"))
                    || !binding.equals(token.getString("b"))
                    || token.getLong("a") == null || token.getString("i") == null) {
                throw new HotspotPublicException(HotspotPublicException.Code.INVALID_CURSOR,
                        "cursor is malformed or does not belong to this query.");
            }
            afterSortAt = Instant.ofEpochMilli(token.getLongValue("a"));
            afterId = token.getString("i");
        }
        ItemQuery query = ItemQuery.builder()
                .sitePool(true).mode("selected").channel(normalizedChannel)
                .category(normalizedCategory).tag(normalizedTag).q(null).tab("time")
                .windowStart(null).now(now).afterSortAt(afterSortAt)
                .afterArticleId(afterId).offset(0).limit(pageSize + 1)
                .build();
        List<PublicItem> rows = repository.listPublicItems(query);
        boolean hasMore = rows.size() > pageSize;
        List<PublicItem> pageRows = hasMore ? rows.subList(0, pageSize) : rows;

        List<Long> factIds = pageRows.stream().map(PublicItem::getFactId)
                .filter(java.util.Objects::nonNull).distinct().toList();
        List<PublicItem> factReports = factIds.isEmpty() ? List.of()
                : repository.listFactReports(factIds, ItemQuery.builder()
                .sitePool(true).mode("all").now(now).limit(200).build());
        Map<Long, List<PublicItem>> reportsByFact = new LinkedHashMap<>();
        for (PublicItem report : factReports) {
            if (report.getFactId() != null) {
                reportsByFact.computeIfAbsent(report.getFactId(), key -> new ArrayList<>())
                        .add(report);
            }
        }

        Map<String, List<PublicItem>> grouped = new LinkedHashMap<>();
        for (PublicItem row : pageRows) {
            String key = row.getStoryId() == null ? "a" + row.getArticleId()
                    : "s" + row.getStoryId() + ":" + HotspotTime.format(row.getTimelineAt())
                    .substring(0, 10);
            grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(row);
        }

        List<TimelineCard> cards = new ArrayList<>();
        Map<String, Integer> dayCounts = new LinkedHashMap<>();
        for (Map.Entry<String, List<PublicItem>> group : grouped.entrySet()) {
            List<PublicItem> members = group.getValue();
            PublicItem lead = members.get(0);
            List<Long> groupFactIds = members.stream().map(PublicItem::getFactId)
                    .filter(java.util.Objects::nonNull).distinct().toList();
            Map<String, PublicItem> distinctReports = new LinkedHashMap<>();
            for (Long factId : groupFactIds) {
                for (PublicItem report : reportsByFact.getOrDefault(factId, List.of())) {
                    distinctReports.putIfAbsent(report.getArticleId(), report);
                }
            }
            if (distinctReports.isEmpty()) {
                for (PublicItem member : members) {
                    distinctReports.putIfAbsent(member.getArticleId(), member);
                }
            }
            List<String> alsoFactIds = members.stream()
                    .filter(member -> member.getFactPublicId() != null)
                    .filter(member -> !member.getFactPublicId().equals(lead.getFactPublicId()))
                    .map(PublicItem::getFactPublicId).distinct().toList();
            List<GroupReport> developments = new ArrayList<>();
            for (int i = 1; i < members.size(); i++) {
                developments.add(HotspotSiteMapper.groupReport(members.get(i)));
            }
            String anchorAt = anchorTime(lead);
            cards.add(new TimelineCard(
                    group.getKey(),
                    anchorAt,
                    HotspotSiteMapper.feedItem(lead),
                    HotspotSiteMapper.groupInfo(lead,
                            List.copyOf(distinctReports.values()), alsoFactIds),
                    List.copyOf(developments)));
            String day = anchorAt.length() >= 10 ? anchorAt.substring(0, 10) : "";
            if (!day.isEmpty()) {
                dayCounts.merge(day, 1, Integer::sum);
            }
        }

        String nextCursor = null;
        if (hasMore && !pageRows.isEmpty()) {
            PublicItem last = pageRows.get(pageRows.size() - 1);
            JSONObject token = new JSONObject(true);
            token.put("k", "tl3");
            token.put("a", last.getTimelineAt() == null ? 0L
                    : last.getTimelineAt().toEpochMilli());
            token.put("i", last.getArticleId());
            token.put("b", binding);
            nextCursor = HotspotCursorCodec.encode(token);
        }
        boolean unfiltered = "all".equals(normalizedChannel) && normalizedCategory == null
                && normalizedTag == null && (cursor == null || cursor.isBlank());
        List<HotspotSiteDtos.HotStripEntry> hot = unfiltered
                ? HotspotSiteMapper.hotStrip(repository.findLatestHotRanking().orElse(null))
                : null;
        return new TimelineResponse(
                new TimelineFilters(normalizedChannel, normalizedCategory, normalizedTag),
                cards, nextCursor, hot, dayCounts);
    }

    public PoolResponse pool(String channel, String category, String tag, String q,
                             String tab, int page) {
        String normalizedChannel = normalizeChannel(channel);
        String normalizedCategory = normalizeCategory(category);
        String normalizedTag = normalizeTag(tag);
        String search = q == null || q.isBlank() ? null : truncate(q.trim(), 200);
        String normalizedTab = search != null && "relevance".equals(tab) ? "relevance" : "time";
        int currentPage = Math.min(50, Math.max(1, page));
        int pageSize = 40;
        Instant now = Instant.now();
        ItemQuery query = ItemQuery.builder()
                .sitePool(true).mode("all").channel(normalizedChannel)
                .category(normalizedCategory).tag(normalizedTag).q(search).tab(normalizedTab)
                .now(now).offset((currentPage - 1) * pageSize).limit(pageSize)
                .build();
        List<PublicItem> rows;
        long total;
        if (search != null) {
            PoolSearch result = searchService.execute(() -> new PoolSearch(
                    repository.searchPublicItems(query), repository.countPublicItems(query)));
            rows = result.rows();
            total = result.total();
        } else {
            rows = repository.listPublicItems(query);
            total = repository.countPublicItems(query);
        }
        long todayCount = repository.countTodayPublicItems(query);
        int pageCount = Math.min(50, Math.max(1, (int) Math.ceil(total / (double) pageSize)));
        Instant freshness = repository.maxPublicUpdatedAt();
        List<FeedItemSummary> items = rows.stream().map(HotspotSiteMapper::feedItem).toList();
        Map<String, String> tagTopics = HotspotSiteMapper.tagTopics(catalog, rows);
        return new PoolResponse(
                new PoolFilters(normalizedChannel, normalizedCategory, normalizedTag,
                        search, normalizedTab),
                items, tagTopics, currentPage, pageCount, (int) total,
                (int) todayCount, HotspotTime.format(freshness == null ? now : freshness));
    }

    public SiteItemDetail itemDetail(String articleId, boolean original) {
        PublicItem item = requirePublicItem(articleId);
        Instant now = Instant.now();
        boolean summaryOnly = "summary-only".equals(item.getVisibility())
                || "summary-only".equals(item.getBodyMode());
        String html = item.getBodyHtml();
        String text = item.getBodyText();
        boolean hasBody = !summaryOnly && ((html != null && !html.isBlank())
                || (text != null && !text.isBlank()));
        String readingMode = hasBody ? "full" : "summary-only";
        String bodyValue = hasBody ? (html != null && !html.isBlank() ? html : text) : null;
        ItemBody body = original
                ? new ItemBody(null, bodyValue, hasBody ? "original" : null, hasBody)
                : new ItemBody(bodyValue, null,
                hasBody ? ("zh".equalsIgnoreCase(item.getLanguage()) ? "original" : "translation") : null,
                hasBody);
        int bodyChars = text == null ? 0 : text.length();
        boolean googleNoindex = item.isIndexable() && hasBody && bodyChars < 300;
        List<OutlineEntry> outline = hasBody && html != null
                ? outline(html) : List.of();

        List<StoryRef> relatedStories = new ArrayList<>();
        List<GroupReport> developments = new ArrayList<>();
        if (item.getStoryId() != null) {
            for (StoryLinkRecord link : repository.listStoryLinks(item.getStoryId())) {
                relatedStories.add(new StoryRef(link.otherPublicId(), link.otherTitle(), null));
            }
            for (PublicItem report : repository.listStoryReports(item.getStoryId())) {
                if (!report.getArticleId().equals(item.getArticleId())
                        && developments.size() < 5) {
                    developments.add(HotspotSiteMapper.groupReport(report));
                }
            }
        }
        HotspotSiteDtos.GroupInfo group = null;
        if (item.getFactId() != null) {
            List<PublicItem> factReports = repository.listFactReports(
                    List.of(item.getFactId()), ItemQuery.builder()
                            .sitePool(true).mode("all").now(now).limit(200).build());
            group = HotspotSiteMapper.groupInfo(item, factReports, List.of());
        }
        Map<String, String> tagTopics = catalog == null ? Map.of()
                : catalog.tagTopics(item.getTags() == null ? List.of() : item.getTags());
        List<HotspotSiteDtos.TopicLink> topics = HotspotSiteMapper.topics(catalog, item);
        DailyRef daily = findDaily(item.getArticleId());
        return new SiteItemDetail(
                item.getArticleId(), item.getTitle(), item.getOriginalTitle(), item.getSummary(),
                HotspotSiteMapper.selected(item) ? item.getReason() : null,
                HotspotSiteMapper.source(item),
                new ItemLinks(item.getUrl(),
                        properties.getSiteUrl() + "/hotspot/items/" + item.getArticleId()),
                HotspotTime.format(item.getPublishedAt()),
                item.getPublishedAt() == null ? null
                        : HotspotTime.format(item.getPublishedAt()).substring(0, 10),
                HotspotTime.format(item.getDiscoveredAt()),
                HotspotTime.format(item.getTimelineAt()),
                item.getCategory(),
                HotspotTopicCatalog.displayTags(item.getTags()),
                HotspotSiteMapper.score(item),
                HotspotSiteMapper.selected(item),
                item.getChannel() == null ? "news" : item.getChannel(),
                HotspotSiteMapper.storyRef(item),
                null, null,
                readingMode,
                item.getAuthor(),
                body,
                outline,
                List.copyOf(relatedStories),
                topics,
                tagTopics,
                daily,
                item.isIndexable(),
                googleNoindex,
                hasBody,
                group,
                List.copyOf(developments),
                null,
                false,
                original ? "original" : "zh",
                List.of());
    }

    public Optional<MarkdownExport> itemMarkdown(String articleId) {
        if (articleId == null || !ARTICLE_ID.matcher(articleId).matches()) {
            return Optional.empty();
        }
        PublicItem item = repository.findPublicItem(articleId).orElse(null);
        if (item == null || "summary-only".equals(item.getVisibility())
                || "summary-only".equals(item.getBodyMode())) {
            return Optional.empty();
        }
        String body = item.getBodyText();
        if (body == null || body.isBlank()) {
            body = plainText(item.getBodyHtml());
        }
        if (body == null || body.isBlank()) {
            return Optional.empty();
        }
        StringBuilder md = new StringBuilder();
        md.append("# ").append(nullToEmpty(item.getTitle())).append("\n\n");
        md.append("> 来源：").append(nullToEmpty(item.getSourceName()));
        if (item.getPublishedAt() != null) {
            md.append(" · ").append(HotspotTime.format(item.getPublishedAt()));
        }
        md.append("\n\n");
        if (item.getSummary() != null && !item.getSummary().isBlank()) {
            md.append(item.getSummary()).append("\n\n");
        }
        md.append(body.trim()).append("\n");
        String filename = safeFilename(item.getTitle() == null ? item.getArticleId() : item.getTitle());
        return Optional.of(new MarkdownExport(filename + ".md", md.toString()));
    }

    public HotspotSiteDtos.HotResponse hot() {
        return HotspotSiteMapper.hotResponse(
                repository.findLatestHotRanking().orElse(null));
    }

    public Map<String, ItemAvailability> availability(List<String> ids) {
        List<String> normalized = ids == null ? List.of() : ids.stream()
                .map(String::trim).filter(id -> !id.isEmpty())
                .filter(id -> ARTICLE_ID.matcher(id).matches())
                .distinct().limit(500).toList();
        Map<String, PublicItem> found = new LinkedHashMap<>();
        for (PublicItem item : repository.findItemsByIds(normalized)) {
            found.put(item.getArticleId(), item);
        }
        Instant now = Instant.now();
        Map<String, ItemAvailability> out = new LinkedHashMap<>();
        for (String id : normalized) {
            PublicItem item = found.get(id);
            if (item == null || !item.isEligible()
                    || item.getVisibleAfter() != null && item.getVisibleAfter().isAfter(now)
                    || (!"public".equals(item.getVisibility())
                    && !"summary-only".equals(item.getVisibility()))) {
                out.put(id, new ItemAvailability("unavailable", null, null, null));
            } else {
                String status = "public".equals(item.getVisibility())
                        ? "public" : "summary-only";
                out.put(id, new ItemAvailability(status, item.getSourceName(),
                        item.getTitle(), item.getSummary()));
            }
        }
        return out;
    }

    public GroupReportsResponse groupReports(String factPublicId, List<String> also,
                                             String channel, String category, String tag) {
        List<Long> factIds = new ArrayList<>();
        repository.resolveFactId(factPublicId).ifPresent(factIds::add);
        if (also != null) {
            for (String other : also) {
                repository.resolveFactId(other).ifPresent(factIds::add);
            }
        }
        if (factIds.isEmpty()) {
            throw new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                    "reading group unavailable");
        }
        List<PublicItem> rows = repository.listFactReports(factIds.stream().distinct().toList(),
                ItemQuery.builder().sitePool(true).mode("all").now(Instant.now())
                        .channel(normalizeChannel(channel)).category(normalizeCategory(category))
                        .tag(normalizeTag(tag)).limit(100).build());
        if (rows.isEmpty()) {
            throw new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                    "reading group unavailable");
        }
        return new GroupReportsResponse(factPublicId,
                rows.stream().map(HotspotSiteMapper::groupReport).toList());
    }

    public StoryFollowupsResponse followups(String publicId, List<String> exclude) {
        StoryLookup lookup = repository.resolveStory(publicId).orElse(
                new StoryLookup(StoryLookup.Kind.NOT_FOUND, null, null, null));
        if (lookup.getKind() == StoryLookup.Kind.NOT_FOUND || lookup.getStoryId() == null) {
            throw new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                    "story not found");
        }
        Set<String> excluded = new LinkedHashSet<>(exclude == null ? List.of() : exclude);
        Map<Long, PublicItem> byFact = new LinkedHashMap<>();
        for (PublicItem report : repository.listStoryReports(lookup.getStoryId())) {
            if (excluded.contains(report.getArticleId())
                    || report.getFactPublicId() != null
                    && excluded.contains(report.getFactPublicId())) {
                continue;
            }
            long key = report.getFactId() == null
                    ? report.getArticleId().hashCode() : report.getFactId();
            byFact.putIfAbsent(key, report);
        }
        List<StoryFollowup> items = new ArrayList<>();
        int index = 0;
        for (PublicItem report : byFact.values()) {
            if (index++ >= 8) {
                break;
            }
            items.add(new StoryFollowup(
                    report.getFactPublicId(),
                    new HotspotSiteDtos.StoryReportRef(
                            report.getArticleId(), report.getTitle(),
                            HotspotSiteMapper.source(report),
                            HotspotTime.format(report.getTimelineAt()))));
        }
        return new StoryFollowupsResponse(List.copyOf(items), byFact.size() > 8);
    }

    private PublicItem requirePublicItem(String articleId) {
        if (articleId == null || !ARTICLE_ID.matcher(articleId).matches()) {
            throw new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                    "item not found");
        }
        Optional<PublicItem> publicItem = repository.findPublicItem(articleId);
        if (publicItem.isPresent()) {
            return publicItem.get();
        }
        Optional<PublicItem> raw = repository.findItem(articleId);
        if (raw.isPresent() && (!raw.get().isEligible()
                || !("public".equals(raw.get().getVisibility())
                || "summary-only".equals(raw.get().getVisibility())))) {
            throw new HotspotPublicException(HotspotPublicException.Code.WITHDRAWN,
                    "item withdrawn");
        }
        throw new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                "item not found");
    }

    private DailyRef findDaily(String articleId) {
        for (Report report : repository.listReports(ReportKind.DAILY, 30)) {
            JSONObject content = reportContent(report.getContent());
            if (articleId.equals(content.getString("leadItemId"))) {
                return new DailyRef(report.getKey(), true);
            }
            for (Object rawSection : array(content.get("sections"))) {
                if (!(rawSection instanceof JSONObject section)) {
                    continue;
                }
                for (Object rawItem : array(section.get("items"))) {
                    if (rawItem instanceof JSONObject item
                            && articleId.equals(item.getString("itemId"))) {
                        return new DailyRef(report.getKey(), false);
                    }
                }
            }
        }
        return null;
    }

    private String normalizeChannel(String channel) {
        if (channel == null || channel.isBlank()) {
            return "all";
        }
        String normalized = channel.trim();
        if (!CHANNELS.contains(normalized)) {
            throw new HotspotPublicException(HotspotPublicException.Code.INVALID_REQUEST,
                    "channel must be one of: all, news, x, firstParty.");
        }
        return normalized;
    }

    private String normalizeCategory(String category) {
        if (category == null || category.isBlank()) {
            return null;
        }
        return truncate(category.trim(), 60);
    }

    private String normalizeTag(String tag) {
        if (tag == null || tag.isBlank()) {
            return null;
        }
        return truncate(tag.trim(), 60);
    }

    private static String anchorTime(PublicItem item) {
        Instant anchor = item.getTimelineAt() != null ? item.getTimelineAt()
                : item.getPublishedAt() != null ? item.getPublishedAt()
                : item.getDiscoveredAt();
        return HotspotTime.format(anchor);
    }

    private static List<OutlineEntry> outline(String html) {
        List<OutlineEntry> out = new ArrayList<>();
        Matcher matcher = HEADING.matcher(html == null ? "" : html);
        int index = 0;
        while (matcher.find()) {
            String text = plainText(matcher.group(2));
            if (text != null && !text.isBlank()) {
                out.add(new OutlineEntry("h" + (++index), text, Integer.parseInt(matcher.group(1))));
            }
        }
        return List.copyOf(out);
    }

    private static String plainText(String html) {
        if (html == null) {
            return null;
        }
        return TAG.matcher(html).replaceAll(" ")
                .replace("&nbsp;", " ").replace("&amp;", "&")
                .replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replaceAll("\\s+", " ").trim();
    }

    private static String safeFilename(String value) {
        String cleaned = value == null ? "aihot" : value
                .replaceAll("[\\\\/:*?\"<>|\\r\\n]+", " ")
                .replaceAll("\\s+", " ").trim();
        if (cleaned.isEmpty()) {
            cleaned = "aihot";
        }
        return cleaned.length() > 80 ? cleaned.substring(0, 80) : cleaned;
    }

    private static JSONObject reportContent(Object content) {
        if (content instanceof JSONObject json) {
            return json;
        }
        if (content instanceof String text && !text.isBlank()) {
            return JSONObject.parseObject(text);
        }
        return new JSONObject();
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

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    public record MarkdownExport(String filename, String body) {
    }

    private record PoolSearch(List<PublicItem> rows, long total) {
    }
}
