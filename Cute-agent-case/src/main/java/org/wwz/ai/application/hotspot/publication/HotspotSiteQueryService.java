package org.wwz.ai.application.hotspot.publication;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ChangelogRelease;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ChangelogResponse;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.DailyRef;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.DayStats;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.FeedItemSummary;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.GroupReport;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.GroupReportsResponse;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ItemBody;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ItemLinks;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.LatestSelected;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.MentionTarget;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.OutlineEntry;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.PoolFilters;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.PoolResponse;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.SameEvent;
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
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.application.hotspot.support.HotspotPublicText;
import org.wwz.ai.application.hotspot.content.HotspotEnglishCopyService;
import org.wwz.ai.domain.hotspot.content.HotspotTranslationRepository;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.model.Report;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.HotRankingRecord;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.ItemQuery;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.SourceSummary;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.StoryLookup;
import org.wwz.ai.domain.hotspot.site.HotspotSiteContent;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.ReportKind;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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
    private final HotspotMentions mentions;
    private final HotspotSiteContent siteContent;
    private HotspotTranslationRepository translationRepository;
    private HotspotEnglishCopyService englishCopy;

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
        this.mentions = new HotspotMentions(this.catalog);
        this.siteContent = siteContent;
    }

    @Autowired(required = false)
    public void setTranslationRepository(HotspotTranslationRepository translationRepository) {
        this.translationRepository = translationRepository;
    }

    @Autowired(required = false)
    public void setEnglishCopyService(HotspotEnglishCopyService englishCopy) {
        this.englishCopy = englishCopy;
    }

    private Map<String, String> englishLookup(boolean english, List<PublicItem> items) {
        if (!english || englishCopy == null || items == null || items.isEmpty()) {
            return Map.of();
        }
        List<String> texts = new ArrayList<>();
        for (PublicItem item : items) {
            if (item.getTitle() != null) {
                texts.add(item.getTitle());
            }
            if (item.getSummary() != null) {
                texts.add(item.getSummary());
            }
            if (item.getReason() != null) {
                texts.add(item.getReason());
            }
        }
        return englishCopy.lookup(texts);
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
        return timeline(channel, category, tag, cursor, limit, false);
    }

    public TimelineResponse timeline(String channel, String category, String tag,
                                     String cursor, int limit, boolean english) {
        String normalizedChannel = normalizeChannel(channel);
        String normalizedCategory = normalizeCategory(category);
        String normalizedTag = normalizeTag(tag);
        int pageSize = Math.min(40, Math.max(1, limit));
        Instant now = Instant.now();
        String binding = HotspotCursorCodec.queryBinding("site-timeline", "all", "timeline",
                normalizedCategory, normalizedChannel + "|" + String.valueOf(normalizedTag));
        Instant afterAnchor = null;
        String afterGk = null;
        if (cursor != null && !cursor.isBlank()) {
            JSONObject token = HotspotCursorCodec.decode(cursor);
            if (token == null || !"tl3".equals(token.getString("k"))
                    || !binding.equals(token.getString("b"))
                    || token.getLong("a") == null || token.getString("g") == null) {
                throw new HotspotPublicException(HotspotPublicException.Code.INVALID_CURSOR,
                        "cursor is malformed or does not belong to this query.");
            }
            afterAnchor = Instant.ofEpochMilli(token.getLongValue("a"));
            afterGk = token.getString("g");
        }
        ItemQuery timelineQuery = ItemQuery.builder()
                .sitePool(true).mode("selected").channel(normalizedChannel)
                .category(normalizedCategory).tag(normalizedTag).now(now)
                .build();
        List<HotspotPublicQueryRepository.TimelineGroup> grouped =
                repository.listTimelineGroups(timelineQuery);
        int start = 0;
        if (afterAnchor != null) {
            Instant anchor = afterAnchor;
            String gk = afterGk;
            start = grouped.size();
            for (int i = 0; i < grouped.size(); i++) {
                HotspotPublicQueryRepository.TimelineGroup group = grouped.get(i);
                if (group.anchorAt().isBefore(anchor)
                        || (group.anchorAt().equals(anchor) && group.gk().compareTo(gk) < 0)) {
                    start = i;
                    break;
                }
            }
        }
        List<HotspotPublicQueryRepository.TimelineGroup> pageGroups =
                start >= grouped.size() ? List.of()
                        : grouped.subList(start, Math.min(grouped.size(), start + pageSize));
        boolean hasMore = start + pageSize < grouped.size();
        List<TimelineCard> cards = assembleTimelineCards(pageGroups, timelineQuery, now, english);
        Map<String, Integer> dayCounts = countTimelineDays(grouped, pageGroups);
        String nextCursor = null;
        if (hasMore && !pageGroups.isEmpty()) {
            HotspotPublicQueryRepository.TimelineGroup last =
                    pageGroups.get(pageGroups.size() - 1);
            JSONObject token = new JSONObject(true);
            token.put("k", "tl3");
            token.put("a", last.anchorAt() == null ? 0L : last.anchorAt().toEpochMilli());
            token.put("g", last.gk());
            token.put("b", binding);
            nextCursor = HotspotCursorCodec.encode(token);
        }
        boolean unfiltered = "all".equals(normalizedChannel) && normalizedCategory == null
                && normalizedTag == null && (cursor == null || cursor.isBlank());
        List<HotspotSiteDtos.HotStripEntry> hot = unfiltered
                ? HotspotSiteMapper.hotStrip(currentRanking(now),
                properties, now, repository)
                : null;
        return new TimelineResponse(
                new TimelineFilters(normalizedChannel, normalizedCategory, normalizedTag),
                cards, nextCursor, hot, dayCounts);
    }

    private List<TimelineCard> assembleTimelineCards(
            List<HotspotPublicQueryRepository.TimelineGroup> pageGroups,
            ItemQuery query, Instant now, boolean english) {
        if (pageGroups.isEmpty()) {
            return List.of();
        }
        List<Long> factIds = pageGroups.stream()
                .flatMap(group -> group.factIds().stream())
                .distinct().toList();
        List<PublicItem> members = factIds.isEmpty() ? List.of()
                : repository.listTimelineEvidence(factIds, query);
        Map<Long, List<PublicItem>> byFact = new LinkedHashMap<>();
        for (PublicItem member : members) {
            if (member.getFactId() != null) {
                byFact.computeIfAbsent(member.getFactId(), key -> new ArrayList<>()).add(member);
            }
        }
        List<HotspotPublicQueryRepository.GroupPoolRow> pool = factIds.isEmpty() ? List.of()
                : repository.listTimelinePoolReports(factIds, query);

        List<TimelinePlan> plans = new ArrayList<>();
        for (HotspotPublicQueryRepository.TimelineGroup group : pageGroups) {
            if (group.gk().startsWith("a")) {
                plans.add(new TimelinePlan(group.gk(), group.anchorAt(),
                        group.gk().substring(1), null, List.of()));
                continue;
            }
            Instant dayEnd = nextBeijingMidnight(group.anchorAt());
            List<FactPick> facts = new ArrayList<>();
            for (Long factId : group.factIds()) {
                List<PublicItem> candidates = byFact.getOrDefault(factId, List.of());
                if (candidates.isEmpty()) {
                    continue;
                }
                List<HotspotPublicQueryRepository.GroupPoolRow> reports = pool.stream()
                        .filter(row -> row.factId() == factId).toList();
                PublicItem representative = pickTimelineRepresentative(candidates);
                long sources = reports.stream()
                        .filter(row -> row.timelineAt() != null
                                && row.timelineAt().isBefore(dayEnd))
                        .map(HotspotPublicQueryRepository.GroupPoolRow::sourceId)
                        .filter(java.util.Objects::nonNull).distinct().count();
                Instant first = candidates.stream()
                        .map(HotspotSiteQueryService::sortTime)
                        .min(Comparator.naturalOrder()).orElse(Instant.EPOCH);
                facts.add(new FactPick(factId, candidates, reports, representative,
                        sources, first));
            }
            facts.sort(Comparator.comparingLong(FactPick::sources).reversed()
                    .thenComparing(FactPick::firstAt)
                    .thenComparingLong(FactPick::factId));
            if (facts.isEmpty()) {
                continue;
            }
            FactPick lead = facts.get(0);
            PublicItem rep = lead.representative();
            Set<String> named = new LinkedHashSet<>();
            for (int i = 1; i < facts.size(); i++) {
                named.add(facts.get(i).representative().getArticleId());
            }
            List<HotspotPublicQueryRepository.GroupPoolRow> reports = facts.stream()
                    .flatMap(fact -> fact.reports().stream())
                    .filter(row -> !named.contains(row.articleId()))
                    .toList();
            String repSource = reports.stream()
                    .filter(row -> row.articleId().equals(rep.getArticleId()))
                    .map(HotspotPublicQueryRepository.GroupPoolRow::sourceId)
                    .findFirst().orElse(null);
            List<String> alsoFactIds = facts.stream().skip(1)
                    .map(fact -> fact.representative().getFactPublicId())
                    .filter(java.util.Objects::nonNull).toList();
            Set<String> memberIds = new LinkedHashSet<>();
            for (FactPick fact : facts) {
                for (PublicItem item : fact.candidates()) {
                    memberIds.add(item.getArticleId());
                }
            }
            memberIds.addAll(group.digestIds());
            List<String> sortedMembers = new ArrayList<>(memberIds);
            sortedMembers.sort(String::compareTo);
            HotspotSiteDtos.GroupInfo groupInfo = rep.getFactPublicId() == null ? null
                    : new HotspotSiteDtos.GroupInfo(
                            rep.getFactPublicId(), List.copyOf(alsoFactIds),
                            (int) reports.stream().map(HotspotPublicQueryRepository.GroupPoolRow::sourceId)
                                    .filter(id -> !java.util.Objects.equals(id, repSource))
                                    .distinct().count(),
                            (int) reports.stream()
                                    .map(HotspotPublicQueryRepository.GroupPoolRow::articleId)
                                    .distinct().count(),
                            List.copyOf(sortedMembers));
            List<DevelopmentPlan> developments = new ArrayList<>();
            for (int i = 1; i < facts.size(); i++) {
                FactPick fact = facts.get(i);
                developments.add(new DevelopmentPlan(fact.representative().getArticleId(),
                        fact.firstAt()));
            }
            for (String digestId : group.digestIds()) {
                developments.add(new DevelopmentPlan(digestId, null));
            }
            boolean showGroup = groupInfo != null
                    && (groupInfo.reportCount() > 1 || !developments.isEmpty());
            String day = group.gk().contains(":")
                    ? group.gk().substring(group.gk().indexOf(':') + 1) : "";
            String key = rep.getStoryPublicId() != null
                    ? "s:" + rep.getStoryPublicId() + ":" + day
                    : rep.getFactPublicId() != null
                    ? "f:" + rep.getFactPublicId() : "a" + rep.getArticleId();
            plans.add(new TimelinePlan(key, group.anchorAt(), rep.getArticleId(),
                    showGroup ? groupInfo : null, developments));
        }
        if (plans.isEmpty()) {
            return List.of();
        }
        Set<String> shownIds = new LinkedHashSet<>();
        for (TimelinePlan plan : plans) {
            shownIds.add(plan.leadId());
            for (DevelopmentPlan development : plan.developments()) {
                shownIds.add(development.id());
            }
        }
        Map<String, PublicItem> rows = new LinkedHashMap<>();
        for (PublicItem item : repository.listSelectedItemsByIds(
                List.copyOf(shownIds), query)) {
            rows.put(item.getArticleId(), item);
        }
        Map<String, String> translations = englishLookup(english, new ArrayList<>(rows.values()));
        List<TimelineCard> cards = new ArrayList<>();
        for (TimelinePlan plan : plans) {
            PublicItem lead = rows.get(plan.leadId());
            if (lead == null) {
                continue;
            }
            List<GroupReport> developments = new ArrayList<>();
            for (DevelopmentPlan development : plan.developments()) {
                PublicItem item = rows.get(development.id());
                if (item == null) {
                    continue;
                }
                Instant at = development.at() != null ? development.at() : item.getTimelineAt();
                developments.add(new GroupReport(item.getArticleId(),
                        HotspotSiteMapper.translate(translations, item.getTitle()),
                        HotspotSiteMapper.source(item), HotspotTime.format(at), item.getUrl()));
            }
            developments.sort(Comparator.comparing(GroupReport::timelineAt,
                            Comparator.nullsLast(Comparator.reverseOrder()))
                    .thenComparing(GroupReport::id, Comparator.nullsLast(Comparator.naturalOrder())));
            cards.add(new TimelineCard(plan.key(), HotspotTime.format(plan.anchorAt()),
                    HotspotSiteMapper.feedItem(lead, properties, now,
                            quoteTranslation(lead), null, plan.group(), null, translations),
                    plan.group(),
                    List.copyOf(developments)));
        }
        return List.copyOf(cards);
    }

    private static Map<String, Integer> countTimelineDays(
            List<HotspotPublicQueryRepository.TimelineGroup> grouped,
            List<HotspotPublicQueryRepository.TimelineGroup> page) {
        Map<String, Integer> all = new LinkedHashMap<>();
        for (HotspotPublicQueryRepository.TimelineGroup group : grouped) {
            if (group.anchorAt() == null) {
                continue;
            }
            all.merge(beijingDate(group.anchorAt()), 1, Integer::sum);
        }
        Map<String, Integer> out = new LinkedHashMap<>();
        for (HotspotPublicQueryRepository.TimelineGroup group : page) {
            if (group.anchorAt() == null) {
                continue;
            }
            String day = beijingDate(group.anchorAt());
            Integer count = all.get(day);
            if (count != null && count > 0) {
                out.put(day, count);
            }
        }
        return out;
    }

    private static Instant nextBeijingMidnight(Instant anchor) {
        ZoneId beijing = ZoneId.of("Asia/Shanghai");
        return java.time.LocalDate.ofInstant(anchor, beijing)
                .plusDays(1).atStartOfDay(beijing).toInstant();
    }

    private static String beijingDate(Instant at) {
        return java.time.LocalDate.ofInstant(at, ZoneId.of("Asia/Shanghai")).toString();
    }

    private static PublicItem pickTimelineRepresentative(List<PublicItem> rows) {
        return rows.stream().min(Comparator
                        .comparingInt(HotspotSiteQueryService::timelineRepresentativePriority)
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

    private static int timelineRepresentativePriority(PublicItem item) {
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
        return value.trim().toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+", " ");
    }

    private record FactPick(long factId, List<PublicItem> candidates,
                            List<HotspotPublicQueryRepository.GroupPoolRow> reports,
                            PublicItem representative, long sources, Instant firstAt) {
    }

    private record DevelopmentPlan(String id, Instant at) {
    }

    private record TimelinePlan(String key, Instant anchorAt, String leadId,
                                HotspotSiteDtos.GroupInfo group,
                                List<DevelopmentPlan> developments) {
    }

    private record LeadRow(HotspotSiteDtos.GroupInfo group, List<GroupReport> developments) {
    }

    private LeadRow leadRowOf(String articleId, long factId, Instant now, boolean english) {
        ItemQuery query = ItemQuery.builder()
                .sitePool(true).mode("selected").channel("all").now(now).build();
        for (HotspotPublicQueryRepository.TimelineGroup group : repository.listTimelineGroups(query)) {
            if (group.factIds() == null || !group.factIds().contains(factId)) {
                continue;
            }
            List<TimelineCard> cards = assembleTimelineCards(List.of(group), query, now, english);
            if (cards.isEmpty()) {
                continue;
            }
            TimelineCard card = cards.get(0);
            if (articleId.equals(card.item().id()) && card.group() != null) {
                return new LeadRow(card.group(), card.developments());
            }
        }
        return null;
    }

    public PoolResponse pool(String channel, String category, String tag, String q,
                             String tab, int page) {
        return pool(channel, category, tag, q, tab, page, false);
    }

    public PoolResponse pool(String channel, String category, String tag, String q,
                             String tab, int page, boolean english) {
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
        List<Long> yieldingFacts = rows.stream()
                .filter(row -> row.isSelected() && !row.isSeat() && row.getFactId() != null)
                .map(PublicItem::getFactId)
                .distinct().toList();
        Map<Long, HotspotPublicQueryRepository.SeatHolder> holders = yieldingFacts.isEmpty()
                ? Map.of() : repository.findSeatHolders(yieldingFacts, now);
        List<Long> groupedFactIds = rows.stream()
                .filter(row -> row.isSelected() && row.getFactId() != null)
                .map(PublicItem::getFactId)
                .distinct().toList();
        Map<Long, List<PublicItem>> factReports = new LinkedHashMap<>();
        if (!groupedFactIds.isEmpty()) {
            ItemQuery groupQuery = ItemQuery.builder()
                    .sitePool(true).mode("all").now(now).limit(500).build();
            for (PublicItem report : repository.listFactReports(groupedFactIds, groupQuery)) {
                if (report.getFactId() != null) {
                    factReports.computeIfAbsent(report.getFactId(), ignored -> new ArrayList<>())
                            .add(report);
                }
            }
        }
        Map<String, String> translations = englishLookup(english, rows);
        List<FeedItemSummary> items = rows.stream()
                .map(row -> {
                    HotspotPublicQueryRepository.SeatHolder holder =
                            row.getFactId() == null ? null : holders.get(row.getFactId());
                    HotspotSiteDtos.GroupInfo group = null;
                    if (row.isSelected() && row.getFactId() != null) {
                        List<PublicItem> reports = factReports.getOrDefault(row.getFactId(),
                                List.of(row));
                        group = HotspotSiteMapper.groupInfo(row, reports, List.of());
                        if (group != null && group.reportCount() <= 1
                                && group.additionalSourceCount() <= 0) {
                            group = null;
                        }
                    }
                    return HotspotSiteMapper.feedItem(row, properties, now, quoteTranslation(row),
                            holder == null ? null : new SameEvent(holder.id(), holder.title()),
                            group, null, translations);
                })
                .toList();
        Map<String, String> tagTopics = HotspotSiteMapper.tagTopics(catalog, rows);
        return new PoolResponse(
                new PoolFilters(normalizedChannel, normalizedCategory, normalizedTag,
                        search, normalizedTab),
                items, tagTopics, currentPage, pageCount, (int) total,
                (int) todayCount, HotspotTime.format(freshness == null ? now : freshness));
    }

    public SiteItemDetail itemDetail(String articleId, boolean original) {
        return itemDetail(articleId, original, false);
    }

    public SiteItemDetail itemDetail(String articleId, boolean original, boolean english) {
        PublicItem item = requireItemPage(articleId);
        if ("summary-only".equals(item.getVisibility())) {
            return summaryOnlyDetail(item);
        }
        Instant now = Instant.now();
        BodyView bodyView = buildBodyView(item, original);

        List<StoryRef> relatedStories = repository.listItemRelatedStories(articleId).stream()
                .map(link -> new StoryRef(link.publicId(), link.title(), null))
                .toList();
        LeadRow lead = item.isSelected() && item.getFactId() != null
                ? leadRowOf(item.getArticleId(), item.getFactId(), now, english) : null;
        List<PublicItem> factReports = List.of();
        HotspotSiteDtos.GroupInfo group = null;
        if (lead != null) {
            group = lead.group();
        } else if (item.getFactId() != null) {
            factReports = repository.listFactReports(
                    List.of(item.getFactId()), ItemQuery.builder()
                            .sitePool(true).mode("all").now(now).limit(200).build());
            group = HotspotSiteMapper.groupInfo(item, factReports, List.of(), true);
        }
        List<GroupReport> developments = lead != null && lead.developments() != null
                && !lead.developments().isEmpty() ? lead.developments() : null;
        HotspotPublicQueryRepository.SeatHolder holder =
                item.isSelected() && !item.isSeat() && item.getFactId() != null
                        ? repository.findSeatHolders(List.of(item.getFactId()), now).get(item.getFactId())
                        : null;
        SameEvent sameEvent = holder == null ? null
                : new SameEvent(holder.id(), holder.title());
        List<String> excludeFactIds = lead != null && developments != null && group != null
                ? new ArrayList<>(List.of(group.factId())) : List.of();
        if (!excludeFactIds.isEmpty() && group.alsoFactIds() != null) {
            excludeFactIds.addAll(group.alsoFactIds());
        }
        StoryFollowupsResponse followups = item.getStoryPublicId() == null ? null
                : loadFollowups(item.getStoryPublicId(), excludeFactIds);
        Map<String, String> tagTopics = catalog == null ? Map.of()
                : catalog.tagTopics(item.getTags() == null ? List.of() : item.getTags());
        List<HotspotSiteDtos.TopicLink> topics = HotspotSiteMapper.topics(catalog, item);
        DailyRef daily = findDaily(item.getArticleId());
        boolean markdownAvailable = HotspotPublicViews.markdownAvailable(item);
        boolean seoManual = item.getSeoIndexedAt() != null;
        boolean thin = !seoManual && bodyView.indexTextChars() < 300;
        boolean googleNoindex = item.isIndexable()
                && (thin || (!seoManual && item.isStoryIndexable()));
        List<PublicItem> localizeItems = new ArrayList<>(factReports);
        localizeItems.add(item);
        Map<String, String> translations = englishLookup(english, localizeItems);
        return new SiteItemDetail(
                item.getArticleId(),
                HotspotSiteMapper.translate(translations, item.getTitle()),
                item.getOriginalTitle(),
                HotspotSiteMapper.translate(translations, item.getSummary()),
                sameEvent == null && HotspotSiteMapper.selected(item)
                        ? HotspotSiteMapper.translate(translations, item.getReason()) : null,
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
                bodyView.x(), sameEvent,
                "full",
                bodyView.author(),
                bodyView.body(),
                bodyView.outline(),
                List.copyOf(relatedStories),
                topics,
                tagTopics,
                daily,
                item.isIndexable(),
                googleNoindex,
                markdownAvailable,
                group,
                developments,
                followups,
                bodyView.hasTranslation(),
                bodyView.bodyLanguage(),
                mentions.mentionsIn(item.getSummary()));
    }

    private SiteItemDetail summaryOnlyDetail(PublicItem item) {
        return new SiteItemDetail(
                item.getArticleId(), item.getTitle(), item.getOriginalTitle(), item.getSummary(),
                null, HotspotSiteMapper.source(item),
                new ItemLinks(item.getUrl(), properties.getSiteUrl() + "/hotspot/items/" + item.getArticleId()),
                HotspotTime.format(item.getPublishedAt()),
                item.getPublishedAt() == null ? null : HotspotTime.format(item.getPublishedAt()).substring(0, 10),
                HotspotTime.format(item.getDiscoveredAt()),
                HotspotTime.format(item.getTimelineAt()),
                null, List.of(), null, false,
                item.getChannel() == null ? "news" : item.getChannel(),
                null, null, null,
                "summary-only", null, null, List.of(), List.of(), List.of(), Map.of(), null,
                false, false, false, null, List.of(), null, false, "original",
                mentions.mentionsIn(item.getSummary()));
    }

    private BodyView buildBodyView(PublicItem item, boolean original) {
        Instant now = Instant.now();
        HotspotTranslationRepository.TranslationRecord translation = translationRepository == null
                ? null : translationRepository.find(item.getArticleId(), "zh", item.getArticleRevision())
                .orElse(null);
        if (HotspotPublicViews.showsPost(item)) {
            JSONObject post = HotspotJson.object(item.getXPost());
            String postText = post == null ? null : post.getString("text");
            if (postText == null || postText.isBlank()) {
                postText = item.getBodyText() == null ? "" : item.getBodyText();
            }
            String translated = translation == null ? null
                    : firstNonBlank(translation.bodyText(), plainText(translation.bodyHtml()));
            Map<String, Object> x = detailX(HotspotPublicViews.xView(item, translated,
                    quoteTranslation(item), properties, now, false, true));
            JSONObject xArticle = HotspotJson.object(item.getXArticle());
            String articleText = xArticle == null ? null : xArticle.getString("text");
            int indexChars = charCount(postText)
                    + ("full".equals(item.getBodyMode()) ? charCount(articleText) : 0);
            if ("full".equals(item.getBodyMode()) && item.getXArticleHtml() != null
                    && !item.getXArticleHtml().isBlank()) {
                String raw = HotspotPublicViews.stripStrippedImages(
                        HotspotPublicViews.xArticleBody(postText, item.getXArticleHtml()),
                        item.getStrippedImages());
                raw = HotspotMediaUrls.proxyBodyImages(raw, properties, now);
                String translatedHtml = translation == null ? null
                        : firstNonBlank(translation.bodyHtml(),
                        HotspotPublicViews.textToHtml(translation.bodyText()));
                if (translatedHtml != null) {
                    translatedHtml = HotspotPublicViews.stripStrippedImages(
                            translatedHtml, item.getStrippedImages());
                    translatedHtml = HotspotMediaUrls.proxyBodyImages(
                            translatedHtml, properties, now);
                }
                boolean chinese = HotspotPublicViews.isChineseText(articleText, item.getLanguage());
                String zhHtml = chinese ? raw : translatedHtml;
                String originalHtml = chinese ? null : raw;
                String zhKind = chinese ? "original" : (zhHtml != null ? "translation" : null);
                boolean complete = chinese || (translation != null && translation.complete());
                return readingBody(original, zhHtml, originalHtml, zhKind, complete,
                        indexChars, x, item.getAuthor());
            }
            String zhHtml = null;
            String originalHtml = null;
            String zhKind = null;
            if (translated != null && !translated.trim().equals(postText.trim())) {
                zhHtml = HotspotPublicViews.textToHtml(translated);
                zhKind = "translation";
            } else if (HotspotPublicViews.isChineseText(postText, item.getLanguage())) {
                zhHtml = HotspotPublicViews.textToHtml(postText);
                zhKind = "original";
            }
            if (!HotspotPublicViews.isChineseText(postText, item.getLanguage())) {
                originalHtml = HotspotPublicViews.textToHtml(postText);
            } else if (zhHtml == null) {
                zhHtml = HotspotPublicViews.textToHtml(postText);
                zhKind = "original";
            }
            boolean complete = translation != null ? translation.complete()
                    : "original".equals(zhKind);
            return readingBody(original, zhHtml, originalHtml, zhKind, complete,
                    indexChars, x, item.getAuthor());
        }
        if ("full".equals(item.getBodyMode()) && item.getBodyHtml() != null
                && !item.getBodyHtml().isBlank()) {
            Object cover = HotspotMediaUrls.filterCover(item.getCover(), item.getStrippedImages());
            String rawHtml = HotspotMediaUrls.withCover(item.getBodyHtml(), cover,
                    HotspotMediaUrls.hasPicture(item.getBodyHtml()));
            rawHtml = HotspotPublicViews.stripStrippedImages(rawHtml, item.getStrippedImages());
            rawHtml = HotspotMediaUrls.proxyBodyImages(rawHtml, properties, now);
            boolean chinese = HotspotPublicViews.isChineseText(item.getBodyText(), item.getLanguage());
            String translatedHtml = translation == null ? null
                    : firstNonBlank(translation.bodyHtml(),
                    HotspotPublicViews.textToHtml(translation.bodyText()));
            if (translatedHtml != null) {
                translatedHtml = HotspotMediaUrls.withCover(translatedHtml, cover,
                        HotspotMediaUrls.hasPicture(item.getBodyHtml()));
                translatedHtml = HotspotPublicViews.stripStrippedImages(translatedHtml,
                        item.getStrippedImages());
                translatedHtml = HotspotMediaUrls.proxyBodyImages(
                        translatedHtml, properties, now);
            }
            String zhHtml = chinese ? rawHtml : translatedHtml;
            String originalHtml = chinese ? null : rawHtml;
            String zhKind = chinese ? "original" : (zhHtml != null ? "translation" : null);
            boolean complete = chinese || (translation != null && translation.complete());
            return readingBody(original, zhHtml, originalHtml, zhKind, complete,
                    charCount(item.getBodyText()), null, item.getAuthor(), true);
        }
        return new BodyView(new ItemBody(null, null, null, false), List.of(), null, 0,
                item.getAuthor(), false, "original");
    }

    private static Map<String, Object> detailX(Map<String, Object> view) {
        if (view == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>(view);
        out.remove("text");
        out.remove("translation");
        Object rawQuoted = out.get("quoted");
        if (rawQuoted instanceof Map<?, ?> quoted) {
            Map<String, Object> q = new LinkedHashMap<>();
            q.put("authorName", quoted.get("authorName"));
            q.put("handle", quoted.get("handle"));
            q.put("url", quoted.get("url"));
            q.put("html", HotspotPublicViews.textToHtml(String.valueOf(quoted.get("text"))));
            Object translation = quoted.get("translation");
            q.put("translationHtml", translation == null ? null
                    : HotspotPublicViews.textToHtml(String.valueOf(translation)));
            out.put("quoted", q);
        }
        return out;
    }

    private static BodyView readingBody(boolean original, String zhHtml, String originalHtml,
                                        String zhKind, boolean complete, int indexTextChars,
                                        Map<String, Object> x, String author) {
        return readingBody(original, zhHtml, originalHtml, zhKind, complete,
                indexTextChars, x, author, false);
    }

    private static BodyView readingBody(boolean original, String zhHtml, String originalHtml,
                                        String zhKind, boolean complete, int indexTextChars,
                                        Map<String, Object> x, String author,
                                        boolean includeSameLanguageOriginal) {
        String bodyLanguage = original && (originalHtml != null || includeSameLanguageOriginal)
                ? "original" : zhHtml != null ? "zh" : "original";
        String shown = "zh".equals(bodyLanguage) ? zhHtml
                : originalHtml != null ? originalHtml : zhHtml;
        List<OutlineEntry> outline = shown == null ? List.of() : outline(shown);
        ItemBody body = new ItemBody(
                "zh".equals(bodyLanguage) ? shown : null,
                "original".equals(bodyLanguage) ? shown : null,
                zhKind,
                complete);
        boolean hasTranslation = "translation".equals(zhKind)
                && zhHtml != null && originalHtml != null;
        return new BodyView(body, outline, x, indexTextChars, author, hasTranslation, bodyLanguage);
    }

    public Optional<MarkdownExport> itemMarkdown(String articleId) {
        if (articleId == null || !ARTICLE_ID.matcher(articleId).matches()) {
            return Optional.empty();
        }
        PublicItem item = repository.findItem(articleId).orElse(null);
        if (item == null || !HotspotPublicViews.markdownAvailable(item)) {
            return Optional.empty();
        }
        List<String> lines = new ArrayList<>();
        lines.add("# " + nullToEmpty(item.getTitle()));
        lines.add("");
        if (item.getOriginalTitle() != null && !item.getOriginalTitle().isBlank()) {
            lines.add("> 原标题：" + item.getOriginalTitle());
            lines.add("");
        }
        lines.add("- 来源：" + HotspotPublicText.publicSourceName(item.getSourceName()));
        if (item.getPublishedAt() != null) {
            String published = item.getPublishedDay() != null
                    ? item.getPublishedDay() : HotspotTime.format(item.getPublishedAt());
            lines.add("- 发布时间：" + published);
        } else {
            lines.add("- 收录时间：" + HotspotTime.format(item.getDiscoveredAt()));
        }
        lines.add("- " + nullToEmpty(properties.getSiteName()) + "：" + properties.getSiteUrl()
                + "/hotspot/items/" + item.getArticleId());
        lines.add("- 原文：" + nullToEmpty(item.getUrl()));
        lines.add("");
        if (item.getSummary() != null && !item.getSummary().isBlank()) {
            lines.add("## 摘要");
            lines.add("");
            lines.add(item.getSummary());
            lines.add("");
        }
        if (HotspotSiteMapper.seated(item) && item.getReason() != null && !item.getReason().isBlank()) {
            lines.add("## 推荐理由");
            lines.add("");
            lines.add(item.getReason());
            lines.add("");
        }
        if (HotspotPublicViews.showsPost(item)) {
            HotspotTranslationRepository.TranslationRecord translation = translationRepository == null
                    ? null : translationRepository.find(item.getArticleId(), "zh",
                    item.getArticleRevision()).orElse(null);
            JSONObject rawPost = HotspotJson.object(item.getXPost());
            String rawText = rawPost == null ? null : rawPost.getString("text");
            String translatedText = translation == null ? null
                    : firstNonBlank(translation.bodyText(), plainText(translation.bodyHtml()));
            Map<String, Object> post = HotspotPublicViews.xView(item, translatedText,
                    quoteTranslation(item), properties, Instant.now(), false, false);
            if (item.getXArticleHtml() != null && !item.getXArticleHtml().isBlank()) {
                JSONObject xArticle = HotspotJson.object(item.getXArticle());
                String written = xArticle == null ? null : xArticle.getString("text");
                boolean chinese = HotspotPublicViews.isChineseText(written, item.getLanguage());
                String translationHtml = !chinese && translation != null && translation.complete()
                        && translation.bodyHtml() != null && !translation.bodyHtml().isBlank()
                        ? translation.bodyHtml() : null;
                if (translationHtml != null) {
                    lines.add("## 正文 · 中文译文");
                    lines.add("");
                    lines.add(HotspotMarkdown.bodyToMarkdown(
                            HotspotPublicViews.stripStrippedImages(translationHtml,
                                    item.getStrippedImages()), item.getUrl()));
                    lines.add("");
                }
                lines.add(chinese ? "## 正文" : "## 正文 · 原文");
                lines.add("");
                lines.add(HotspotMarkdown.bodyToMarkdown(
                        HotspotPublicViews.stripStrippedImages(
                                HotspotPublicViews.xArticleBody(rawText, item.getXArticleHtml()),
                                item.getStrippedImages()), item.getUrl()));
                lines.add("");
            } else if (post != null && post.get("text") != null
                    && !String.valueOf(post.get("text")).isBlank()) {
                lines.add("## 正文");
                lines.add("");
                lines.add(String.valueOf(post.get("text")));
                lines.add("");
            }
            if (post != null && post.get("translation") != null
                    && !String.valueOf(post.get("translation")).isBlank()) {
                lines.add("## 中文译文");
                lines.add("");
                lines.add(String.valueOf(post.get("translation")));
                lines.add("");
            }
            if (post != null && post.get("media") instanceof List<?> media) {
                for (Object raw : media) {
                    if (!(raw instanceof Map<?, ?> entry)) {
                        continue;
                    }
                    String url = absoluteMediaUrl(entry.get("url") == null ? null
                            : String.valueOf(entry.get("url")));
                    if (url == null) {
                        continue;
                    }
                    String alt = entry.get("alt") == null ? "" : String.valueOf(entry.get("alt"));
                    lines.add("video".equals(entry.get("kind"))
                            ? "[视频](" + url + ")" : "![" + alt + "](" + url + ")");
                    lines.add("");
                }
            }
            if (post != null && post.get("quoted") instanceof Map<?, ?> quoted) {
                String quotedText = quoted.get("text") == null ? null
                        : String.valueOf(quoted.get("text"));
                if (quotedText != null && !quotedText.isBlank()) {
                    lines.add("## 引用 @" + nullToEmpty(String.valueOf(
                            quoted.get("handle") == null ? "" : quoted.get("handle"))));
                    lines.add("");
                    for (String line : quotedText.split("\\r?\\n", -1)) {
                        lines.add("> " + line);
                    }
                    lines.add("");
                    if (quoted.get("url") != null && !String.valueOf(quoted.get("url")).isBlank()) {
                        lines.add(String.valueOf(quoted.get("url")));
                        lines.add("");
                    }
                    if (quoted.get("translation") != null
                            && !String.valueOf(quoted.get("translation")).isBlank()) {
                        lines.add("### 引用中文译文");
                        lines.add("");
                        for (String line : String.valueOf(quoted.get("translation"))
                                .split("\\r?\\n", -1)) {
                            lines.add("> " + line);
                        }
                        lines.add("");
                    }
                }
            }
        } else if ("full".equals(item.getBodyMode()) && item.getBodyHtml() != null
                && !item.getBodyHtml().isBlank()) {
            HotspotTranslationRepository.TranslationRecord translation = translationRepository == null
                    ? null : translationRepository.find(item.getArticleId(), "zh",
                    item.getArticleRevision()).orElse(null);
            boolean chinese = HotspotPublicViews.isChineseText(item.getBodyText(), item.getLanguage());
            Object cover = HotspotMediaUrls.filterCover(item.getCover(), item.getStrippedImages());
            boolean hasPicture = HotspotMediaUrls.hasPicture(item.getBodyHtml());
            String translationHtml = !chinese && translation != null && translation.complete()
                    && translation.bodyHtml() != null && !translation.bodyHtml().isBlank()
                    ? translation.bodyHtml() : null;
            if (translationHtml != null) {
                lines.add("## 正文 · 中文译文");
                lines.add("");
                lines.add(HotspotMarkdown.bodyToMarkdown(
                        HotspotPublicViews.stripStrippedImages(
                                HotspotMediaUrls.withCover(translationHtml, cover, hasPicture),
                                item.getStrippedImages()), item.getUrl()));
                lines.add("");
            }
            lines.add(chinese ? "## 正文" : "## 正文 · 原文");
            lines.add("");
            lines.add(HotspotMarkdown.bodyToMarkdown(
                    HotspotPublicViews.stripStrippedImages(
                            HotspotMediaUrls.withCover(item.getBodyHtml(), cover, hasPicture),
                            item.getStrippedImages()), item.getUrl()));
            lines.add("");
        }
        String body = String.join("\n", lines).replaceAll("\\n{3,}", "\n\n");
        String filename = safeFilename("aihot-" + item.getArticleId());
        return Optional.of(new MarkdownExport(filename + ".md", body));
    }

    private String absoluteMediaUrl(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        if (url.startsWith("/") && properties.getSiteUrl() != null) {
            return properties.getSiteUrl() + url;
        }
        return url;
    }

    public HotspotSiteDtos.HotResponse hot() {
        Instant now = Instant.now();
        return HotspotSiteMapper.hotResponse(currentRanking(now), properties, now, repository);
    }

    private HotRankingRecord currentRanking(Instant now) {
        return HotspotPublicRanking.current(repository, now);
    }

    public Map<String, Object> availability(List<String> ids) {
        List<String> normalized = ids == null ? List.of() : ids.stream()
                .map(String::trim).filter(id -> !id.isEmpty())
                .filter(id -> ARTICLE_ID.matcher(id).matches())
                .distinct().limit(500).toList();
        Map<String, PublicItem> found = new LinkedHashMap<>();
        for (PublicItem item : repository.findItemsByIds(normalized)) {
            found.put(item.getArticleId(), item);
        }
        Instant now = Instant.now();
        Map<String, Object> out = new LinkedHashMap<>();
        for (String id : normalized) {
            PublicItem item = found.get(id);
            if (item == null || "withdrawn".equals(item.getVisibility())
                    || !"editorial".equals(item.getParticipationMode())) {
                out.put(id, Map.of("status", "unavailable"));
            } else {
                String status = "public".equals(item.getVisibility())
                        ? "public" : "summary-only";
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("status", status);
                entry.put("sourceName",
                        org.wwz.ai.application.hotspot.support.HotspotPublicText.publicSourceName(
                                item.getSourceName()));
                entry.put("title", item.getTitle());
                entry.put("summary", item.getSummary());
                out.put(id, entry);
            }
        }
        return out;
    }

    public GroupReportsResponse groupReports(String factPublicId, List<String> also,
                                             String channel, String category, String tag) {
        return groupReports(factPublicId, also, channel, category, tag, false);
    }

    public GroupReportsResponse groupReports(String factPublicId, List<String> also,
                                             String channel, String category, String tag,
                                             boolean english) {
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
        Map<String, String> translations = englishLookup(english, rows);
        return new GroupReportsResponse(factPublicId,
                rows.stream().map(row -> HotspotSiteMapper.groupReport(row, translations))
                        .toList());
    }

    public StoryFollowupsResponse followups(String publicId, List<String> exclude) {
        StoryFollowupsResponse response = loadFollowups(publicId, exclude);
        if (response == null) {
            throw new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                    "story not found");
        }
        return response;
    }

    private StoryFollowupsResponse loadFollowups(String publicId, List<String> exclude) {
        StoryLookup lookup = repository.resolveStory(publicId).orElse(
                new StoryLookup(StoryLookup.Kind.NOT_FOUND, null, null, null));
        if (lookup.getKind() == StoryLookup.Kind.NOT_FOUND || lookup.getStoryId() == null) {
            return null;
        }
        Instant now = Instant.now();
        Set<String> excluded = new LinkedHashSet<>(exclude == null ? List.of() : exclude);
        Map<Long, List<PublicItem>> byFact = new LinkedHashMap<>();
        for (PublicItem report : repository.listStoryFollowupReports(lookup.getStoryId(), now)) {
            if (report.getFactId() == null) {
                continue;
            }
            byFact.computeIfAbsent(report.getFactId(), key -> new ArrayList<>()).add(report);
        }
        List<List<PublicItem>> facts = new ArrayList<>(byFact.values());
        if (facts.isEmpty()) {
            return null;
        }
        facts.sort(Comparator.comparing((List<PublicItem> members) -> firstSortTime(members))
                .reversed()
                .thenComparing(members -> {
                    String factId = members.get(0).getFactPublicId();
                    return factId == null ? "" : factId;
                }));
        List<StoryFollowup> items = new ArrayList<>();
        int total = 0;
        for (List<PublicItem> members : facts) {
            PublicItem report = pickRepresentative(members);
            if (excluded.contains(report.getFactPublicId())) {
                continue;
            }
            total++;
            if (items.size() < 8) {
                items.add(new StoryFollowup(
                        report.getFactPublicId(),
                        new HotspotSiteDtos.StoryReportRef(
                                report.getArticleId(), report.getTitle(),
                                HotspotSiteMapper.source(report),
                                HotspotTime.format(report.getTimelineAt()))));
            }
        }
        return new StoryFollowupsResponse(List.copyOf(items), total > 8);
    }

    private static Instant firstSortTime(List<PublicItem> members) {
        return members.stream().map(HotspotSiteQueryService::sortTime)
                .min(Comparator.naturalOrder()).orElse(Instant.EPOCH);
    }

    private static Instant sortTime(PublicItem item) {
        if (item.getSortAt() != null) {
            return item.getSortAt();
        }
        return reportTime(item);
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

    private static PublicItem pickRepresentative(List<PublicItem> members) {
        return members.stream().min(Comparator
                        .comparingInt(HotspotSiteQueryService::timelineRepresentativePriority)
                        .thenComparingInt(item -> "full".equals(item.getBodyMode()) ? 0 : 1)
                        .thenComparing(item -> item.getScore() == null
                                ? java.math.BigDecimal.ZERO : item.getScore(), Comparator.reverseOrder())
                        .thenComparing(PublicItem::getTimelineAt,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(item -> item.getArticleId() == null ? "" : item.getArticleId()))
                .orElseThrow();
    }

    private String quoteTranslation(PublicItem item) {
        if (translationRepository == null || item.getXPost() == null) {
            return null;
        }
        JSONObject post = HotspotJson.object(item.getXPost());
        if (post == null) {
            return null;
        }
        JSONObject quoted = post.getJSONObject("quoted");
        if (quoted == null) {
            return null;
        }
        String tweetId = quoted.getString("tweetId");
        if (tweetId == null || tweetId.isBlank()) {
            String url = quoted.getString("url");
            Matcher matcher = url == null ? null
                    : Pattern.compile("/status(?:es)?/([0-9]+)").matcher(url);
            tweetId = matcher != null && matcher.find() ? matcher.group(1) : null;
        }
        if (tweetId == null || tweetId.isBlank()) {
            return null;
        }
        final String id = tweetId;
        return translationRepository.findQuote(id)
                .map(HotspotTranslationRepository.QuoteTranslationRecord::textZh)
                .orElse(null);
    }

    private PublicItem requireItemPage(String articleId) {
        if (articleId == null || !ARTICLE_ID.matcher(articleId).matches()) {
            throw new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                    "item not found");
        }
        PublicItem item = repository.findItem(articleId)
                .orElseThrow(() -> new HotspotPublicException(
                        HotspotPublicException.Code.NOT_FOUND, "item not found"));
        if (!"withdrawn".equals(item.getVisibility())
                && "editorial".equals(item.getParticipationMode())) {
            return item;
        }
        if (isConfirmedWithdrawnItem(item)) {
            throw new HotspotPublicException(HotspotPublicException.Code.WITHDRAWN,
                    "item withdrawn");
        }
        throw new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                "item not found");
    }

    private static boolean isConfirmedWithdrawnItem(PublicItem item) {
        if ("isolated".equals(item.getParticipationMode())) {
            return true;
        }
        if (!"editorial".equals(item.getParticipationMode())) {
            return false;
        }
        if (!"withdrawn".equals(item.getVisibility())) {
            return false;
        }
        return item.getAnalysisId() != null || item.isHasWithdrawnOverride()
                || (item.getTitle() != null && !item.getTitle().trim().isEmpty());
    }

    private DailyRef findDaily(String articleId) {
        Instant now = Instant.now();
        for (Report report : repository.listReportsAscending(ReportKind.DAILY)) {
            JSONObject content = reportContent(report.getContent());
            DailyRef ref = dailyRef(report.getKey(), content, articleId, now);
            if (ref != null) {
                return ref;
            }
        }
        return null;
    }

    private DailyRef dailyRef(String key, JSONObject content, String articleId, Instant now) {
        List<JSONObject> entries = new ArrayList<>();
        for (Object rawSection : array(content.get("sections"))) {
            if (rawSection instanceof JSONObject section) {
                for (Object rawItem : array(section.get("items"))) {
                    if (rawItem instanceof JSONObject item) {
                        entries.add(item);
                    }
                }
            }
        }
        List<JSONObject> picks = objectList(content.get("picks"));
        List<JSONObject> flashes = objectList(content.get("flashes"));
        List<JSONObject> highlightable = new ArrayList<>(entries);
        highlightable.addAll(picks);
        List<String> highlightIds = idList(content.get("highlights"));
        List<JSONObject> highlights = new ArrayList<>();
        if (!highlightIds.isEmpty()) {
            for (String id : highlightIds) {
                JSONObject hit = firstById(highlightable, id);
                if (hit != null) {
                    highlights.add(hit);
                }
            }
        } else {
            highlights.addAll(entries.subList(0, Math.min(3, entries.size())));
        }
        Set<String> ids = new LinkedHashSet<>();
        for (JSONObject entry : entries) {
            addCitationId(ids, entry);
            for (Object raw : array(entry.get("related"))) {
                if (raw instanceof JSONObject related) {
                    addCitationId(ids, related);
                }
            }
        }
        for (JSONObject flash : flashes) {
            addCitationId(ids, flash);
        }
        for (JSONObject highlight : highlights) {
            addCitationId(ids, highlight);
        }
        Map<String, PublicItem> current = new LinkedHashMap<>();
        if (!ids.isEmpty()) {
            for (PublicItem item : repository.findItemsByIds(new ArrayList<>(ids))) {
                current.put(item.getArticleId(), item);
            }
        }
        Set<String> gone = new HashSet<>();
        for (String id : ids) {
            PublicItem item = current.get(id);
            if (item != null && !isListed(item, now)) {
                gone.add(id);
            }
        }
        if (gone.contains(articleId)) {
            return null;
        }
        String shownLeadId = shownDailyLeadId(content, entries, highlightIds, highlights, gone);
        List<JSONObject> listed = new ArrayList<>();
        for (JSONObject entry : entries) {
            listed.add(entry);
            for (Object raw : array(entry.get("related"))) {
                if (raw instanceof JSONObject related) {
                    listed.add(related);
                }
            }
        }
        listed.addAll(flashes);
        listed.addAll(highlights);
        for (JSONObject citation : listed) {
            if (articleId.equals(citation.getString("itemId"))) {
                return new DailyRef(key, articleId.equals(shownLeadId));
            }
        }
        return null;
    }

    private static String shownDailyLeadId(JSONObject content, List<JSONObject> entries,
                                           List<String> highlightIds,
                                           List<JSONObject> highlights, Set<String> gone) {
        String citedLeadId = nonBlank(content.getString("leadItemId"));
        JSONObject writtenLead = content.getJSONObject("lead");
        String leadTitle = writtenLead == null ? null : nonBlank(writtenLead.getString("title"));
        String writtenLeadId = citedLeadId != null ? null
                : leadItemIdByTitle(leadTitle, entries);
        boolean hasCitedLead = citedLeadId != null || writtenLeadId != null;
        if (hasCitedLead) {
            LinkedHashSet<String> order = new LinkedHashSet<>();
            order.add(citedLeadId != null ? citedLeadId : writtenLeadId);
            order.addAll(highlightIds);
            for (JSONObject entry : entries) {
                String id = nonBlank(entry.getString("itemId"));
                if (id != null) {
                    order.add(id);
                }
            }
            for (String id : order) {
                JSONObject entry = firstById(entries, id);
                if (entry == null) {
                    continue;
                }
                String entryId = nonBlank(entry.getString("itemId"));
                if (entryId == null || !gone.contains(entryId)) {
                    return entryId;
                }
            }
            return null;
        }
        JSONObject leadItem = leadItemOf(leadTitle, highlights, entries, gone);
        if (leadItem == null) {
            return null;
        }
        String id = nonBlank(leadItem.getString("itemId"));
        return id == null || gone.contains(id) ? null : id;
    }

    private static String leadItemIdByTitle(String title, List<JSONObject> entries) {
        JSONObject lead = leadItemOf(title, List.of(), entries, Set.of());
        return lead == null ? null : nonBlank(lead.getString("itemId"));
    }

    private static JSONObject leadItemOf(String leadTitle, List<JSONObject> highlights,
                                         List<JSONObject> all, Set<String> gone) {
        if (leadTitle == null || leadTitle.isBlank()) {
            JSONObject highlight = firstAvailable(highlights, gone);
            return highlight != null ? highlight : firstAvailable(all, gone);
        }
        Set<String> want = bigrams(leadTitle);
        if (want.isEmpty()) {
            return null;
        }
        JSONObject best = null;
        double bestShare = -1;
        for (JSONObject entry : all) {
            Set<String> have = bigrams(entry.getString("title"));
            int shared = 0;
            for (String gram : want) {
                if (have.contains(gram)) {
                    shared++;
                }
            }
            double share = shared / (double) want.size();
            if (best == null || share > bestShare) {
                best = entry;
                bestShare = share;
            }
        }
        return bestShare >= 0.5 ? best : null;
    }

    private static JSONObject firstAvailable(List<JSONObject> rows, Set<String> gone) {
        for (JSONObject row : rows) {
            String id = nonBlank(row.getString("itemId"));
            if (id == null || !gone.contains(id)) {
                return row;
            }
        }
        return null;
    }

    private static JSONObject firstById(List<JSONObject> rows, String id) {
        if (id == null) {
            return null;
        }
        for (JSONObject row : rows) {
            if (id.equals(row.getString("itemId"))) {
                return row;
            }
        }
        return null;
    }

    private static List<JSONObject> objectList(Object value) {
        List<JSONObject> out = new ArrayList<>();
        for (Object raw : array(value)) {
            if (raw instanceof JSONObject row) {
                out.add(row);
            } else if (raw instanceof String id && !id.isBlank()) {
                JSONObject row = new JSONObject();
                row.put("itemId", id);
                out.add(row);
            }
        }
        return out;
    }

    private static List<String> idList(Object value) {
        List<String> out = new ArrayList<>();
        for (Object raw : array(value)) {
            String id = raw instanceof JSONObject row ? row.getString("itemId")
                    : raw == null ? null : String.valueOf(raw);
            if (id != null && !id.isBlank()) {
                out.add(id);
            }
        }
        return out;
    }

    private static void addCitationId(Set<String> ids, JSONObject row) {
        String id = nonBlank(row.getString("itemId"));
        if (id != null) {
            ids.add(id);
        }
    }

    private static boolean isListed(PublicItem item, Instant now) {
        return "public".equals(item.getVisibility()) && item.isEligible()
                && (!item.isSelected() || (item.getVisibleAfter() != null
                && !item.getVisibleAfter().isAfter(now)));
    }

    private static Set<String> bigrams(String text) {
        if (text == null) {
            return Set.of();
        }
        String cleaned = text.toLowerCase(Locale.ROOT).replaceAll("[\\s\\p{P}]", "");
        int[] cps = cleaned.codePoints().toArray();
        Set<String> out = new HashSet<>();
        for (int i = 1; i < cps.length; i++) {
            out.add(new String(Character.toChars(cps[i - 1]))
                    + new String(Character.toChars(cps[i])));
        }
        return out;
    }

    private static String nonBlank(String value) {
        return value == null || value.isBlank() ? null : value;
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

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first;
        }
        return second != null && !second.isBlank() ? second : null;
    }

    private static int charCount(String value) {
        return value == null ? 0 : value.length();
    }

    public record MarkdownExport(String filename, String body) {
    }

    private record PoolSearch(List<PublicItem> rows, long total) {
    }

    private record BodyView(ItemBody body, List<OutlineEntry> outline, Object x,
                            int indexTextChars, String author,
                            boolean hasTranslation, String bodyLanguage) {
    }
}
