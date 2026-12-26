package org.wwz.ai.application.hotspot.publication;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Service;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.Attribution;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.DailyFlash;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.DailyIndexItem;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.DailyItem;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.DailyLead;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.DailyReport;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.DailySection;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.HotLinks;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.HotTopic;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.ItemLinks;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.Page;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.PeriodIndexItem;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.PeriodItem;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.PeriodReport;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.PeriodSection;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.Query;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.ReportLinks;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.ReportSource;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.SourceName;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.StoryLink;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.StoryNeighborLinks;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.StoryLinks;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.StoryReport;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos.StorySource;
import org.wwz.ai.application.hotspot.publication.HotspotReportQueryService.Availability;
import org.wwz.ai.application.hotspot.publication.HotspotReportQueryService.LeadInfo;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.application.hotspot.support.HotspotTime;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.model.Report;
import org.wwz.ai.domain.hotspot.model.Story;
import org.wwz.ai.domain.hotspot.policy.ReportCalendar;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.HotRankingRecord;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.ItemQuery;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.StoryLinkRecord;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.StoryLookup;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.ReportKind;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 公开 API v1 的统一查询与投影编排；不触发模型、归组、热度或报告生成。
 */
@Service
public class HotspotV1QueryService {

    private static final Pattern ARTICLE_ID = Pattern.compile("[a-zA-Z0-9_-]{1,80}");
    private static final List<String> DEFAULT_CATEGORIES = List.of(
            "ai-models", "ai-products", "industry", "paper", "tip", "opinion");

    private final HotspotPublicQueryRepository repository;
    private final HotspotSearchService searchService;
    private final HotspotProperties properties;
    private final Set<String> categories;

    public HotspotV1QueryService(HotspotPublicQueryRepository repository,
                                 HotspotSearchService searchService,
                                 HotspotProperties properties,
                                 HotspotIndustryPack industry) {
        this.repository = repository;
        this.searchService = searchService;
        this.properties = properties;
        Set<String> keys = new LinkedHashSet<>();
        if (industry != null && industry.getCategories() != null) {
            for (HotspotIndustryPack.Category category : industry.getCategories()) {
                if (category.getKey() != null) {
                    keys.add(category.getKey());
                }
            }
        }
        if (keys.isEmpty()) {
            keys.addAll(DEFAULT_CATEGORIES);
        }
        this.categories = Set.copyOf(keys);
    }

    public HotspotV1Dtos.V1ItemsResponse items(String mode, String window, String by,
                                               String category, String q, Integer limit,
                                               String cursor) {
        String normalizedMode = mode == null ? "selected" : mode;
        String normalizedWindow = window == null ? "7d" : window;
        String normalizedBy = by == null ? "timeline" : by;
        if (!Set.of("selected", "all").contains(normalizedMode)) {
            throw invalid("mode must be 'selected' or 'all'.");
        }
        if (!Set.of("24h", "7d").contains(normalizedWindow)) {
            throw invalid("window must be '24h' or '7d'.");
        }
        if (!Set.of("timeline", "published").contains(normalizedBy)) {
            throw invalid("by must be 'timeline' or 'published'.");
        }
        if (category != null && !categories.contains(category)) {
            throw invalid("category must be one of: " + String.join(", ", categories) + ".");
        }
        String search = q == null ? null : q.trim();
        if (search != null) {
            int length = search.codePointCount(0, search.length());
            if (length < 2 || length > 200) {
                throw invalid("q must contain 2 to 200 characters.");
            }
        }
        int pageSize = limit == null ? 50 : limit;
        if (pageSize < 1 || pageSize > 100) {
            throw invalid("limit must be an integer from 1 to 100.");
        }
        Instant now = Instant.now();
        Instant windowStart = now.minus("24h".equals(normalizedWindow)
                ? Duration.ofHours(24) : Duration.ofDays(7));
        String binding = HotspotCursorCodec.queryBinding(normalizedMode, normalizedWindow,
                normalizedBy, category, search);
        Instant afterSortAt = null;
        String afterId = null;
        if (cursor != null) {
            if (cursor.isBlank()) {
                throw invalidCursor("cursor is malformed.");
            }
            JSONObject token = HotspotCursorCodec.decode(cursor);
            if (token == null || !"it3".equals(token.getString("k"))
                    || !binding.equals(token.getString("c"))) {
                throw invalidCursor("cursor does not belong to this query.");
            }
            Long anchor = token.getLong("a");
            String articleId = token.getString("i");
            if (anchor == null || articleId == null || !ARTICLE_ID.matcher(articleId).matches()) {
                throw invalidCursor("cursor is malformed.");
            }
            if (anchor < windowStart.toEpochMilli()) {
                throw invalidCursor("the rolling window moved past this cursor.");
            }
            afterSortAt = Instant.ofEpochMilli(anchor);
            afterId = articleId;
        }
        ItemQuery query = ItemQuery.builder()
                .mode(normalizedMode)
                .window(normalizedWindow)
                .by(normalizedBy)
                .category(category)
                .q(search)
                .windowStart(windowStart)
                .now(now)
                .afterSortAt(afterSortAt)
                .afterArticleId(afterId)
                .limit(pageSize + 1)
                .build();
        List<PublicItem> rows = search != null
                ? searchService.execute(() -> repository.searchPublicItems(query))
                : repository.listPublicItems(query);
        boolean hasMore = rows.size() > pageSize;
        List<PublicItem> pageRows = hasMore ? rows.subList(0, pageSize) : rows;
        List<HotspotV1Dtos.Item> items = pageRows.stream()
                .map(row -> HotspotV1Mapper.item(row, properties.getSiteUrl(),
                        properties.getSiteName()))
                .toList();
        String nextCursor = null;
        if (hasMore && !pageRows.isEmpty()) {
            PublicItem last = pageRows.get(pageRows.size() - 1);
            Instant lastSort = "published".equals(normalizedBy)
                    ? (last.getPublishedAt() == null ? last.getDiscoveredAt() : last.getPublishedAt())
                    : ("selected".equals(normalizedMode) ? last.getSortAt() : last.getTimelineAt());
            JSONObject token = new JSONObject(true);
            token.put("k", "it3");
            token.put("a", lastSort == null ? 0L : lastSort.toEpochMilli());
            token.put("i", last.getArticleId());
            token.put("c", binding);
            nextCursor = HotspotCursorCodec.encode(token);
        }
        return new HotspotV1Dtos.V1ItemsResponse(
                1,
                new Query(normalizedMode, category, normalizedWindow, search, normalizedBy,
                        "published".equals(normalizedBy) ? "publishedAtDesc" : "timelineDesc"),
                items,
                new Page(items.size(), hasMore, nextCursor));
    }

    public HotspotV1Dtos.HotTopicsResponse hotTopics() {
        return hotTopics(10);
    }

    public HotspotV1Dtos.HotTopicsResponse hotTopics(int limit) {
        if (limit < 1 || limit > 10) {
            throw invalid("limit must be an integer from 1 to 10.");
        }
        HotRankingRecord ranking = HotspotPublicRanking.current(repository, Instant.now());
        if (ranking == null) {
            return new HotspotV1Dtos.HotTopicsResponse(1, 0, List.of());
        }
        List<HotTopic> topics = new ArrayList<>();
        for (Object raw : asArray(ranking.entries())) {
            if (!(raw instanceof JSONObject entry)) {
                continue;
            }
            String representativeId = entry.getString("representativeItemId");
            String storyPublicId = entry.getString("storyPublicId");
            String storyLink = storyPublicId == null ? null
                    : properties.getSiteUrl() + "/hotspot/story/" + storyPublicId;
            String itemLink = representativeId == null ? storyLink
                    : properties.getSiteUrl() + "/hotspot/items/" + representativeId;
            String originalLink = entry.getString("representativeUrl") == null
                    ? storyLink : entry.getString("representativeUrl");
            List<String> sourceNames = HotspotJson.stringList(entry.get("sourceNames"));
            String sourceName = entry.getString("representativeSource");
            if (sourceName == null && !sourceNames.isEmpty()) {
                sourceName = sourceNames.get(0);
            }
            String latestAt = entry.getString("latestAt");
            Instant latest = latestAt == null ? null : HotspotTime.parseInstant(latestAt);
            if (latest == null && ranking.computedAt() != null) {
                latest = ranking.computedAt();
            }
            topics.add(new HotTopic(
                    topics.size() + 1,
                    representativeId == null ? storyPublicId : representativeId,
                    storyPublicId,
                    entry.getString("title"),
                    new SourceName(sourceName == null ? properties.getSiteName() : sourceName),
                    new HotLinks(itemLink, originalLink, storyLink),
                    entry.getIntValue("sourceCount"),
                    entry.getIntValue("signalCount"),
                    entry.getIntValue("participantCount"),
                    sourceNames,
                    HotspotTime.format(latest)));
            if (topics.size() >= limit) {
                break;
            }
        }
        return new HotspotV1Dtos.HotTopicsResponse(1, topics.size(), topics);
    }

    public HotspotV1Dtos.StoryResponse story(String publicId) {
        StoryLookup lookup = repository.resolveStory(publicId).orElse(
                new StoryLookup(StoryLookup.Kind.NOT_FOUND, null, null, null));
        if (lookup.getKind() == StoryLookup.Kind.NOT_FOUND) {
            throw notFound("No public story exists for " + publicId + ".");
        }
        long storyId = lookup.getStoryId();
        return buildStory(storyId);
    }

    public HotspotV1Dtos.StoryResponse storyExact(String publicId) {
        StoryLookup lookup = repository.resolveStory(publicId).orElse(
                new StoryLookup(StoryLookup.Kind.NOT_FOUND, null, null, null));
        if (lookup.getKind() == StoryLookup.Kind.NOT_FOUND) {
            throw notFound("No public story exists for " + publicId + ".");
        }
        if (lookup.getKind() == StoryLookup.Kind.MERGED) {
            throw new HotspotPublicException(HotspotPublicException.Code.MERGED,
                    "Story was merged into another.", null,
                    "/api/hotspot/v1/stories/" + lookup.getTargetPublicId());
        }
        return buildStory(lookup.getStoryId());
    }

    private HotspotV1Dtos.StoryResponse buildStory(long storyId) {
        Story story = repository.findStory(storyId).orElseThrow(
                () -> notFound("No public story exists for this id."));
        List<PublicItem> reports = HotspotStoryReads.sortedReports(
                repository.listStoryReports(storyId));
        if (reports.isEmpty()) {
            throw notFound("No public story exists for this id.");
        }
        reports = new ArrayList<>(reports);
        int reportCount = reports.size();
        List<PublicItem> primaryReports = reports.stream()
                .filter(report -> !"mention".equals(report.getFactRole())).toList();
        if (primaryReports.isEmpty()) {
            throw notFound("No public story exists for this id.");
        }
        Instant firstAt = primaryReports.stream().map(HotspotV1QueryService::reportTime)
                .min(Comparator.naturalOrder()).orElse(null);
        Instant now = Instant.now();
        HotspotStoryReads.StoryText text = HotspotStoryReads.resolveText(
                repository, story, reports, now);
        PublicItem latestItem = text.latest() != null ? text.latest() : text.latestAny();
        Instant latestAt = latestItem == null ? null : reportTime(latestItem);
        Instant anchor = latestAt == null ? Instant.EPOCH
                : (story.getLatestAt() == null ? latestAt
                : (story.getLatestAt().isAfter(latestAt) ? story.getLatestAt() : latestAt));
        long age = Duration.between(anchor, now).toSeconds();
        String status = age < 72 * 3600 ? "active" : "settled";
        Set<String> sourceIds = new LinkedHashSet<>();
        List<StoryReport> reportViews = new ArrayList<>();
        for (PublicItem p : reports) {
            if (p.getSourceId() != null) {
                sourceIds.add(p.getSourceId());
            }
            String aihot = properties.getSiteUrl() + "/hotspot/items/" + p.getArticleId();
            reportViews.add(new StoryReport(
                    p.getArticleId(),
                    p.getTitle(),
                    p.getSummary(),
                    new StorySource(p.getSourceId(), p.getSourceName(),
                            "T1".equalsIgnoreCase(p.getSourceTier())),
                    HotspotTime.format(reportTime(p)),
                    new ItemLinks(aihot, p.getUrl())));
        }
        if (reportViews.size() > 50) {
            reportViews = new ArrayList<>(reportViews.subList(0, 50));
        }
        List<StoryLink> storyline = new ArrayList<>();
        List<StoryLink> related = new ArrayList<>();
        for (StoryLinkRecord link : repository.listVisibleStoryLinks(storyId, now)) {
            StoryLink view = new StoryLink(link.otherPublicId(), link.otherTitle(),
                    link.relation(), new StoryNeighborLinks(
                            properties.getSiteUrl() + "/hotspot/story/" + link.otherPublicId(),
                            properties.getSiteUrl() + "/api/hotspot/v1/stories/"
                                    + link.otherPublicId()));
            if ("storyline".equals(link.relation())) {
                storyline.add(view);
            } else {
                related.add(view);
            }
        }
        String latestTitle = latestItem == null
                ? primaryReports.get(0).getTitle() : latestItem.getTitle();
        String digest = text.digest();
        return new HotspotV1Dtos.StoryResponse(1, new HotspotV1Dtos.Story(
                story.getPublicId(),
                story.getTitle(),
                status,
                sourceIds.size(),
                reportCount,
                HotspotTime.format(firstAt),
                HotspotTime.format(latestAt),
                latestTitle,
                digest,
                HotspotTime.format(story.getDigestUpdatedAt()),
                new StoryLinks(properties.getSiteUrl() + "/hotspot/story/" + story.getPublicId()),
                reportViews,
                storyline,
                related));
    }

    public HotspotV1Dtos.DailiesResponse dailies(int limit) {
        if (limit < 1 || limit > 180) {
            throw invalid("limit must be an integer from 1 to 180.");
        }
        List<Report> reports = repository.listReports(ReportKind.DAILY, limit);
        Instant now = Instant.now();
        Set<String> gone = HotspotReportQueryService.unavailableHeadlineIds(
                repository, properties, reports, ReportKind.DAILY, now);
        List<DailyIndexItem> items = new ArrayList<>();
        for (Report report : reports) {
            JSONObject content = HotspotJson.payload(report.getContent());
            LeadInfo lead = HotspotReportQueryService.issueLead(
                    content, ReportKind.DAILY, gone, properties);
            String paragraph = lead == null ? null : lead.leadParagraph();
            if (lead != null && lead.itemId() != null && paragraph == null
                    && (HotspotReportQueryService.nonBlank(content.getString("leadItemId")) != null
                    || HotspotReportQueryService.writtenLeadId(content, ReportKind.DAILY,
                    HotspotReportQueryService.entriesOf(content, ReportKind.DAILY),
                    properties) != null)) {
                paragraph = citationSummaryById(content, lead.itemId());
            }
            String aihot = reportUrl(ReportKind.DAILY, report.getKey());
            items.add(new DailyIndexItem(report.getKey(),
                    HotspotTime.format(report.getGeneratedAt()),
                    lead == null ? null : lead.title(),
                    paragraph,
                    new ReportLinks(aihot),
                    new Attribution(properties.getSiteName(), aihot)));
        }
        return new HotspotV1Dtos.DailiesResponse(1, items.size(), items);
    }

    public HotspotV1Dtos.DailyResponse dailyLatest() {
        Report report = repository.findLatestReport(ReportKind.DAILY)
                .orElseThrow(() -> notFound("No daily report has been published yet."));
        return dailyResponse(report);
    }

    public HotspotV1Dtos.DailyResponse daily(String date) {
        if (!HotspotTime.isRealDate(date)) {
            throw invalid("date must be a real YYYY-MM-DD calendar date.");
        }
        Report report = repository.findReport(ReportKind.DAILY, date)
                .orElseThrow(() -> notFound("没有 " + date + " 的日报；不要换一天冒充。"));
        return dailyResponse(report);
    }

    private HotspotV1Dtos.DailyResponse dailyResponse(Report report) {
        JSONObject content = HotspotJson.payload(report.getContent());
        Instant now = Instant.now();
        Map<String, Availability> avail = HotspotReportQueryService.issueAvailability(
                repository, content, now);
        Set<String> gone = HotspotReportQueryService.goneIn(avail);
        String aihot = reportUrl(ReportKind.DAILY, report.getKey());
        ReportLinks links = new ReportLinks(aihot);
        Attribution attribution = new Attribution(properties.getSiteName(), aihot);
        List<JSONObject> entries = new ArrayList<>();
        for (Object rawSection : asArray(content.get("sections"))) {
            if (rawSection instanceof JSONObject section) {
                entries.addAll(HotspotReportQueryService.objectList(section.get("items")));
            }
        }
        List<JSONObject> picks = HotspotReportQueryService.objectList(content.get("picks"));
        List<DailySection> sections = new ArrayList<>();
        for (Object rawSection : asArray(content.get("sections"))) {
            if (!(rawSection instanceof JSONObject section)) {
                continue;
            }
            List<DailyItem> items = new ArrayList<>();
            for (Object rawItem : asArray(section.get("items"))) {
                if (rawItem instanceof JSONObject entry
                        && HotspotReportQueryService.stillPublic(entry, avail)) {
                    items.add(dailyItem(entry, avail, aihot));
                }
            }
            sections.add(new DailySection(
                    section.getString("label") == null ? "" : section.getString("label"),
                    items));
        }
        List<DailyFlash> flashes = new ArrayList<>();
        for (Object rawFlash : asArray(content.get("flashes"))) {
            if (rawFlash instanceof JSONObject entry
                    && HotspotReportQueryService.stillPublic(entry, avail)) {
                flashes.add(dailyFlash(entry, avail, report, aihot));
            }
        }
        JSONObject writtenLead = content.getJSONObject("lead");
        LeadInfo lead = writtenLead != null
                || HotspotReportQueryService.nonBlank(content.getString("leadItemId")) != null
                ? HotspotReportQueryService.issueLead(content, ReportKind.DAILY, gone,
                properties)
                : null;
        List<String> highlightIds = HotspotReportQueryService.idList(
                content.get("highlights"));
        List<String> named = highlightIds.isEmpty()
                ? entries.stream().limit(3)
                .map(row -> row.getString("itemId")).toList()
                : highlightIds;
        List<JSONObject> highlightable = new ArrayList<>(entries);
        highlightable.addAll(picks);
        List<JSONObject> highlightRows = new ArrayList<>();
        for (String id : named) {
            JSONObject row = findById(highlightable, id);
            if (row != null && (lead == null || !id.equals(lead.itemId()))) {
                highlightRows.add(row);
            }
        }
        if (highlightRows.size() > 3) {
            highlightRows = new ArrayList<>(highlightRows.subList(0, 3));
        }
        List<DailyItem> highlights = new ArrayList<>();
        for (JSONObject row : highlightRows) {
            if (HotspotReportQueryService.stillPublic(row, avail)) {
                highlights.add(dailyItem(row, avail, aihot));
            }
        }
        return new HotspotV1Dtos.DailyResponse(1, new DailyReport(
                report.getKey(),
                HotspotTime.format(report.getGeneratedAt()),
                HotspotTime.format(report.getWindowStart()),
                HotspotTime.format(report.getWindowEnd()),
                links, attribution,
                lead == null ? null : new DailyLead(lead.title(),
                        lead.leadParagraph() == null ? "" : lead.leadParagraph()),
                sections, flashes, highlights));
    }

    public HotspotV1Dtos.PeriodIndexResponse weeklies(int limit) {
        return periods(ReportKind.WEEKLY, limit);
    }

    public HotspotV1Dtos.PeriodIndexResponse monthlies(int limit) {
        return periods(ReportKind.MONTHLY, limit);
    }

    private HotspotV1Dtos.PeriodIndexResponse periods(ReportKind kind, int limit) {
        if (limit < 1 || limit > 60) {
            throw invalid("limit must be an integer from 1 to 60.");
        }
        List<Report> reports = repository.listReports(kind, limit);
        Instant now = Instant.now();
        Set<String> gone = HotspotReportQueryService.unavailableHeadlineIds(
                repository, properties, reports, kind, now);
        List<PeriodIndexItem> items = new ArrayList<>();
        for (Report report : reports) {
            JSONObject content = HotspotJson.payload(report.getContent());
            String aihot = reportUrl(kind, report.getKey());
            LeadInfo lead = HotspotReportQueryService.issueLead(
                    content, kind, gone, properties);
            ReportCalendar.DateRange range = kind == ReportKind.WEEKLY
                    ? ReportCalendar.isoWeekRange(report.getKey())
                    : ReportCalendar.monthRange(report.getKey());
            items.add(new PeriodIndexItem(
                    kind == ReportKind.WEEKLY ? report.getKey() : null,
                    kind == ReportKind.MONTHLY ? report.getKey() : null,
                    range == null ? null : range.start(),
                    range == null ? null : range.end(),
                    HotspotTime.format(report.getGeneratedAt()),
                    lead == null ? null : lead.title(),
                    new ReportLinks(aihot),
                    new Attribution(properties.getSiteName(), aihot)));
        }
        return new HotspotV1Dtos.PeriodIndexResponse(1, items.size(), items);
    }

    public HotspotV1Dtos.PeriodResponse weeklyLatest() {
        Report report = repository.findLatestReport(ReportKind.WEEKLY)
                .orElseThrow(() -> notFound("还没有发布过周报。"));
        return periodResponse(ReportKind.WEEKLY, report);
    }

    public HotspotV1Dtos.PeriodResponse weekly(String week) {
        if (ReportCalendar.isoWeekRange(week) == null) {
            throw invalid("week must be a real ISO week such as 2026-W39.");
        }
        Report report = repository.findReport(ReportKind.WEEKLY, week)
                .orElseThrow(() -> notFound("没有 " + week + " 的周报；不要换一期冒充。"));
        return periodResponse(ReportKind.WEEKLY, report);
    }

    public HotspotV1Dtos.PeriodResponse monthlyLatest() {
        Report report = repository.findLatestReport(ReportKind.MONTHLY)
                .orElseThrow(() -> notFound("还没有发布过月报。"));
        return periodResponse(ReportKind.MONTHLY, report);
    }

    public HotspotV1Dtos.PeriodResponse monthly(String month) {
        if (ReportCalendar.monthRange(month) == null) {
            throw invalid("month must be a real month such as 2026-09.");
        }
        Report report = repository.findReport(ReportKind.MONTHLY, month)
                .orElseThrow(() -> notFound("没有 " + month + " 的月报；不要换一期冒充。"));
        return periodResponse(ReportKind.MONTHLY, report);
    }

    private HotspotV1Dtos.PeriodResponse periodResponse(ReportKind kind, Report report) {
        JSONObject content = HotspotJson.payload(report.getContent());
        Instant now = Instant.now();
        Map<String, Availability> avail = HotspotReportQueryService.issueAvailability(
                repository, content, now);
        Set<String> gone = HotspotReportQueryService.goneIn(avail);
        String aihot = reportUrl(kind, report.getKey());
        ReportCalendar.DateRange range = kind == ReportKind.WEEKLY
                ? ReportCalendar.isoWeekRange(report.getKey())
                : ReportCalendar.monthRange(report.getKey());
        List<PeriodSection> sections = new ArrayList<>();
        for (Object rawTheme : asArray(content.get("themes"))) {
            if (!(rawTheme instanceof JSONObject theme)) {
                continue;
            }
            List<PeriodItem> items = new ArrayList<>();
            for (Object rawItem : asArray(theme.get("storyRefs"))) {
                if (rawItem instanceof JSONObject entry
                        && HotspotReportQueryService.stillPublic(entry, avail)) {
                    items.add(periodItem(entry, avail, aihot));
                }
            }
            if (!items.isEmpty()) {
                String label = theme.getString("heading");
                if (label == null) {
                    label = theme.getString("label");
                }
                sections.add(new PeriodSection(label == null ? "" : label,
                        HotspotReportQueryService.sectionSummary(theme, avail), items));
            }
        }
        LeadInfo lead = HotspotReportQueryService.issueLead(content, kind, gone, properties);
        return new HotspotV1Dtos.PeriodResponse(1, new PeriodReport(
                kind == ReportKind.WEEKLY ? report.getKey() : null,
                kind == ReportKind.MONTHLY ? report.getKey() : null,
                range == null ? null : range.start(),
                range == null ? null : range.end(),
                HotspotTime.format(report.getGeneratedAt()),
                HotspotTime.format(report.getWindowStart()),
                HotspotTime.format(report.getWindowEnd()),
                new ReportLinks(aihot),
                new Attribution(properties.getSiteName(), aihot),
                lead == null ? null : lead.title(),
                HotspotReportQueryService.periodOverview(content, kind, gone, properties),
                sections));
    }

    private DailyItem dailyItem(JSONObject entry, Map<String, Availability> avail,
                                String reportUrl) {
        String id = HotspotReportQueryService.nonBlank(entry.getString("itemId"));
        Availability availability = id == null ? null : avail.get(id);
        String aihot = id == null ? null : properties.getSiteUrl() + "/hotspot/items/" + id;
        String summary = HotspotReportQueryService.citationSummary(entry, availability);
        String sourceName = HotspotReportQueryService.citationSourceName(entry, availability);
        String original = HotspotReportQueryService.citationSourceUrl(entry);
        return new DailyItem(id,
                HotspotReportQueryService.rawTitle(entry),
                summary == null ? "" : summary,
                new ReportSource(HotspotReportQueryService.citationSourceId(entry, availability),
                        sourceName == null ? "" : sourceName),
                new ItemLinks(aihot, original == null ? "" : original),
                new Attribution(properties.getSiteName(),
                        aihot == null ? reportUrl : aihot));
    }

    private DailyFlash dailyFlash(JSONObject entry, Map<String, Availability> avail,
                                  Report report, String reportUrl) {
        String id = HotspotReportQueryService.nonBlank(entry.getString("itemId"));
        Availability availability = id == null ? null : avail.get(id);
        String aihot = id == null ? null : properties.getSiteUrl() + "/hotspot/items/" + id;
        String sourceName = HotspotReportQueryService.citationSourceName(entry, availability);
        String original = HotspotReportQueryService.citationSourceUrl(entry);
        Instant published = HotspotReportQueryService.citationPublishedAt(entry, availability);
        if (published == null) {
            published = report.getGeneratedAt();
        }
        return new DailyFlash(id,
                HotspotReportQueryService.rawTitle(entry),
                new ReportSource(HotspotReportQueryService.citationSourceId(entry, availability),
                        sourceName == null ? "" : sourceName),
                new ItemLinks(aihot, original == null ? "" : original),
                HotspotTime.format(published),
                new Attribution(properties.getSiteName(),
                        aihot == null ? reportUrl : aihot));
    }

    private PeriodItem periodItem(JSONObject entry, Map<String, Availability> avail,
                                  String reportUrl) {
        String id = HotspotReportQueryService.nonBlank(entry.getString("itemId"));
        Availability availability = id == null ? null : avail.get(id);
        String aihot = id == null ? null : properties.getSiteUrl() + "/hotspot/items/" + id;
        String summary = HotspotReportQueryService.citationSummary(entry, availability);
        String sourceName = HotspotReportQueryService.citationSourceName(entry, availability);
        String original = HotspotReportQueryService.citationSourceUrl(entry);
        return new PeriodItem(id,
                HotspotReportQueryService.rawTitle(entry),
                summary == null ? "" : summary,
                new ReportSource(HotspotReportQueryService.citationSourceId(entry, availability),
                        sourceName == null ? "" : sourceName),
                new ItemLinks(aihot, original == null ? "" : original),
                HotspotTime.format(HotspotReportQueryService.citationPublishedAt(
                        entry, availability)),
                new Attribution(properties.getSiteName(),
                        aihot == null ? reportUrl : aihot));
    }

    private static JSONObject findById(List<JSONObject> rows, String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        for (JSONObject row : rows) {
            if (id.equals(row.getString("itemId"))) {
                return row;
            }
        }
        return null;
    }

    private static String citationSummaryById(JSONObject content, String id) {
        for (JSONObject row : HotspotReportQueryService.issueObjects(content)) {
            if (id.equals(row.getString("itemId"))) {
                return row.getString("summary");
            }
        }
        return null;
    }

    private String reportUrl(ReportKind kind, String key) {
        String segment = switch (kind) {
            case DAILY -> "daily";
            case WEEKLY -> "weekly";
            case MONTHLY -> "monthly";
        };
        return properties.getSiteUrl() + "/hotspot/" + segment + "/" + key;
    }

    private static List<?> asArray(Object value) {
        if (value instanceof JSONArray array) {
            return array;
        }
        if (value instanceof List<?> list) {
            return list;
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                Object parsed = JSON.parse(text);
                if (parsed instanceof JSONArray array) {
                    return array;
                }
            } catch (RuntimeException ignored) {
                // fall through
            }
        }
        return List.of();
    }


    private static Instant reportTime(PublicItem p) {
        if (p.getPublishedAt() != null) {
            return p.getPublishedAt();
        }
        return p.getDiscoveredAt() == null ? Instant.EPOCH : p.getDiscoveredAt();
    }

    private HotspotPublicException invalid(String message) {
        return new HotspotPublicException(HotspotPublicException.Code.INVALID_REQUEST, message);
    }

    private HotspotPublicException invalidCursor(String message) {
        return new HotspotPublicException(HotspotPublicException.Code.INVALID_CURSOR, message);
    }

    private HotspotPublicException notFound(String message) {
        return new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND, message);
    }

}
