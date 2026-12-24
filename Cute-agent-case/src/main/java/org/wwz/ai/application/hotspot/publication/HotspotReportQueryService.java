package org.wwz.ai.application.hotspot.publication;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Service;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.LatestTopicItem;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ReportCitation;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ReportCover;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ReportDetail;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ReportIndexEntry;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ReportIndexResponse;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ReportLatestPage;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ReportLead;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ReportNavigationEntry;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ReportNavigationResponse;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ReportSection;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.application.hotspot.support.HotspotTime;
import org.wwz.ai.domain.hotspot.model.Report;
import org.wwz.ai.domain.hotspot.policy.ReportCalendar;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.ReportKind;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 站点报告查询：只读已生成的日报/周报/月报，并过滤已撤回引用。
 */
@Service
public class HotspotReportQueryService {

    private static final int INDEX_LIMIT = 180;

    private final HotspotPublicQueryRepository repository;
    private final HotspotProperties properties;

    public HotspotReportQueryService(HotspotPublicQueryRepository repository,
                                     HotspotProperties properties) {
        this.repository = repository;
        this.properties = properties;
    }

    public ReportIndexResponse index(String kindParam) {
        ReportKind kind = parseKind(kindParam);
        List<Report> reports = repository.listReports(kind, INDEX_LIMIT);
        List<ReportIndexEntry> items = new ArrayList<>();
        for (int i = 0; i < reports.size(); i++) {
            Report report = reports.get(i);
            JSONObject content = contentOf(report);
            items.add(new ReportIndexEntry(
                    report.getKey(),
                    issueNumber(report, i, reports.size()),
                    titleOf(kind, report, content),
                    citationCount(kind, content)));
        }
        return new ReportIndexResponse(kind.value(), List.copyOf(items));
    }

    public ReportLatestPage latestPage(String kindParam) {
        ReportKind kind = parseKind(kindParam);
        List<Report> reports = repository.listReports(kind, INDEX_LIMIT);
        List<ReportNavigationEntry> index = new ArrayList<>();
        for (int i = 0; i < reports.size(); i++) {
            Report report = reports.get(i);
            JSONObject content = contentOf(report);
            index.add(new ReportNavigationEntry(
                    report.getKey(), issueNumber(report, i, reports.size()),
                    titleOf(kind, report, content), citationCount(kind, content)));
        }
        ReportDetail detail = reports.isEmpty() ? null
                : detail(kind.value(), reports.get(0).getKey());
        return new ReportLatestPage(List.copyOf(index), detail);
    }

    public ReportNavigationResponse navigation(String kindParam, String key) {
        ReportKind kind = parseKind(kindParam);
        requireValidKey(kind, key);
        if (repository.findReport(kind, key).isEmpty()) {
            throw new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                    "report not found");
        }
        return new ReportNavigationResponse(navigationEntries(kind));
    }

    public ReportNavigationResponse month(String month) {
        if (ReportCalendar.monthRange(month) == null) {
            throw new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                    "month not found");
        }
        List<Report> reports = repository.listReports(ReportKind.DAILY, INDEX_LIMIT);
        List<ReportNavigationEntry> items = new ArrayList<>();
        for (int i = 0; i < reports.size(); i++) {
            Report report = reports.get(i);
            if (report.getKey() == null || !report.getKey().startsWith(month + "-")) {
                continue;
            }
            JSONObject content = contentOf(report);
            items.add(new ReportNavigationEntry(
                    report.getKey(), issueNumber(report, i, reports.size()),
                    titleOf(ReportKind.DAILY, report, content),
                    citationCount(ReportKind.DAILY, content)));
        }
        return new ReportNavigationResponse(List.copyOf(items));
    }

    public ReportDetail detail(String kindParam, String key) {
        ReportKind kind = parseKind(kindParam);
        requireValidKey(kind, key);
        Report report = repository.findReport(kind, key).orElseThrow(
                () -> new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                        "report not found"));
        JSONObject content = contentOf(report);
        Instant now = Instant.now();
        List<String> citedIds = citedIds(kind, content);
        Map<String, PublicItem> current = new LinkedHashMap<>();
        if (!citedIds.isEmpty()) {
            for (PublicItem item : repository.findItemsByIds(citedIds)) {
                current.put(item.getArticleId(), item);
            }
        }
        List<ReportCitation> highlights = citationsOf(content.get("highlights"),
                current, now, false);
        List<ReportSection> sections = new ArrayList<>();
        if (kind == ReportKind.DAILY) {
            for (Object raw : array(content.get("sections"))) {
                if (!(raw instanceof JSONObject section)) {
                    continue;
                }
                sections.add(new ReportSection(
                        section.getString("key"),
                        section.getString("label"),
                        section.getString("summary"),
                        citationsOf(section.get("items"), current, now, true)));
            }
        } else {
            for (Object raw : array(content.get("themes"))) {
                if (!(raw instanceof JSONObject theme)) {
                    continue;
                }
                String label = theme.getString("heading");
                if (label == null) {
                    label = theme.getString("label");
                }
                sections.add(new ReportSection(null, label, theme.getString("summary"),
                        citationsOf(theme.get("storyRefs"), current, now, true)));
            }
        }
        List<ReportCitation> flashes = citationsOf(content.get("flashes"), current, now, true);
        String leadItemId = content.getString("leadItemId");
        ReportLead lead = leadOf(content, leadItemId, current, now);
        ReportCover cover = coverOf(highlights, sections, flashes, current);
        int readingMinutes = Math.max(1, readingLength(highlights, sections, flashes,
                content.getString("overview")) / 400);
        List<Report> siblings = repository.listReports(kind, INDEX_LIMIT);
        String prev = null;
        String next = null;
        for (int i = 0; i < siblings.size(); i++) {
            if (key.equals(siblings.get(i).getKey())) {
                if (i + 1 < siblings.size()) {
                    prev = siblings.get(i + 1).getKey();
                }
                if (i - 1 >= 0) {
                    next = siblings.get(i - 1).getKey();
                }
                break;
            }
        }
        int issueNumber = report.getIssueNumber() != null ? report.getIssueNumber()
                : fallbackIssueNumber(siblings, key);
        return new ReportDetail(
                kind.value(), report.getKey(), issueNumber,
                titleOf(kind, report, content),
                HotspotTime.format(report.getGeneratedAt()),
                HotspotTime.format(windowStart(kind, report)),
                HotspotTime.format(windowEnd(kind, report)),
                lead,
                leadItemId != null && isAvailable(current.get(leadItemId), now)
                        ? leadItemId : null,
                content.getString("overview"),
                highlights, sections, flashes, cover,
                metricsOf(content.get("metrics")),
                readingMinutes, prev, next, List.of());
    }

    private List<ReportNavigationEntry> navigationEntries(ReportKind kind) {
        List<Report> reports = repository.listReports(kind, INDEX_LIMIT);
        List<ReportNavigationEntry> out = new ArrayList<>();
        for (int i = 0; i < reports.size(); i++) {
            Report report = reports.get(i);
            JSONObject content = contentOf(report);
            out.add(new ReportNavigationEntry(
                    report.getKey(), issueNumber(report, i, reports.size()),
                    titleOf(kind, report, content), citationCount(kind, content)));
        }
        return List.copyOf(out);
    }

    private List<String> citedIds(ReportKind kind, JSONObject content) {
        Set<String> ids = new LinkedHashSet<>();
        addId(ids, content.getString("leadItemId"));
        addCitationIds(ids, content.get("highlights"));
        addCitationIds(ids, content.get("flashes"));
        if (kind == ReportKind.DAILY) {
            for (Object raw : array(content.get("sections"))) {
                if (raw instanceof JSONObject section) {
                    addCitationIds(ids, section.get("items"));
                }
            }
        } else {
            for (Object raw : array(content.get("themes"))) {
                if (raw instanceof JSONObject theme) {
                    addCitationIds(ids, theme.get("storyRefs"));
                }
            }
        }
        return List.copyOf(ids);
    }

    private static void addCitationIds(Set<String> ids, Object value) {
        for (Object raw : array(value)) {
            if (raw instanceof JSONObject entry) {
                addId(ids, entry.getString("itemId"));
            } else if (raw instanceof String text) {
                addId(ids, text);
            }
        }
    }

    private static void addId(Set<String> ids, String id) {
        if (id != null && !id.isBlank()) {
            ids.add(id);
        }
    }

    private List<ReportCitation> citationsOf(Object value, Map<String, PublicItem> current,
                                             Instant now, boolean includeUrl) {
        List<ReportCitation> out = new ArrayList<>();
        for (Object raw : array(value)) {
            String itemId = raw instanceof JSONObject entry ? entry.getString("itemId")
                    : raw == null ? null : String.valueOf(raw);
            if (itemId == null || itemId.isBlank()) {
                continue;
            }
            JSONObject stored = raw instanceof JSONObject entry ? entry : new JSONObject();
            ReportCitation citation = citation(itemId, stored, current, now, includeUrl);
            if (citation != null) {
                out.add(citation);
            }
        }
        return List.copyOf(out);
    }

    private ReportCitation citation(String itemId, JSONObject stored,
                                    Map<String, PublicItem> current, Instant now,
                                    boolean includeUrl) {
        PublicItem p = current.get(itemId);
        boolean available = isAvailable(p, now);
        String title = available ? p.getTitle() : stored.getString("title");
        if (title == null && p != null) {
            title = p.getTitle();
        }
        String summary = available ? p.getSummary() : null;
        String sourceId = p == null ? null : p.getSourceId();
        String sourceName = p == null ? stored.getString("sourceName") : p.getSourceName();
        String sourceUrl = p == null ? stored.getString("url") : p.getUrl();
        String publishedAt = p == null ? stored.getString("publishedAt")
                : HotspotTime.format(reportTime(p));
        boolean firstParty = p != null && (p.isFirstParty()
                || "T1".equalsIgnoreCase(p.getSourceTier()));
        String storyId = p == null ? null : p.getStoryPublicId();
        return new ReportCitation(
                itemId, title, summary, sourceId, sourceName,
                includeUrl ? sourceUrl : null, null, firstParty, publishedAt,
                available, null, storyId);
    }

    private ReportLead leadOf(JSONObject content, String leadItemId,
                              Map<String, PublicItem> current, Instant now) {
        JSONObject written = content.getJSONObject("lead");
        PublicItem p = leadItemId == null ? null : current.get(leadItemId);
        if (p != null && isAvailable(p, now)) {
            String paragraph = written == null ? p.getSummary()
                    : written.getString("leadParagraph");
            return new ReportLead(p.getTitle(), paragraph);
        }
        if (written != null) {
            return new ReportLead(written.getString("title"),
                    written.getString("leadParagraph"));
        }
        return null;
    }

    private ReportCover coverOf(List<ReportCitation> highlights, List<ReportSection> sections,
                                List<ReportCitation> flashes, Map<String, PublicItem> current) {
        List<ReportCitation> candidates = new ArrayList<>(highlights);
        for (ReportSection section : sections) {
            candidates.addAll(section.items());
        }
        candidates.addAll(flashes);
        for (ReportCitation citation : candidates) {
            if (!citation.available() || citation.itemId() == null) {
                continue;
            }
            PublicItem p = current.get(citation.itemId());
            if (p != null && p.getCover() != null && !p.getCover().isBlank()) {
                return new ReportCover(p.getCover(), null, null, null);
            }
        }
        return null;
    }

    private static int readingLength(List<ReportCitation> highlights,
                                     List<ReportSection> sections,
                                     List<ReportCitation> flashes, String overview) {
        int length = overview == null ? 0 : overview.length();
        for (ReportCitation citation : highlights) {
            length += citation.title() == null ? 0 : citation.title().length();
            length += citation.summary() == null ? 0 : citation.summary().length();
        }
        for (ReportSection section : sections) {
            for (ReportCitation citation : section.items()) {
                length += citation.summary() == null ? 0 : citation.summary().length();
            }
        }
        for (ReportCitation citation : flashes) {
            length += citation.title() == null ? 0 : citation.title().length();
        }
        return length;
    }

    private static boolean isAvailable(PublicItem p, Instant now) {
        if (p == null || !p.isEligible()) {
            return false;
        }
        if (!"public".equals(p.getVisibility()) && !"summary-only".equals(p.getVisibility())) {
            return false;
        }
        return p.getVisibleAfter() == null || !p.getVisibleAfter().isAfter(now);
    }

    private static Instant reportTime(PublicItem item) {
        if (item.getPublishedAt() != null) {
            return item.getPublishedAt();
        }
        if (item.getTimelineAt() != null) {
            return item.getTimelineAt();
        }
        return item.getDiscoveredAt();
    }

    private int issueNumber(Report report, int index, int size) {
        return report.getIssueNumber() != null ? report.getIssueNumber() : size - index;
    }

    private int fallbackIssueNumber(List<Report> reports, String key) {
        for (int i = 0; i < reports.size(); i++) {
            if (key.equals(reports.get(i).getKey())) {
                return reports.size() - i;
            }
        }
        return 1;
    }

    private static String titleOf(ReportKind kind, Report report, JSONObject content) {
        if (kind == ReportKind.DAILY) {
            JSONObject lead = content.getJSONObject("lead");
            if (lead != null && lead.getString("title") != null) {
                return lead.getString("title");
            }
        }
        if (content.getString("headline") != null) {
            return content.getString("headline");
        }
        return content.getString("title") != null ? content.getString("title") : report.getKey();
    }

    private static int citationCount(ReportKind kind, JSONObject content) {
        int count = 0;
        if (kind == ReportKind.DAILY) {
            for (Object raw : array(content.get("sections"))) {
                if (raw instanceof JSONObject section) {
                    count += array(section.get("items")).size();
                }
            }
        } else {
            for (Object raw : array(content.get("themes"))) {
                if (raw instanceof JSONObject theme) {
                    count += array(theme.get("storyRefs")).size();
                }
            }
        }
        return count;
    }

    private static Map<String, Integer> metricsOf(Object value) {
        if (!(value instanceof JSONObject metrics)) {
            return Map.of();
        }
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : metrics.entrySet()) {
            if (entry.getValue() instanceof Number number) {
                out.put(entry.getKey(), number.intValue());
            }
        }
        return out;
    }

    private static JSONObject contentOf(Report report) {
        Object content = report.getContent();
        if (content instanceof JSONObject json) {
            return json;
        }
        if (content instanceof String text && !text.isBlank()) {
            return JSONObject.parseObject(text);
        }
        return new JSONObject();
    }

    private static Instant windowStart(ReportKind kind, Report report) {
        if (report.getWindowStart() != null) {
            return report.getWindowStart();
        }
        Instant anchor = report.getGeneratedAt() == null ? Instant.now() : report.getGeneratedAt();
        if (kind == ReportKind.DAILY && HotspotTime.isRealDate(report.getKey())) {
            return ReportCalendar.beijingAt(report.getKey(), 0, 0);
        }
        return ReportCalendar.windowStart(kind, anchor);
    }

    private static Instant windowEnd(ReportKind kind, Report report) {
        if (report.getWindowEnd() != null) {
            return report.getWindowEnd();
        }
        Instant start = windowStart(kind, report);
        return ReportCalendar.windowEnd(kind, start);
    }

    private static ReportKind parseKind(String value) {
        if (value == null) {
            throw notFound();
        }
        for (ReportKind kind : ReportKind.values()) {
            if (kind.value().equalsIgnoreCase(value)) {
                return kind;
            }
        }
        throw notFound();
    }

    private static void requireValidKey(ReportKind kind, String key) {
        boolean valid = switch (kind) {
            case DAILY -> HotspotTime.isRealDate(key);
            case WEEKLY -> ReportCalendar.isoWeekRange(key) != null;
            case MONTHLY -> ReportCalendar.monthRange(key) != null;
        };
        if (!valid) {
            throw notFound();
        }
    }

    private static HotspotPublicException notFound() {
        return new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                "report not found");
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
