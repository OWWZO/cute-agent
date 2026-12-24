package org.wwz.ai.trigger.http.hotspot;

import com.alibaba.fastjson.JSONObject;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.model.Report;
import org.wwz.ai.domain.hotspot.model.Story;
import org.wwz.ai.domain.hotspot.policy.ReportCalendar;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.SourceSummary;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.StoryArchiveRow;
import org.wwz.ai.domain.hotspot.publication.HotspotResponseCachePort;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.ReportKind;
import org.wwz.ai.types.hotspot.enums.StoryOrigin;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 不依赖数据库的公开读取层夹具，用于控制器/协议契约测试。
 * <p>
 * 架构降熵 P0 批次4：本夹具与使用它的 5 个热点契约测试从 trigger 模块
 * 迁到 app（组装根）。原因是 HotspotMediaContractTest 要装配 infrastructure
 * 的 ImageProxyService/OgImageRenderer 真实现，留在 trigger 就必须保留
 * trigger 对 infrastructure 的 test 依赖；跨 trigger/case/infrastructure
 * 的契约测试本就属于组装根模块，包名保持不变以减小迁移 diff。
 */
public class PublicOutletTestFixture implements HotspotPublicQueryRepository {

    public final List<PublicItem> items = new ArrayList<>();
    public final List<Report> reports = new ArrayList<>();
    public final Map<Long, Story> stories = new LinkedHashMap<>();
    public final Map<String, Long> storyAliases = new LinkedHashMap<>();
    public final Map<Long, List<PublicItem>> storyReports = new LinkedHashMap<>();
    public final Map<Long, List<StoryLinkRecord>> storyLinks = new LinkedHashMap<>();
    public HotRankingRecord ranking;
    public final Map<String, Long> cacheVersions = new ConcurrentHashMap<>();
    public final List<SelectedLedgerRow> ledger = new ArrayList<>();
    public final Map<String, SelectedStateRow> selectedStates = new LinkedHashMap<>();
    private final AtomicLong storyIds = new AtomicLong(100);
    private final AtomicLong seq = new AtomicLong();

    public HotspotProperties properties() {
        HotspotProperties properties = new HotspotProperties();
        properties.setSiteUrl("https://hotspot.test");
        properties.setSiteName("AI热点");
        properties.setMcpAllowedHosts(List.of("localhost", "127.0.0.1", "hotspot.test"));
        properties.getMedia().setSignSecret("fixture-sign-secret");
        properties.getMedia().setUpstreamBudgetPerDay(1000);
        properties.getMedia().setMaxTotalBytes(1024 * 1024);
        properties.getMedia().setCacheDir("./target/hotspot-test-media");
        return properties;
    }

    public HotspotIndustryPack industry() {
        return HotspotIndustryPack.builder()
                .categories(List.of(
                        HotspotIndustryPack.Category.builder().key("ai-models").label("模型与产品").build(),
                        HotspotIndustryPack.Category.builder().key("paper").label("论文").build()))
                .build();
    }

    public PublicItem item(String id, String title, boolean selected, String visibility) {
        return item(id, title, selected, visibility, Instant.now().minus(Duration.ofHours(1)));
    }

    public PublicItem item(String id, String title, boolean selected, String visibility,
                           Instant publishedAt) {
        return PublicItem.builder()
                .articleId(id)
                .title(title)
                .originalTitle("Original " + title)
                .summary("摘要 " + title)
                .reason(selected ? "值得关注" : null)
                .category("ai-models")
                .tags(List.of("openai"))
                .score(BigDecimal.valueOf(selected ? 86 : 30))
                .selected(selected)
                .seat(selected)
                .eligible(!"withdrawn".equals(visibility))
                .visibility(visibility)
                .bodyMode("full")
                .suppressOriginal(false)
                .syndicate(true)
                .indexable("public".equals(visibility))
                .sourceId("source-1")
                .sourceName("示例来源")
                .sourceKind("rss")
                .sourceTier("T1")
                .participationMode("editorial")
                .channel("news")
                .firstParty(true)
                .url("https://source.test/" + id)
                .publishedAt(publishedAt)
                .discoveredAt(publishedAt.plusSeconds(60))
                .timelineAt(publishedAt.plusSeconds(120))
                .sortAt(publishedAt.plusSeconds(120))
                .bodyText("正文 " + title)
                .bodyHtml("<p>正文 " + title + "</p>")
                .factPublicId("fact-" + id)
                .revision(1)
                .searchText(title + " 摘要 " + title)
                .build();
    }

    public void addItem(PublicItem item) {
        items.add(item);
    }

    public Report addDaily(String date, String title, Instant generatedAt) {
        Instant windowStart = ReportCalendar.beijingAt(date, 8, 0).minus(Duration.ofHours(24));
        Instant windowEnd = ReportCalendar.beijingAt(date, 8, 0);
        JSONObject content = new JSONObject();
        content.put("date", date);
        JSONObject lead = new JSONObject();
        lead.put("title", title);
        lead.put("leadParagraph", "导语 " + title);
        content.put("lead", lead);
        content.put("leadItemId", "item-1");
        JSONObject section = new JSONObject();
        section.put("label", "模型与产品");
        JSONObject entry = new JSONObject();
        entry.put("itemId", "item-1");
        entry.put("title", "条目一");
        section.put("items", List.of(entry));
        content.put("sections", List.of(section));
        content.put("highlights", List.of("item-1"));
        content.put("flashes", List.of());
        Report report = Report.builder()
                .id((long) (reports.size() + 1))
                .kind(ReportKind.DAILY)
                .key(date)
                .windowStart(windowStart)
                .windowEnd(windowEnd)
                .content(content)
                .generatedAt(generatedAt)
                .revision(1)
                .build();
        reports.add(report);
        return report;
    }

    public Report addPeriod(ReportKind kind, String key, String headline, Instant generatedAt) {
        JSONObject content = new JSONObject();
        content.put("headline", headline);
        content.put("overview", "总述 " + key);
        if (kind == ReportKind.WEEKLY) {
            ReportCalendar.DateRange range = ReportCalendar.isoWeekRange(key);
            if (range != null) {
                content.put("periodStart", range.start());
                content.put("periodEnd", range.end());
            }
        } else if (kind == ReportKind.MONTHLY) {
            ReportCalendar.DateRange range = ReportCalendar.monthRange(key);
            if (range != null) {
                content.put("periodStart", range.start());
                content.put("periodEnd", range.end());
            }
        }
        JSONObject theme = new JSONObject();
        theme.put("heading", "模型与产品");
        theme.put("summary", "本周重点");
        JSONObject entry = new JSONObject();
        entry.put("itemId", "item-1");
        entry.put("title", "条目一");
        theme.put("storyRefs", List.of(entry));
        content.put("themes", List.of(theme));
        Report report = Report.builder()
                .id((long) (reports.size() + 1))
                .kind(kind)
                .key(key)
                .content(content)
                .generatedAt(generatedAt)
                .revision(1)
                .build();
        reports.add(report);
        return report;
    }

    public Story addStory(String publicId, String title, List<PublicItem> reports,
                          String digest) {
        long id = storyIds.incrementAndGet();
        Instant first = reports.stream().map(PublicItem::getPublishedAt)
                .filter(java.util.Objects::nonNull).min(Comparator.naturalOrder()).orElse(Instant.now());
        Instant latest = reports.stream().map(PublicItem::getPublishedAt)
                .filter(java.util.Objects::nonNull).max(Comparator.naturalOrder()).orElse(Instant.now());
        Story story = Story.builder()
                .id(id)
                .publicId(publicId)
                .title(title)
                .firstReportAt(first)
                .latestAt(latest)
                .digest(digest)
                .digestUpdatedAt(latest)
                .summary(digest)
                .version(1)
                .origin(StoryOrigin.MODEL)
                .build();
        stories.put(id, story);
        storyReports.put(id, List.copyOf(reports));
        return story;
    }

    public void mergeStory(long fromId, long intoId) {
        Story old = stories.get(fromId);
        stories.put(fromId, Story.builder()
                .id(old.getId()).publicId(old.getPublicId()).title(old.getTitle())
                .firstReportAt(old.getFirstReportAt()).latestAt(old.getLatestAt())
                .digest(old.getDigest()).digestUpdatedAt(old.getDigestUpdatedAt())
                .summary(old.getSummary()).mergedInto(intoId).version(old.getVersion())
                .origin(old.getOrigin()).build());
    }

    @Override
    public List<PublicItem> listPublicItems(ItemQuery query) {
        List<PublicItem> out = new ArrayList<>();
        for (PublicItem item : items) {
            if (!visible(item, query.getNow())) {
                continue;
            }
            if (query.isSitePool() && !"public".equals(item.getVisibility())) {
                continue;
            }
            if ("selected".equals(query.getMode()) && !(item.isSelected() && item.isSeat())) {
                continue;
            }
            if (query.getCategory() != null && !query.getCategory().equals(item.getCategory())) {
                continue;
            }
            if (!matchesFilters(item, query)) {
                continue;
            }
            if ((query.getQ() == null || query.getQ().isBlank())
                    && item.getScore() != null && item.getScore().compareTo(BigDecimal.valueOf(40)) < 0) {
                continue;
            }
            Instant sort = sortValue(item, query);
            if (!query.isSitePool()) {
                if (sort == null || sort.isBefore(query.getWindowStart())
                        || sort.isAfter(query.getNow())) {
                    continue;
                }
            }
            if (query.getAfterSortAt() != null) {
                if (sort.isAfter(query.getAfterSortAt())) {
                    continue;
                }
                if (sort.equals(query.getAfterSortAt())
                        && item.getArticleId().compareTo(query.getAfterArticleId()) >= 0) {
                    continue;
                }
            }
            out.add(item);
        }
        out.sort(Comparator.comparing((PublicItem item) -> sortValue(item, query)).reversed()
                .thenComparing(PublicItem::getArticleId, Comparator.reverseOrder()));
        int from = query.isSitePool() ? Math.max(0, query.getOffset()) : 0;
        if (from >= out.size()) {
            return List.of();
        }
        int to = Math.min(out.size(), from + query.getLimit());
        return new ArrayList<>(out.subList(from, to));
    }

    @Override
    public List<PublicItem> searchPublicItems(ItemQuery query) {
        String term = query.getQ() == null ? "" : query.getQ().trim().toLowerCase();
        boolean relevance = !query.isSitePool() || "relevance".equals(query.getTab());
        List<PublicItem> pooled = new ArrayList<>();
        for (PublicItem item : items) {
            if (!visible(item, query.getNow()) || term.isBlank()) {
                continue;
            }
            if (query.isSitePool() && !"public".equals(item.getVisibility())) {
                continue;
            }
            if (query.getCategory() != null && !query.getCategory().equals(item.getCategory())) {
                continue;
            }
            if (!matchesFilters(item, query)) {
                continue;
            }
            if (!query.isSitePool() && "selected".equals(query.getMode())
                    && !(item.isSelected() && item.isSeat())) {
                continue;
            }
            Instant sort = sortValue(item, query);
            if (!query.isSitePool() && (sort == null || sort.isBefore(query.getWindowStart())
                    || sort.isAfter(query.getNow()))) {
                continue;
            }
            String title = String.valueOf(item.getTitle()).toLowerCase();
            String summary = String.valueOf(item.getSummary()).toLowerCase();
            String body = relevance ? String.valueOf(item.getBodyText()).toLowerCase() : "";
            if (title.contains(term) || summary.contains(term) || body.contains(term)) {
                pooled.add(item);
            }
        }
        Comparator<PublicItem> byTime = Comparator.comparing(
                        (PublicItem item) -> sortValue(item, query),
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .reversed().thenComparing(PublicItem::getArticleId, Comparator.reverseOrder());
        if (relevance) {
            pooled.sort(Comparator.comparingDouble((PublicItem item) -> relevanceScore(item, term))
                    .reversed().thenComparing(byTime));
        } else {
            pooled.sort(byTime);
        }
        int from = Math.max(0, query.getOffset());
        if (from >= pooled.size()) {
            return List.of();
        }
        int to = Math.min(pooled.size(), from + query.getLimit());
        return new ArrayList<>(pooled.subList(from, to));
    }

    @Override
    public long countPublicItems(ItemQuery query) {
        ItemQuery countQuery = ItemQuery.builder()
                .mode(query.getMode()).window(query.getWindow()).by(query.getBy())
                .category(query.getCategory()).q(query.getQ()).channel(query.getChannel())
                .tag(query.getTag()).tab(query.getTab()).windowStart(query.getWindowStart())
                .now(query.getNow()).afterSortAt(null).afterArticleId(null)
                .offset(0).limit(Integer.MAX_VALUE).sitePool(query.isSitePool()).build();
        if (query.getQ() != null && !query.getQ().isBlank()) {
            return searchPublicItems(countQuery).size();
        }
        return listPublicItems(countQuery).size();
    }

    @Override
    public long countTodayPublicItems(ItemQuery query) {
        ZoneId beijing = ZoneId.of("Asia/Shanghai");
        Instant dayStart = java.time.LocalDate.ofInstant(query.getNow(), beijing)
                .atStartOfDay(beijing).toInstant();
        return items.stream()
                .filter(item -> visible(item, query.getNow()))
                .filter(item -> "public".equals(item.getVisibility()))
                .filter(item -> query.getCategory() == null
                        || query.getCategory().equals(item.getCategory()))
                .filter(item -> matchesFilters(item, query))
                .filter(item -> item.getTimelineAt() != null
                        && !item.getTimelineAt().isBefore(dayStart)
                        && !item.getTimelineAt().isAfter(query.getNow()))
                .count();
    }

    @Override
    public Instant maxPublicUpdatedAt() {
        return items.stream().filter(PublicItem::isEligible)
                .map(PublicItem::getTimelineAt).filter(java.util.Objects::nonNull)
                .max(Comparator.naturalOrder()).orElse(null);
    }

    @Override
    public Optional<PublicItem> findPublicItem(String articleId) {
        Instant now = Instant.now();
        return items.stream().filter(item -> item.getArticleId().equals(articleId))
                .filter(item -> visible(item, now)).findFirst();
    }

    @Override
    public Optional<PublicItem> findItem(String articleId) {
        return items.stream().filter(item -> item.getArticleId().equals(articleId)).findFirst();
    }

    @Override
    public List<PublicItem> listIndexableItems(int limit) {
        Instant now = Instant.now();
        return items.stream().filter(item -> visible(item, now) && item.isIndexable())
                .limit(limit).toList();
    }

    @Override
    public Optional<StoryLookup> resolveStory(String publicId) {
        if (publicId == null || publicId.isBlank() || publicId.length() > 128) {
            return Optional.empty();
        }
        Long alias = storyAliases.get(publicId);
        for (Story story : stories.values()) {
            if (story.getPublicId().equals(publicId) || story.getPublicId().equals(alias)) {
                if (story.getMergedInto() != null) {
                    Story target = stories.get(story.getMergedInto());
                    if (target != null) {
                        return Optional.of(StoryLookup.builder()
                                .kind(StoryLookup.Kind.MERGED)
                                .storyId(target.getId())
                                .publicId(target.getPublicId())
                                .targetPublicId(target.getPublicId())
                                .build());
                    }
                }
                return Optional.of(StoryLookup.builder()
                        .kind(StoryLookup.Kind.FOUND)
                        .storyId(story.getId())
                        .publicId(story.getPublicId())
                        .build());
            }
        }
        return Optional.of(StoryLookup.builder().kind(StoryLookup.Kind.NOT_FOUND).build());
    }

    @Override
    public Optional<Story> findStory(long storyId) {
        return Optional.ofNullable(stories.get(storyId));
    }

    @Override
    public List<PublicItem> listStoryReports(long storyId) {
        return new ArrayList<>(storyReports.getOrDefault(storyId, List.of()));
    }

    @Override
    public List<StoryLinkRecord> listStoryLinks(long storyId) {
        return storyLinks.getOrDefault(storyId, List.of());
    }

    @Override
    public List<PublicItem> listFactReports(List<Long> factIds, ItemQuery query) {
        if (factIds == null || factIds.isEmpty()) {
            return List.of();
        }
        Set<Long> wanted = new LinkedHashSet<>(factIds);
        return items.stream()
                .filter(item -> visible(item, query.getNow()))
                .filter(item -> item.getFactId() != null && wanted.contains(item.getFactId()))
                .filter(item -> matchesFilters(item, query))
                .sorted(Comparator.comparing(PublicItem::getTimelineAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(Math.max(1, query.getLimit()))
                .toList();
    }

    @Override
    public Optional<Long> resolveFactId(String publicFactId) {
        if (publicFactId == null) {
            return Optional.empty();
        }
        return items.stream().filter(item -> publicFactId.equals(item.getFactPublicId()))
                .map(PublicItem::getFactId).filter(java.util.Objects::nonNull)
                .findFirst();
    }

    @Override
    public List<PublicItem> findItemsByIds(List<String> articleIds) {
        Set<String> wanted = new LinkedHashSet<>(articleIds == null ? List.of() : articleIds);
        return items.stream().filter(item -> wanted.contains(item.getArticleId())).toList();
    }

    @Override
    public List<StoryArchiveRow> listPublicStories(int limit, int offset) {
        List<StoryArchiveRow> rows = new ArrayList<>();
        for (Story story : stories.values()) {
            if (story.getMergedInto() != null) {
                continue;
            }
            List<PublicItem> reports = storyReports.getOrDefault(story.getId(), List.of())
                    .stream().filter(item -> visible(item, Instant.now())).toList();
            if (reports.isEmpty()) {
                continue;
            }
            long sourceCount = reports.stream().map(PublicItem::getSourceId)
                    .filter(java.util.Objects::nonNull).distinct().count();
            rows.add(new StoryArchiveRow(story.getId(), story.getPublicId(), story.getTitle(),
                    story.getSummary(), story.getDigest(), story.getFirstReportAt(),
                    story.getLatestAt(), reports.size(), (int) sourceCount));
        }
        rows.sort(Comparator.comparing(StoryArchiveRow::latestAt,
                Comparator.nullsLast(Comparator.reverseOrder())));
        int from = Math.max(0, offset);
        if (from >= rows.size()) {
            return List.of();
        }
        return rows.subList(from, Math.min(rows.size(), from + limit));
    }

    @Override
    public long countPublicStories() {
        return listPublicStories(Integer.MAX_VALUE, 0).size();
    }

    @Override
    public long countEnabledSources() {
        return 1;
    }

    @Override
    public Map<String, Integer> countEnabledSourcesByKind() {
        return Map.of("rss", 1);
    }

    @Override
    public List<SourceSummary> listEnabledSources(int limit) {
        return List.of(new SourceSummary("source-1", "示例来源", "rss", "T1", "editorial"));
    }

    @Override
    public long countDailies() {
        return reports.stream().filter(r -> r.getKind() == ReportKind.DAILY).count();
    }

    @Override
    public List<Report> listReports(ReportKind kind, int limit) {
        return reports.stream().filter(report -> report.getKind() == kind)
                .sorted(Comparator.comparing(Report::getKey).reversed())
                .limit(limit).toList();
    }

    @Override
    public Optional<Report> findReport(ReportKind kind, String key) {
        return reports.stream().filter(report -> report.getKind() == kind
                && report.getKey().equals(key)).findFirst();
    }

    @Override
    public Optional<Report> findLatestReport(ReportKind kind) {
        return listReports(kind, 1).stream().findFirst();
    }

    @Override
    public Optional<HotRankingRecord> findLatestHotRanking() {
        return Optional.ofNullable(ranking);
    }

    @Override
    public List<PublicItem> listSelectedItems(int limit, String afterArticleId, Instant now) {
        Set<String> inSet = new LinkedHashSet<>();
        for (SelectedStateRow state : selectedStates.values()) {
            if (state.inSet()) {
                inSet.add(state.articleId());
            }
        }
        return items.stream()
                .filter(item -> inSet.contains(item.getArticleId()))
                .filter(item -> visible(item, now) && item.isSelected() && item.isSeat())
                .filter(item -> afterArticleId == null
                        || item.getArticleId().compareTo(afterArticleId) > 0)
                .sorted(Comparator.comparing(PublicItem::getArticleId))
                .limit(limit).toList();
    }

    @Override
    public long maxSelectedLedgerSeq() {
        return seq.get();
    }

    @Override
    public List<SelectedLedgerRow> listSelectedLedgerAfter(long after, int limit) {
        return ledger.stream().filter(row -> row.seq() > after)
                .sorted(Comparator.comparingLong(SelectedLedgerRow::seq))
                .limit(limit).toList();
    }

    @Override
    public Optional<SelectedStateRow> findSelectedState(String articleId) {
        return Optional.ofNullable(selectedStates.get(articleId));
    }

    @Override
    public long appendSelectedLedger(String articleId, String op, String payload,
                                     Instant changedAt) {
        long next = seq.incrementAndGet();
        ledger.add(new SelectedLedgerRow(next, articleId, op, changedAt, payload));
        return next;
    }

    @Override
    public void upsertSelectedState(String articleId, boolean inSet, String payloadHash,
                                    long lastSeq) {
        selectedStates.put(articleId,
                new SelectedStateRow(articleId, inSet, payloadHash, lastSeq));
    }

    @Override
    public long currentCacheVersion(String scope) {
        return cacheVersions.getOrDefault(scope, 0L);
    }

    private static boolean visible(PublicItem item, Instant now) {
        if (!"public".equals(item.getVisibility())
                && !"summary-only".equals(item.getVisibility())) {
            return false;
        }
        if (!item.isEligible()) {
            return false;
        }
        return item.getVisibleAfter() == null || !item.getVisibleAfter().isAfter(now);
    }

    private static boolean matchesFilters(PublicItem item, ItemQuery query) {
        String channel = query.getChannel();
        if (channel != null && !channel.isBlank() && !"all".equals(channel)) {
            if ("firstParty".equals(channel)) {
                if (!item.isFirstParty() && !"T1".equalsIgnoreCase(item.getSourceTier())) {
                    return false;
                }
            } else if (!channel.equals(item.getChannel())) {
                return false;
            }
        }
        return query.getTag() == null || query.getTag().isBlank()
                || (item.getTags() != null && item.getTags().contains(query.getTag().trim()));
    }

    private static double relevanceScore(PublicItem item, String term) {
        double score = 0;
        if (String.valueOf(item.getTitle()).toLowerCase().contains(term)) {
            score += 3;
        }
        if (String.valueOf(item.getSummary()).toLowerCase().contains(term)) {
            score += 2;
        }
        if (String.valueOf(item.getBodyText()).toLowerCase().contains(term)) {
            score += 1;
        }
        return score;
    }

    private static Instant sortValue(PublicItem item, ItemQuery query) {
        if ("published".equals(query.getBy())) {
            return item.getPublishedAt() != null ? item.getPublishedAt() : item.getDiscoveredAt();
        }
        return "selected".equals(query.getMode()) ? item.getSortAt() : item.getTimelineAt();
    }

    public static final class InMemoryResponseCache implements HotspotResponseCachePort {
        private final Map<String, CachedResponse> store = new ConcurrentHashMap<>();

        @Override
        public Optional<CachedResponse> get(String key, Instant now) {
            CachedResponse response = store.get(key);
            if (response == null || !response.expiresAt().isAfter(now)) {
                store.remove(key);
                return Optional.empty();
            }
            return Optional.of(response);
        }

        @Override
        public void put(CachedResponse response) {
            store.put(response.key(), response);
        }

        @Override
        public long remainingTtlSeconds(String key, Instant now) {
            CachedResponse response = store.get(key);
            if (response == null || !response.expiresAt().isAfter(now)) {
                return 0L;
            }
            return Math.max(0L, Duration.between(now, response.expiresAt()).getSeconds());
        }

        @Override
        public void invalidate(String key) {
            store.remove(key);
        }

        @Override
        public void invalidateScope(String scope) {
            store.entrySet().removeIf(entry -> scope == null || "all".equals(scope)
                    || scope.equals(entry.getValue().scope()));
        }
    }
}
