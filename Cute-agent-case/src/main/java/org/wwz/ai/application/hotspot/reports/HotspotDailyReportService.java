package org.wwz.ai.application.hotspot.reports;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import lombok.Builder;
import lombok.Value;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.application.hotspot.support.HotspotRepresentative;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.StoryRef;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.model.Report;
import org.wwz.ai.domain.hotspot.reports.HotspotReportItem;
import org.wwz.ai.domain.hotspot.reports.HotspotReportRepository;
import org.wwz.ai.types.hotspot.enums.ParticipationMode;
import org.wwz.ai.types.hotspot.enums.ReportKind;
import org.wwz.ai.types.hotspot.enums.SourceKind;
import org.wwz.ai.types.hotspot.enums.Tier;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 日报规则编排：不调用模型；同一事件只占一条，7 天内已报事实不重复，只有新事实才跟进。
 */
@Service
public class HotspotDailyReportService {

    public static final int MAIN_ENTRIES = 12;
    public static final int FLASH_ENTRIES = 10;
    public static final int PER_SOURCE = 2;
    public static final int FOLLOW_UP_SOURCES = 4;
    public static final int MEMORY_DAYS = 7;
    public static final int HIGHLIGHTS = 3;
    public static final int EDITION_HOUR = 8;
    public static final int EDITION_MINUTE = 0;
    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter WINDOW_POINT = DateTimeFormatter.ofPattern("M 月 d 日 HH:mm")
            .withZone(BEIJING);

    private final HotspotReportRepository reports;
    private final HotspotEventRepository events;
    private final HotspotIndustryPack industry;

    public HotspotDailyReportService(HotspotReportRepository reports,
                                     HotspotEventRepository events,
                                     HotspotIndustryPack industry) {
        this.reports = reports;
        this.events = events;
        this.industry = industry;
    }

    public DailyResult compose(String date, String reason) {
        LocalDate day = LocalDate.parse(date);
        var existing = reports.find(ReportKind.DAILY, date);
        if (existing.isPresent() && (reason == null || reason.isBlank())) {
            return new DailyResult(date, integer(existing.get().getContent(), "metrics", "totalEvents"));
        }
        Instant end = day.atTime(EDITION_HOUR, EDITION_MINUTE).atZone(BEIJING).toInstant();
        Instant start = end.minus(Duration.ofHours(24));
        List<HotspotReportItem> all = reports.listedItems(start, end).stream()
                .filter(item -> item.getParticipationMode() == null
                        || item.getParticipationMode() == ParticipationMode.EDITORIAL)
                .toList();
        List<HotspotReportItem> selected = reports.periodReports(start, end).stream()
                .filter(item -> item.getParticipationMode() == null
                        || item.getParticipationMode() == ParticipationMode.EDITORIAL)
                .toList();
        long judged = all.stream().filter(item -> item.getScore() != null).count();
        if (selected.isEmpty() && judged == 0) {
            throw new IllegalStateException("daily " + date + ": nothing judged in its window");
        }
        Memory memory = memory(date, false);
        List<HotspotReportItem> freshSelected = selected.stream()
                .filter(item -> !remembered(memory, item))
                .toList();
        List<DailyItem> raw = new ArrayList<>();
        for (Map.Entry<String, List<HotspotReportItem>> group : groupByEvent(freshSelected).entrySet()) {
            List<HotspotReportItem> members = group.getValue();
            HotspotReportItem rep = pickRepresentative(members);
            List<HotspotReportItem> relatedMembers = distinctFacts(members, rep);
            Set<String> sources = new LinkedHashSet<>();
            for (HotspotReportItem member : members) {
                if (member.getSourceId() != null) {
                    sources.add(member.getSourceId());
                }
            }
            MemoryStory previous = rep.getStoryId() == null ? null
                    : memory.stories().get(rep.getStoryId());
            int repPriority = representativePriority(rep);
            boolean official = repPriority < 3;
            int participantCount = sources.size();
            double importance = scoreOf(rep) + 5d * Math.log(1d + participantCount) / Math.log(2d)
                    + (official ? 5d : 0d) - (previous != null ? 6d : 0d);
            String category = rep.getCategory();
            List<String> tags = stringList(rep.getTags());
            boolean release = false;
            String leadCategory = industry.releaseLeadCategory();
            String releaseCategory = industry.releaseCategory();
            String releaseTag = industry.releaseTag();
            if (leadCategory != null && releaseCategory != null && releaseTag != null
                    && leadCategory.equals(category) && previous == null) {
                boolean releaseFact = false;
                int officialReleasePriority = 3;
                for (HotspotReportItem member : members) {
                    if (industry.isRelease(member.getCategory(), member.getTags())) {
                        releaseFact = true;
                        officialReleasePriority = Math.min(officialReleasePriority,
                                representativePriority(member));
                    }
                }
                if (releaseFact || officialReleasePriority < 3) {
                    release = true;
                    category = releaseCategory;
                    if (!tags.contains(releaseTag)) {
                        List<String> aligned = new ArrayList<>();
                        aligned.add(releaseTag);
                        aligned.addAll(tags);
                        tags = aligned;
                    }
                    official = Math.min(repPriority, officialReleasePriority) < 3;
                }
            }
            raw.add(new DailyItem(rep, relatedMembers, participantCount, official,
                    previous == null ? null : previous.key(), importance,
                    category, tags, sectionOf(category), release));
        }
        raw.sort(Comparator.comparingDouble(DailyItem::importance).reversed()
                .thenComparing(item -> item.rep().getArticleId()));
        boolean anyEarned = raw.stream().anyMatch(this::earned);
        List<DailyItem> main = new ArrayList<>();
        List<DailyItem> rest = new ArrayList<>();
        Map<String, Integer> perSource = new LinkedHashMap<>();
        for (DailyItem item : raw) {
            int used = perSource.getOrDefault(item.rep().getSourceId(), 0);
            if (main.size() < MAIN_ENTRIES && used < PER_SOURCE && (anyEarned ? earned(item) : true)) {
                main.add(item);
                perSource.put(item.rep().getSourceId(), used + 1);
            } else {
                rest.add(item);
            }
        }
        List<DailyItem> flashes = rest.size() <= FLASH_ENTRIES ? rest : rest.subList(0, FLASH_ENTRIES);
        List<DailyItem> issueItems = new ArrayList<>(main);
        issueItems.addAll(flashes);
        List<String> highlights = new ArrayList<>();
        for (int i = 1; i < main.size() && highlights.size() < HIGHLIGHTS; i++) {
            highlights.add(main.get(i).rep().getArticleId());
        }
        List<HotspotReportItem> picks = picks(all, memory, issueItems,
                HIGHLIGHTS - highlights.size(), start, end);
        for (HotspotReportItem pick : picks) {
            highlights.add(pick.getArticleId());
        }
        List<Map<String, Object>> sections = new ArrayList<>();
        for (SectionDef section : sectionDefs()) {
            List<Map<String, Object>> items = main.stream()
                    .filter(item -> section.key().equals(item.sectionKey()))
                    .map(item -> entryMap(item, true))
                    .toList();
            if (!items.isEmpty()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("key", section.key());
                row.put("label", section.label());
                row.put("items", items);
                sections.add(row);
            }
        }
        List<Map<String, Object>> pickMaps = picks.stream()
                .map(item -> entryMap(new DailyItem(item, List.of(), 1,
                        item.isFirstParty() || item.getSourceTier() == Tier.T1, null, 0d,
                        item.getCategory(), stringList(item.getTags()), sectionOf(item.getCategory()),
                        false), false))
                .toList();
        Map<String, Object> lead = new LinkedHashMap<>();
        if (main.isEmpty()) {
            lead.put("title", "今日安静，无大事发生");
            lead.put("leadParagraph", "北京时间 " + WINDOW_POINT.format(start) + " 至 "
                    + WINDOW_POINT.format(end) + "，没有新的值得关注的大事。");
        } else {
            lead.put("title", main.get(0).rep().getTitle());
            lead.put("leadParagraph", nullToEmpty(main.get(0).rep().getSummary()));
        }
        Set<String> metricSources = new LinkedHashSet<>();
        for (DailyItem item : main) {
            if (item.rep().getSourceId() != null) {
                metricSources.add(item.rep().getSourceId());
            }
            for (HotspotReportItem related : item.related()) {
                if (related.getSourceId() != null) {
                    metricSources.add(related.getSourceId());
                }
            }
        }
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("totalEvents", main.size());
        metrics.put("sourcesCount", metricSources.size());
        metrics.put("firstPartyEvents", main.stream().filter(DailyItem::official).count());
        metrics.put("modelsReleased", main.stream()
                .filter(item -> (item.release()
                        || industry.isRelease(item.category(), item.tags()))
                        && item.followUpKey() == null && item.official())
                .count());
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("judgedReports", judged);
        stats.put("selectedReports", selected.size());
        stats.put("facts", raw.size());
        stats.put("repeatsSuppressed", freshSelected.size() - raw.size());
        stats.put("events", raw.size());
        Map<String, Object> generator = new LinkedHashMap<>();
        generator.put("version", "rule-v1");
        generator.putAll(stats);
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("date", date);
        content.put("lead", lead);
        content.put("leadItemId", main.isEmpty() ? null : main.get(0).rep().getArticleId());
        content.put("highlights", highlights);
        if (!pickMaps.isEmpty()) {
            content.put("picks", pickMaps);
        }
        content.put("sections", sections);
        content.put("flashes", flashes.stream().map(item -> entryMap(item, true)).toList());
        content.put("metrics", metrics);
        content.put("windowStart", start.toString());
        content.put("windowEnd", end.toString());
        content.put("generator", generator);
        reports.save(Report.builder()
                .kind(ReportKind.DAILY)
                .key(date)
                .windowStart(start)
                .windowEnd(end)
                .content(content)
                .generatedAt(Instant.now())
                .build(), reason);
        return new DailyResult(date, main.size());
    }

    public Memory memory(String date, boolean includePicks) {
        LocalDate day = LocalDate.parse(date);
        List<Report> dailies = reports.listDailies(day.minusDays(MEMORY_DAYS).toString(),
                day.minusDays(1).toString());
        Set<String> keys = new LinkedHashSet<>();
        Map<String, IssueRef> cited = new LinkedHashMap<>();
        for (Report report : dailies) {
            JSONObject content = HotspotJson.payload(report.getContent());
            List<Map<String, Object>> items = new ArrayList<>();
            JSONArray sections = content.getJSONArray("sections");
            if (sections != null) {
                for (Object rawSection : sections) {
                    if (rawSection instanceof JSONObject section) {
                        collectItems(section.getJSONArray("items"), items);
                    }
                }
            }
            collectItems(content.getJSONArray("flashes"), items);
            if (includePicks) {
                collectItems(content.getJSONArray("picks"), items);
            }
            for (Map<String, Object> item : items) {
                Object factId = item.get("factId");
                if (factId != null && !String.valueOf(factId).isBlank()) {
                    keys.add(String.valueOf(factId));
                }
                Object itemId = item.get("itemId");
                if (itemId != null && !String.valueOf(itemId).isBlank()) {
                    keys.add("a:" + itemId);
                    cited.putIfAbsent(String.valueOf(itemId),
                            new IssueRef(report.getKey(), String.valueOf(item.get("title"))));
                }
            }
        }
        Map<Long, MemoryStory> stories = new LinkedHashMap<>();
        if (!cited.isEmpty()) {
            List<StoryRef> refs = events.listStoryRefsByArticles(new ArrayList<>(cited.keySet()));
            for (StoryRef ref : refs) {
                if (ref.factPublicId() != null && !ref.factPublicId().isBlank()) {
                    keys.add(ref.factPublicId());
                }
                if (ref.storyId() == null) {
                    continue;
                }
                IssueRef issue = cited.get(ref.articleId());
                if (issue == null) {
                    continue;
                }
                MemoryStory seen = stories.get(ref.storyId());
                if (seen == null || seen.key().compareTo(issue.key()) < 0) {
                    stories.put(ref.storyId(), new MemoryStory(issue.key(), issue.title()));
                }
            }
        }
        return new Memory(Set.copyOf(keys), Map.copyOf(stories));
    }

    private List<HotspotReportItem> picks(List<HotspotReportItem> all, Memory memory,
                                          List<DailyItem> issue, int count,
                                          Instant start, Instant end) {
        if (count <= 0) {
            return List.of();
        }
        Set<String> keys = new LinkedHashSet<>(memory.keys());
        Set<Long> stories = new LinkedHashSet<>(memory.stories().keySet());
        Set<String> issueFacts = new LinkedHashSet<>();
        for (DailyItem item : issue) {
            if (item.rep().getFactPublicId() != null) {
                issueFacts.add(item.rep().getFactPublicId());
            }
            keys.add("a:" + item.rep().getArticleId());
            if (item.rep().getStoryId() != null) {
                stories.add(item.rep().getStoryId());
            }
            for (HotspotReportItem related : item.related()) {
                if (related.getFactPublicId() != null) {
                    issueFacts.add(related.getFactPublicId());
                }
                keys.add("a:" + related.getArticleId());
            }
        }
        double floor = pickFloor();
        List<HotspotReportItem> ordered = all.stream()
                .filter(item -> !item.isSelected())
                .filter(item -> item.getScore() != null && item.getScore().doubleValue() >= floor)
                .filter(item -> {
                    Instant at = timeOf(item);
                    return at != null && !at.isBefore(start) && at.isBefore(end);
                })
                .sorted(Comparator.comparingDouble((HotspotReportItem item) ->
                                item.getScore() == null ? 0d : item.getScore().doubleValue()).reversed()
                        .thenComparing(HotspotDailyReportService::timeOf)
                        .thenComparing(HotspotReportItem::getArticleId))
                .toList();
        List<HotspotReportItem> out = new ArrayList<>();
        Set<String> eventsSeen = new LinkedHashSet<>();
        for (HotspotReportItem item : ordered) {
            String eventKey = eventKey(item);
            if (eventsSeen.contains(eventKey)
                    || (item.getFactPublicId() != null
                    && (keys.contains(item.getFactPublicId()) || issueFacts.contains(item.getFactPublicId())))
                    || keys.contains("a:" + item.getArticleId())
                    || (item.getStoryId() != null && stories.contains(item.getStoryId()))) {
                continue;
            }
            eventsSeen.add(eventKey);
            out.add(item);
            if (out.size() == count) {
                break;
            }
        }
        return out;
    }

    private double pickFloor() {
        List<Integer> values = new ArrayList<>();
        values.addAll(industry.getSelection().getTierThresholds().values());
        values.addAll(industry.getSelection().getClassThresholds().values());
        return values.stream().mapToInt(Integer::intValue).min().orElse(40);
    }

    private boolean earned(DailyItem item) {
        if (item.followUpKey() == null) {
            return true;
        }
        boolean commentary = isCommentary(item.category());
        return (item.official() && !commentary) || item.sources() >= FOLLOW_UP_SOURCES;
    }

    private boolean isCommentary(String category) {
        HotspotIndustryPack.Category row = industry.category(category);
        return row != null && row.isCommentary();
    }

    private List<SectionDef> sectionDefs() {
        List<HotspotIndustryPack.SectionDef> sections = industry.sections();
        if (sections != null && !sections.isEmpty()) {
            return sections.stream()
                    .map(section -> new SectionDef(section.key(), section.label()))
                    .toList();
        }
        Map<String, SectionDef> seen = new LinkedHashMap<>();
        if (industry.getCategories() != null) {
            for (HotspotIndustryPack.Category category : industry.getCategories()) {
                String label = category.getSection() == null || category.getSection().isBlank()
                        ? "行业动态" : category.getSection();
                seen.putIfAbsent(label, new SectionDef(category.getKey(), label));
            }
        }
        if (seen.isEmpty()) {
            return List.of(new SectionDef("industry", "行业动态"));
        }
        return List.copyOf(seen.values());
    }

    private String sectionOf(String categoryKey) {
        String key = industry.sectionKeyOf(categoryKey);
        if (key != null) {
            return key;
        }
        HotspotIndustryPack.Category category = industry.category(categoryKey);
        List<SectionDef> defs = sectionDefs();
        String label = category == null ? null : category.getSection();
        if (label != null) {
            for (SectionDef def : defs) {
                if (def.label().equals(label)) {
                    return def.key();
                }
            }
        }
        for (SectionDef def : defs) {
            if ("industry".equals(def.key())) {
                return def.key();
            }
        }
        return defs.get(0).key();
    }

    private Map<String, Object> entryMap(DailyItem item, boolean detailed) {
        HotspotReportItem rep = item.rep();
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("itemId", rep.getArticleId());
        map.put("factId", rep.getFactPublicId());
        map.put("storyPublicId", rep.getStoryPublicId());
        map.put("title", rep.getTitle());
        map.put("summary", nullToEmpty(rep.getSummary()));
        map.put("sourceName", rep.getSourceName());
        map.put("sourceUrl", rep.getUrl());
        map.put("sourceId", rep.getSourceId());
        map.put("firstParty", rep.isFirstParty());
        map.put("official", item.official());
        map.put("role", roleOf(rep.getSourceKind(), item.official()));
        map.put("score", rep.getScore() == null ? null : rep.getScore().doubleValue());
        map.put("publishedAt", timeOf(rep) == null ? null : timeOf(rep).toString());
        if (item.release()) {
            map.put("release", true);
        }
        if (detailed) {
            map.put("sources", item.sources());
            if (!item.related().isEmpty()) {
                map.put("related", item.related().stream()
                        .map(related -> entryMap(new DailyItem(related, List.of(), 1,
                                related.isFirstParty() || related.getSourceTier() == Tier.T1,
                                null, 0d, related.getCategory(), List.of(),
                                sectionOf(related.getCategory()), false), false))
                        .toList());
            }
            if (item.followUpKey() != null) {
                map.put("followUp", item.followUpKey());
            }
        }
        return map;
    }

    private static String roleOf(SourceKind kind, boolean official) {
        if (official) {
            return kind == SourceKind.X_SEARCH ? "X·官方" : "官方";
        }
        if (kind == SourceKind.X_SEARCH) {
            return "X·KOL";
        }
        if (kind == SourceKind.MP_ACCOUNT) {
            return "公众号";
        }
        return "媒体";
    }

    private static boolean remembered(Memory memory, HotspotReportItem item) {
        return (item.getFactPublicId() != null && memory.keys().contains(item.getFactPublicId()))
                || memory.keys().contains("a:" + item.getArticleId());
    }

    private static Map<String, List<HotspotReportItem>> groupByEvent(List<HotspotReportItem> items) {
        Map<String, List<HotspotReportItem>> out = new LinkedHashMap<>();
        for (HotspotReportItem item : items) {
            out.computeIfAbsent(eventKey(item), ignored -> new ArrayList<>()).add(item);
        }
        return out;
    }

    private static String eventKey(HotspotReportItem item) {
        if (item.getStoryId() != null) {
            return "s:" + item.getStoryId();
        }
        if (item.getFactPublicId() != null) {
            return "f:" + item.getFactPublicId();
        }
        return "a:" + item.getArticleId();
    }

    private static List<HotspotReportItem> distinctFacts(List<HotspotReportItem> members,
                                                         HotspotReportItem rep) {
        Map<String, HotspotReportItem> out = new LinkedHashMap<>();
        String repFact = rep.getFactPublicId() == null ? "a:" + rep.getArticleId() : rep.getFactPublicId();
        for (HotspotReportItem member : members) {
            String key = member.getFactPublicId() == null
                    ? "a:" + member.getArticleId() : member.getFactPublicId();
            if (key.equals(repFact)) {
                continue;
            }
            out.putIfAbsent(key, pickRepresentative(members.stream()
                    .filter(row -> key.equals(row.getFactPublicId() == null
                            ? "a:" + row.getArticleId() : row.getFactPublicId()))
                    .toList()));
        }
        return List.copyOf(out.values());
    }

    public static HotspotReportItem pickRepresentative(List<HotspotReportItem> rows) {
        return rows.stream()
                .sorted(Comparator.comparingInt(
                                (HotspotReportItem row) -> representativePriority(row))
                        .thenComparingInt(row -> "full".equalsIgnoreCase(row.getBodyMode()) ? 0 : 1)
                        .thenComparing(Comparator.comparing(
                                (HotspotReportItem row) -> row.getScore() == null
                                        ? 0d : row.getScore().doubleValue()).reversed())
                        .thenComparing(HotspotDailyReportService::timeOf)
                        .thenComparing(HotspotReportItem::getArticleId))
                .findFirst().orElseThrow();
    }

    private static int representativePriority(HotspotReportItem row) {
        return HotspotRepresentative.priority(
                row.getSourceTier() == null ? null : row.getSourceTier().name(),
                row.getPublisherRole(), row.getOwnerEntityId(), row.getFactSubject());
    }

    private static double scoreOf(HotspotReportItem item) {
        return item.getScore() == null ? 50d : item.getScore().doubleValue();
    }

    private static Instant timeOf(HotspotReportItem item) {
        if (item.getTimelineAt() != null) {
            return item.getTimelineAt();
        }
        return item.getPublishedAt();
    }

    private static List<String> stringList(Object value) {
        return HotspotJson.stringList(value);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static int integer(Object content, String child, String key) {
        JSONObject json = HotspotJson.payload(content);
        JSONObject nested = json.getJSONObject(child);
        return nested == null ? 0 : nested.getIntValue(key);
    }

    private static void collectItems(JSONArray array, List<Map<String, Object>> out) {
        if (array == null) {
            return;
        }
        for (Object raw : array) {
            if (raw instanceof Map<?, ?> map) {
                Map<String, Object> item = new LinkedHashMap<>();
                map.forEach((key, value) -> item.put(String.valueOf(key), value));
                out.add(item);
                Object related = item.get("related");
                if (related instanceof List<?> list) {
                    for (Object rel : list) {
                        if (rel instanceof Map<?, ?> relMap) {
                            Map<String, Object> relItem = new LinkedHashMap<>();
                            relMap.forEach((key, value) -> relItem.put(String.valueOf(key), value));
                            out.add(relItem);
                        }
                    }
                }
            }
        }
    }

    private record DailyItem(HotspotReportItem rep, List<HotspotReportItem> related,
                             int sources, boolean official, String followUpKey,
                             double importance, String category, List<String> tags,
                             String sectionKey, boolean release) {
    }

    private record SectionDef(String key, String label) {
    }

    private record IssueRef(String key, String title) {
    }

    public record Memory(Set<String> keys, Map<Long, MemoryStory> stories) {
    }

    public record MemoryStory(String key, String title) {
    }

    @Value
    @Builder
    public static class DailyResult {
        String key;
        int entries;
    }
}
