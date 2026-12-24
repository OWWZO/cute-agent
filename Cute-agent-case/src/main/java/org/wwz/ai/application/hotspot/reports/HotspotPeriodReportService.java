package org.wwz.ai.application.hotspot.reports;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import lombok.Builder;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.industry.TaxonomyEntity;
import org.wwz.ai.domain.hotspot.model.Report;
import org.wwz.ai.domain.hotspot.policy.ReportCalendar;
import org.wwz.ai.domain.hotspot.provider.HotspotModelPort;
import org.wwz.ai.domain.hotspot.reports.HotspotReportItem;
import org.wwz.ai.domain.hotspot.reports.HotspotReportRepository;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.ReportKind;
import org.wwz.ai.types.hotspot.enums.SourceKind;
import org.wwz.ai.types.hotspot.enums.Tier;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 周报/月报从日报汇编：条目、顺序和栏目按规则决定，模型只写总述和栏目导读；
 * 文字必须能被条目语料支撑，超长时只保留完整的前导句子，空期自动跳过。
 */
@Slf4j
@Service
public class HotspotPeriodReportService {

    public static final int WEEKLY_EVENTS = 20;
    public static final int MONTHLY_EVENTS = 30;
    public static final int INTRO_EVENTS = 3;
    public static final int WEEKLY_OVERVIEW_CHARS = 240;
    public static final int MONTHLY_OVERVIEW_CHARS = 340;
    public static final int INTRO_CHARS = 90;
    private static final Pattern URL_PATTERN = Pattern.compile("https?://\\S+", Pattern.CASE_INSENSITIVE);
    private static final Pattern WORD_PATTERN = Pattern.compile("[A-Za-z][A-Za-z0-9.+-]*");
    private static final Pattern FIGURE_PATTERN = Pattern.compile("\\d+(?:\\.\\d+)?%?");
    private static final Pattern SENTENCE_PATTERN = Pattern.compile("[^。！？]+(?:[。！？]+[」”’）]*|$)");
    private static final Pattern HAN_PATTERN = Pattern.compile("\\p{Script=Han}");

    private final HotspotReportRepository reports;
    private final HotspotModelPort modelPort;
    private final HotspotIndustryPack industry;
    private final String siteName;

    public HotspotPeriodReportService(HotspotReportRepository reports,
                                      HotspotModelPort modelPort,
                                      HotspotIndustryPack industry,
                                      HotspotProperties properties) {
        this.reports = reports;
        this.modelPort = modelPort;
        this.industry = industry;
        this.siteName = properties.getSiteName() == null ? "AI热点" : properties.getSiteName();
    }

    public PeriodResult composeWeekly(String label, String reason) {
        ReportCalendar.DateRange range = ReportCalendar.isoWeekRange(label);
        if (range == null) {
            throw new IllegalArgumentException("bad week label " + label);
        }
        return compose(ReportKind.WEEKLY, label.trim(), range.start(), range.end(), reason);
    }

    public PeriodResult composeMonthly(String label, String reason) {
        ReportCalendar.DateRange range = ReportCalendar.monthRange(label);
        if (range == null) {
            throw new IllegalArgumentException("bad month label " + label);
        }
        return compose(ReportKind.MONTHLY, label.trim(), range.start(), range.end(), reason);
    }

    private PeriodResult compose(ReportKind kind, String key, String startDate,
                                 String endDateInclusive, String reason) {
        var existing = reports.find(kind, key);
        if (existing.isPresent() && (reason == null || reason.isBlank())) {
            return new PeriodResult(key, entriesOf(existing.get().getContent()));
        }
        Instant start = ReportCalendar.beijingAt(dayBefore(startDate),
                HotspotDailyReportService.EDITION_HOUR, HotspotDailyReportService.EDITION_MINUTE);
        Instant end = ReportCalendar.beijingAt(endDateInclusive,
                HotspotDailyReportService.EDITION_HOUR, HotspotDailyReportService.EDITION_MINUTE);
        List<Report> dailies = reports.listDailies(startDate, endDateInclusive);
        List<Carried> carried = carried(dailies);
        if (carried.isEmpty()) {
            if (reason == null || reason.isBlank()) {
                String firstDaily = firstDailyKey();
                String firstDate = firstDaily != null && firstDaily.compareTo(startDate) > 0
                        ? firstDaily : startDate;
                long days = ChronoUnit.DAYS.between(LocalDate.parse(firstDate),
                        LocalDate.parse(endDateInclusive)) + 1;
                if (!dailies.isEmpty() && dailies.size() == days) {
                    return null;
                }
            }
            throw new IllegalStateException(kind.value() + " " + key + ": no daily entries in the period");
        }
        List<HotspotReportItem> currentRows = reports.listItemsByArticleIds(
                carried.stream().map(Carried::itemId).distinct().toList());
        Map<String, HotspotReportItem> byId = new LinkedHashMap<>();
        for (HotspotReportItem row : currentRows) {
            byId.putIfAbsent(row.getArticleId(), row);
        }
        List<Carried> liveCarried = carried.stream()
                .filter(row -> byId.containsKey(row.itemId())).toList();
        List<PeriodEntry> top = rankEvents(liveCarried, byId, kind);
        if (top.isEmpty()) {
            throw new IllegalStateException(kind.value() + " " + key + ": no daily entries in the period");
        }
        List<HotspotReportItem> selected = reports.listCandidates(start, end, true).stream()
                .filter(item -> item.getParticipationMode() == null
                        || item.getParticipationMode()
                        == org.wwz.ai.types.hotspot.enums.ParticipationMode.EDITORIAL)
                .filter(item -> !item.isBackfill())
                .toList();
        List<PeriodGroup> groups = groups(top);
        String corpus = corpus(startDate, endDateInclusive, top);
        Map<String, String> writtenSections = new LinkedHashMap<>();
        String writtenOverview = null;
        String modelName = null;
        try {
            String system = periodPrompt(kind, startDate, endDateInclusive, groups);
            String user = periodUser(startDate, endDateInclusive, groups);
            HotspotModelPort.ModelCompletion completion = modelPort.complete(
                    HotspotModelPort.ModelRequest.builder()
                            .logicalKey("report-period:" + kind.value() + ":" + key + ":"
                                    + HotspotJson.sha256(system + "|" + user).substring(0, 16))
                            .purpose("report_" + kind.value())
                            .subject("report:" + kind.value() + ":" + key)
                            .promptVersion(reportVersion())
                            .systemPrompt(system)
                            .userPrompt(user)
                            .temperature(0.3)
                            .build());
            modelName = completion.getModel();
            JSONObject parsed = HotspotJson.parseObject(completion.getContent());
            if (parsed != null) {
                writtenOverview = parsed.getString("overview");
                JSONObject sections = parsed.getJSONObject("sections");
                if (sections != null) {
                    for (String name : sections.keySet()) {
                        String value = sections.getString(name);
                        if (value != null) {
                            writtenSections.put(name, value);
                        }
                    }
                }
            }
        } catch (RuntimeException e) {
            log.warn("Period report {} writer failed, publishing plain overview: {}",
                    kind.value() + ":" + key, e.getMessage());
        }
        int overviewLimit = kind == ReportKind.WEEKLY ? WEEKLY_OVERVIEW_CHARS : MONTHLY_OVERVIEW_CHARS;
        String overview = usable(writtenOverview, overviewLimit, corpus);
        List<Map<String, Object>> themeMaps = new ArrayList<>();
        for (PeriodGroup group : groups) {
            Map<String, Object> theme = new LinkedHashMap<>();
            theme.put("key", group.key());
            theme.put("heading", group.label());
            theme.put("summary", group.items().size() >= INTRO_EVENTS
                    ? usable(writtenSections.get(group.label()), INTRO_CHARS, corpus) : null);
            theme.put("storyRefs", group.items().stream().map(row -> entryMap(row.item())).toList());
            themeMaps.add(theme);
        }
        PeriodEntry lead = top.get(0);
        List<String> highlights = top.subList(1, Math.min(4, top.size())).stream()
                .map(row -> row.item().getArticleId()).toList();
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("kind", kind.value());
        content.put("title", kind == ReportKind.WEEKLY
                ? siteName + " 周报 · " + key : siteName + " 月报 · " + key);
        if (kind == ReportKind.WEEKLY) {
            content.put("isoLabel", key);
        } else {
            content.put("monthLabel", key);
        }
        content.put("periodStart", startDate);
        content.put("periodEnd", endDateInclusive);
        content.put("headline", lead.item().getTitle());
        content.put("leadItemId", lead.item().getArticleId());
        content.put("highlights", highlights);
        content.put("overview", overview);
        content.put("themes", themeMaps);
        content.put("storyOrder", top.stream().map(row -> row.item().getArticleId()).toList());
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("totalStories", top.size());
        metrics.put("selectedCount", selected.size());
        metrics.put("reportsCovered", dailies.size());
        content.put("metrics", metrics);
        Map<String, Object> generator = new LinkedHashMap<>();
        generator.put("version", reportVersion());
        generator.put("model", modelName);
        generator.put("written", overview != null);
        content.put("generator", generator);
        reports.save(Report.builder()
                .kind(kind)
                .key(key)
                .windowStart(start)
                .windowEnd(end)
                .content(content)
                .generatedAt(Instant.now())
                .build(), reason);
        return new PeriodResult(key, top.size());
    }

    private List<Carried> carried(List<Report> dailies) {
        List<Carried> out = new ArrayList<>();
        for (Report report : dailies) {
            JSONObject content = HotspotJson.payload(report.getContent());
            Set<String> highlights = new LinkedHashSet<>();
            JSONArray high = content.getJSONArray("highlights");
            if (high != null) {
                for (Object item : high) {
                    if (item != null) {
                        highlights.add(String.valueOf(item));
                    }
                }
            }
            String leadId = content.getString("leadItemId");
            JSONArray sections = content.getJSONArray("sections");
            if (sections == null) {
                continue;
            }
            for (Object rawSection : sections) {
                if (!(rawSection instanceof JSONObject section)) {
                    continue;
                }
                JSONArray items = section.getJSONArray("items");
                if (items == null) {
                    continue;
                }
                for (Object rawItem : items) {
                    if (!(rawItem instanceof JSONObject item)) {
                        continue;
                    }
                    String id = item.getString("itemId");
                    if (id == null || id.isBlank()) {
                        continue;
                    }
                    int sources = Math.max(1, item.getIntValue("sources"));
                    out.add(new Carried(id, report.getKey(), sources,
                            id.equals(leadId), highlights.contains(id)));
                }
            }
        }
        return out;
    }

    private List<PeriodEntry> rankEvents(List<Carried> carried,
                                         Map<String, HotspotReportItem> byId,
                                         ReportKind kind) {
        Map<String, List<Carried>> events = new LinkedHashMap<>();
        for (Carried row : carried) {
            HotspotReportItem item = byId.get(row.itemId());
            String key = item.getStoryId() == null
                    ? "a:" + row.itemId() : "s:" + item.getStoryId();
            events.computeIfAbsent(key, ignored -> new ArrayList<>()).add(row);
        }
        List<PeriodEntry> ranked = new ArrayList<>();
        for (List<Carried> rows : events.values()) {
            List<Carried> ordered = new ArrayList<>(rows);
            ordered.sort(Comparator.comparingInt(Carried::sources).reversed()
                    .thenComparing(Carried::key)
                    .thenComparingInt(row -> authority(byId.get(row.itemId()))));
            Carried main = ordered.get(0);
            HotspotReportItem item = byId.get(main.itemId());
            double maxScore = rows.stream()
                    .mapToDouble(row -> scoreOf(byId.get(row.itemId()))).max().orElse(0d);
            int maxSources = rows.stream().mapToInt(Carried::sources).max().orElse(1);
            boolean lead = rows.stream().anyMatch(Carried::lead);
            boolean highlight = rows.stream().anyMatch(Carried::highlight);
            int coveredDays = (int) rows.stream().map(Carried::key).distinct().count();
            double rank = maxScore + 5d * Math.log(maxSources + 1d) / Math.log(2d)
                    + (lead ? 6d : 0d) + (highlight ? 3d : 0d)
                    + 4d * Math.max(0, coveredDays - 1);
            ranked.add(new PeriodEntry(item, rank,
                    item.getFactPublicId() == null ? "a:" + item.getArticleId()
                            : item.getFactPublicId()));
        }
        ranked.sort(Comparator.comparingDouble(PeriodEntry::rank).reversed()
                .thenComparing(row -> row.factKey()));
        int limit = kind == ReportKind.WEEKLY ? WEEKLY_EVENTS : MONTHLY_EVENTS;
        return ranked.size() <= limit ? List.copyOf(ranked) : List.copyOf(ranked.subList(0, limit));
    }

    private String periodPrompt(ReportKind kind, String startDate, String endDate,
                                List<PeriodGroup> groups) {
        List<String> introduced = groups.stream()
                .filter(group -> group.items().size() >= INTRO_EVENTS)
                .map(PeriodGroup::label).toList();
        String sections = introduced.isEmpty()
                ? industry.prompt("report-period-no-sections")
                : industry.renderPrompt("report-period-sections", Map.of(
                "columns", String.join("", introduced.stream().map(name -> "「" + name + "」").toList())));
        String example = introduced.isEmpty()
                ? "{}" : "{\"" + introduced.get(0) + "\": \"...\"}";
        boolean weekly = kind == ReportKind.WEEKLY;
        Map<String, String> variables = new LinkedHashMap<>();
        variables.put("kindName", weekly ? "周报" : "月报");
        variables.put("span", weekly ? "一周" : "个月");
        variables.put("sentences", weekly ? "三句话" : "三到四句话");
        variables.put("chars", weekly ? "160" : "240");
        variables.put("sections", sections);
        variables.put("sectionsExample", example);
        return industry.renderPrompt("report-period", variables);
    }

    private String periodUser(String startDate, String endDate, List<PeriodGroup> groups) {
        StringBuilder out = new StringBuilder("本期：").append(startDate).append(" 至 ").append(endDate).append("\n");
        for (PeriodGroup group : groups) {
            out.append("【").append(group.label()).append("】\n");
            for (PeriodEntry item : group.items()) {
                String summary = truncate(item.item().getSummary(), 140);
                out.append("- ").append(item.item().getTitle()).append("｜").append(summary).append("\n");
            }
        }
        return out.toString().trim();
    }

    private List<PeriodGroup> groups(List<PeriodEntry> top) {
        Map<String, PeriodGroup> byKey = new LinkedHashMap<>();
        for (SectionDef section : sectionDefs()) {
            List<PeriodEntry> items = top.stream()
                    .filter(item -> section.key().equals(sectionKeyOf(item.item().getCategory())))
                    .toList();
            if (!items.isEmpty()) {
                byKey.put(section.key(), new PeriodGroup(section.key(), section.label(), items));
            }
        }
        return List.copyOf(byKey.values());
    }

    private List<SectionDef> sectionDefs() {
        Map<String, SectionDef> seen = new LinkedHashMap<>();
        for (HotspotIndustryPack.Category category : industry.getCategories()) {
            String label = category.getSection() == null || category.getSection().isBlank()
                    ? "行业动态" : category.getSection();
            seen.putIfAbsent(label, new SectionDef(category.getKey(), label));
        }
        if (seen.isEmpty()) {
            return List.of(new SectionDef("industry", "行业动态"));
        }
        return List.copyOf(seen.values());
    }

    private String sectionKeyOf(String categoryKey) {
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

    private String corpus(String startDate, String endDate, List<PeriodEntry> top) {
        StringBuilder out = new StringBuilder(startDate).append(' ').append(endDate).append('\n');
        for (PeriodEntry row : top) {
            out.append(row.item().getTitle()).append(' ')
                    .append(nullToEmpty(row.item().getSummary())).append('\n');
        }
        return out.toString();
    }

    private String usable(String text, int max, String corpus) {
        if (text == null) {
            return null;
        }
        String fit = fitted(text, max);
        return fit != null && grounded(fit, corpus) ? fit : null;
    }

    public String fitted(String text, int max) {
        if (text == null) {
            return null;
        }
        Matcher matcher = SENTENCE_PATTERN.matcher(text.trim());
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String sentence = matcher.group();
            if (sentence.isEmpty()) {
                continue;
            }
            if (charCount(out.toString() + sentence) > max) {
                break;
            }
            out.append(sentence);
        }
        String value = out.toString().trim();
        return value.isEmpty() ? null : value;
    }

    public boolean grounded(String text, String corpus) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String known = corpus == null ? "" : corpus.toLowerCase(Locale.ROOT);
        List<List<String>> companyNames = companyNames();
        List<List<String>> companies = companyNames.stream()
                .filter(names -> names.stream().anyMatch(known::contains)).toList();
        Set<String> plain = plainTerms();
        List<String> words = new ArrayList<>();
        Matcher wordMatcher = WORD_PATTERN.matcher(text);
        while (wordMatcher.find()) {
            String word = wordMatcher.group().replaceAll("[.+-]+$", "");
            if (!word.isEmpty() && word.matches(".*[A-Z0-9].*")) {
                words.add(word);
            }
        }
        List<String> figures = new ArrayList<>();
        Matcher figureMatcher = FIGURE_PATTERN.matcher(text);
        while (figureMatcher.find()) {
            String figure = figureMatcher.group();
            if (figure.length() >= 3 || figure.contains(".") || figure.contains("%")) {
                figures.add(figure);
            }
        }
        String lower = text.toLowerCase(Locale.ROOT);
        List<List<String>> mentioned = companyNames.stream()
                .filter(names -> names.stream().anyMatch(name -> HAN_PATTERN.matcher(name).find()
                        && lower.contains(name)))
                .toList();
        for (String word : words) {
            String lowerWord = word.toLowerCase(Locale.ROOT);
            boolean named = plain.contains(lowerWord)
                    || known.contains(lowerWord)
                    || companies.stream().anyMatch(names -> names.contains(lowerWord));
            if (!named) {
                return false;
            }
        }
        for (String figure : figures) {
            if (!known.contains(figure)) {
                return false;
            }
        }
        for (List<String> names : mentioned) {
            if (!companies.contains(names)) {
                return false;
            }
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    private Set<String> plainTerms() {
        Set<String> out = new LinkedHashSet<>();
        Object raw = industry.getRaw().get("plainTerms");
        if (raw instanceof List<?> list) {
            for (Object value : list) {
                if (value != null) {
                    out.add(String.valueOf(value).toLowerCase(Locale.ROOT));
                }
            }
        }
        out.add(siteName.toLowerCase(Locale.ROOT));
        return out;
    }

    private List<List<String>> companyNames() {
        List<List<String>> out = new ArrayList<>();
        for (TaxonomyEntity entity : industry.getEntities()) {
            List<String> names = new ArrayList<>();
            if (entity.getName() != null && !entity.getName().isBlank()) {
                names.add(entity.getName().toLowerCase(Locale.ROOT));
            }
            if (entity.getAliases() != null) {
                for (String alias : entity.getAliases()) {
                    if (alias != null && !alias.isBlank()) {
                        names.add(alias.toLowerCase(Locale.ROOT));
                    }
                }
            }
            if (!names.isEmpty()) {
                out.add(List.copyOf(new LinkedHashSet<>(names)));
            }
        }
        return out;
    }

    private Map<String, Object> entryMap(HotspotReportItem item) {
        boolean official = item.isFirstParty() || item.getSourceTier() == Tier.T1;
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("itemId", item.getArticleId());
        map.put("factId", item.getFactPublicId());
        map.put("storyPublicId", item.getStoryPublicId());
        map.put("title", item.getTitle());
        map.put("summary", nullToEmpty(item.getSummary()));
        map.put("sourceName", item.getSourceName());
        map.put("sourceUrl", item.getUrl());
        map.put("sourceId", item.getSourceId());
        map.put("firstParty", item.isFirstParty());
        map.put("official", official);
        map.put("role", roleOf(item.getSourceKind(), official));
        map.put("score", item.getScore() == null ? null : item.getScore().doubleValue());
        map.put("publishedAt", timeOf(item) == null ? null : timeOf(item).toString());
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

    private String firstDailyKey() {
        List<String> keys = reports.listKeys(ReportKind.DAILY);
        if (keys == null || keys.isEmpty()) {
            return null;
        }
        return keys.get(keys.size() - 1);
    }

    private String reportVersion() {
        return industry.promptVersion("report-period") + "+"
                + industry.promptVersion("report-period-sections") + "+"
                + industry.promptVersion("report-period-no-sections");
    }

    private static int entriesOf(Object content) {
        JSONObject json = HotspotJson.payload(content);
        JSONArray order = json.getJSONArray("storyOrder");
        if (order != null) {
            return order.size();
        }
        JSONObject metrics = json.getJSONObject("metrics");
        return metrics == null ? 0 : metrics.getIntValue("totalStories");
    }

    private static int authority(HotspotReportItem item) {
        if (item == null) {
            return 3;
        }
        if (item.getSourceTier() == Tier.T1) {
            return 0;
        }
        if (item.isFirstParty()) {
            return 1;
        }
        return switch (item.getSourceTier() == null ? Tier.T2 : item.getSourceTier()) {
            case T1_5 -> 2;
            case T2 -> 3;
            case EXCLUDE_MP -> 4;
            default -> 3;
        };
    }

    private static double scoreOf(HotspotReportItem item) {
        return item == null || item.getScore() == null ? 0d : item.getScore().doubleValue();
    }

    private static Instant timeOf(HotspotReportItem item) {
        if (item.getTimelineAt() != null) {
            return item.getTimelineAt();
        }
        return item.getPublishedAt();
    }

    private static String dayBefore(String date) {
        return LocalDate.parse(date).minusDays(1).toString();
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static int charCount(String value) {
        return value.codePointCount(0, value.length());
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private record Carried(String itemId, String key, int sources, boolean lead, boolean highlight) {
    }

    private record PeriodEntry(HotspotReportItem item, double rank, String factKey) {
    }

    private record PeriodGroup(String key, String label, List<PeriodEntry> items) {
    }

    private record SectionDef(String key, String label) {
    }

    @Value
    @Builder
    public static class PeriodResult {
        String key;
        int entries;
    }
}
