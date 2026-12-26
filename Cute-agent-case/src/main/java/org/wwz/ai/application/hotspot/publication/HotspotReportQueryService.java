package org.wwz.ai.application.hotspot.publication;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Service;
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
import org.wwz.ai.application.hotspot.support.HotspotPublicText;
import org.wwz.ai.application.hotspot.support.HotspotTime;
import org.wwz.ai.domain.hotspot.model.Report;
import org.wwz.ai.domain.hotspot.policy.ReportCalendar;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.ReportNeighbors;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.ReportKind;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 站点报告查询：对齐 AIHOT 的报告投影、引用可用性、头条替换与归档导航。
 */
@Service
public class HotspotReportQueryService {

    private static final int REPORT_INDEX_LIMIT = 400;

    private final HotspotPublicQueryRepository repository;
    private final HotspotProperties properties;
    private final HotspotMentions mentions;

    public HotspotReportQueryService(HotspotPublicQueryRepository repository,
                                     HotspotProperties properties,
                                     HotspotTopicCatalog catalog) {
        this.repository = repository;
        this.properties = properties;
        this.mentions = new HotspotMentions(catalog);
    }

    public ReportIndexResponse index(String kindParam) {
        ReportKind kind = parseKind(kindParam);
        List<Report> reports = repository.listReports(kind, REPORT_INDEX_LIMIT);
        return new ReportIndexResponse(kind.value(),
                indexEntries(repository, properties, kind, reports, Instant.now()));
    }

    public ReportLatestPage latestPage(String kindParam) {
        ReportKind kind = parseKind(kindParam);
        List<Report> reports = repository.listReports(kind, REPORT_INDEX_LIMIT);
        List<ReportIndexEntry> entries = indexEntries(repository, properties, kind,
                reports, Instant.now());
        ReportDetail detail = reports.isEmpty() ? null
                : detail(kind.value(), reports.get(0).getKey());
        String key = detail == null ? "" : detail.key();
        return new ReportLatestPage(navigation(kind, entries, key), detail);
    }

    public ReportNavigationResponse navigation(String kindParam, String key) {
        ReportKind kind = parseKind(kindParam);
        requireValidKey(kind, key);
        if (repository.findReport(kind, key).isEmpty()) {
            throw new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                    "report not found");
        }
        List<Report> reports = repository.listReports(kind, REPORT_INDEX_LIMIT);
        return new ReportNavigationResponse(navigation(kind,
                indexEntries(repository, properties, kind, reports, Instant.now()), key));
    }

    public ReportNavigationResponse month(String month) {
        if (ReportCalendar.monthRange(month) == null) {
            throw new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                    "month not found");
        }
        List<Report> reports = repository.listReports(ReportKind.DAILY, REPORT_INDEX_LIMIT);
        List<ReportNavigationEntry> items = new ArrayList<>();
        for (ReportIndexEntry entry : indexEntries(repository, properties, ReportKind.DAILY,
                reports, Instant.now())) {
            if (entry.key() != null && entry.key().startsWith(month)) {
                items.add(new ReportNavigationEntry(entry.key(), entry.issueNumber(),
                        entry.title(), null));
            }
        }
        return new ReportNavigationResponse(List.copyOf(items));
    }

    static List<ReportIndexEntry> indexEntries(HotspotPublicQueryRepository repository,
                                               HotspotProperties properties, ReportKind kind,
                                               List<Report> reports, Instant now) {
        Set<String> gone = unavailableHeadlineIds(repository, properties, reports, kind, now);
        long total = reports.isEmpty() ? 0L
                : repository.countReportsUpTo(kind, reports.get(0).getKey());
        List<ReportIndexEntry> items = new ArrayList<>();
        for (int i = 0; i < reports.size(); i++) {
            Report report = reports.get(i);
            JSONObject content = contentOf(report);
            LeadInfo lead = issueLead(content, kind, gone, properties);
            items.add(new ReportIndexEntry(
                    report.getKey(),
                    report.getIssueNumber() != null ? report.getIssueNumber()
                            : (int) Math.max(0, total - i),
                    lead == null ? null : lead.title(),
                    entriesOf(content, kind).size()));
        }
        return items;
    }

    private List<ReportNavigationEntry> navigation(ReportKind kind,
                                                   List<ReportIndexEntry> entries, String key) {
        int at = -1;
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).key().equals(key)) {
                at = i;
                break;
            }
        }
        String month = monthPart(key);
        List<ReportNavigationEntry> out = new ArrayList<>();
        for (int n = 0; n < entries.size(); n++) {
            ReportIndexEntry entry = entries.get(n);
            boolean title = kind != ReportKind.DAILY
                    || monthPart(entry.key()).equals(month) || n < 3 || Math.abs(n - at) <= 1;
            out.add(new ReportNavigationEntry(entry.key(), entry.issueNumber(),
                    title ? entry.title() : null, null));
        }
        return List.copyOf(out);
    }

    private static String monthPart(String key) {
        if (key == null) {
            return "";
        }
        return key.length() <= 7 ? key : key.substring(0, 7);
    }

    public ReportDetail detail(String kindParam, String key) {
        ReportKind kind = parseKind(kindParam);
        requireValidKey(kind, key);
        Report report = repository.findReport(kind, key).orElseThrow(
                () -> new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                        "report not found"));
        JSONObject content = contentOf(report);
        Instant now = Instant.now();
        Map<String, Availability> avail = issueAvailability(repository, content, now);
        Set<String> gone = goneIn(avail);
        Shown shown = issueAsShown(kind, content, avail, gone, now);
        String overview = periodOverview(content, kind, gone, properties);
        ReportLead lead = buildLead(kind, content, shown, overview);
        ReportCover cover = null;
        ReportCitation leadItem = shown.leadItem();
        if (leadItem != null && leadItem.available() && leadItem.itemId() != null) {
            Picture picture = leadCover(leadItem.itemId(), now);
            if (picture != null) {
                boolean caption = kind != ReportKind.DAILY
                        && nonBlank(content.getString("leadItemId")) == null;
                cover = new ReportCover(picture.url(), picture.srcSet(),
                        picture.width(), picture.height(),
                        caption ? leadItem.title() : null);
            }
        }
        int readingMinutes = readingMinutes(content, shown);
        Map<String, Integer> metrics = metricsOf(content, kind, avail, shown);
        ReportNeighbors neighbors = repository.findReportNeighbors(kind, key);
        int issueNumber = report.getIssueNumber() != null ? report.getIssueNumber()
                : (int) repository.countReportsUpTo(kind, key);
        List<String> mentionTexts = new ArrayList<>();
        mentionTexts.add(lead == null ? null : lead.leadParagraph());
        mentionTexts.add(overview);
        for (ReportSection section : shown.sections()) {
            mentionTexts.add(section.summary());
            for (ReportCitation citation : section.items()) {
                mentionTexts.add(citation.summary());
            }
        }
        return new ReportDetail(
                kind.value(), report.getKey(), issueNumber,
                reportTitle(kind, report.getKey(), content, shown),
                HotspotTime.format(report.getGeneratedAt()),
                HotspotTime.format(windowStart(kind, report)),
                HotspotTime.format(windowEnd(kind, report)),
                lead, shown.leadItemId(), overview,
                shown.highlights(), shown.sections(), shown.flashes(), cover,
                metrics, readingMinutes, neighbors.prev(), neighbors.next(),
                mentions.mentionsIn(mentionTexts));
    }

    private ReportLead buildLead(ReportKind kind, JSONObject content, Shown shown,
                                 String overview) {
        if (shown.hasCitedLead()) {
            if (shown.named() == null) {
                return null;
            }
            String paragraph = kind == ReportKind.DAILY
                    ? shown.named().leadParagraph() : overview;
            return new ReportLead(shown.named().title(), paragraph == null ? "" : paragraph);
        }
        JSONObject raw = content.getJSONObject("lead");
        if (kind == ReportKind.DAILY) {
            return raw == null ? null
                    : new ReportLead(raw.getString("title"), raw.getString("leadParagraph"));
        }
        String headline = periodicHeadline(content, properties);
        if (raw != null) {
            return new ReportLead(raw.getString("title"), overview == null ? "" : overview);
        }
        return headline == null ? null
                : new ReportLead(headline, overview == null ? "" : overview);
    }

    private String reportTitle(ReportKind kind, String key, JSONObject content, Shown shown) {
        if (kind == ReportKind.DAILY) {
            return withSubject("日报") + " · " + key;
        }
        String defaultTitle = properties.getSiteName()
                + (kind == ReportKind.WEEKLY ? " 周报" : " 月报") + " · " + key;
        String headline = periodicHeadline(content, properties);
        String title = content.getString("title");
        if (shown.hasCitedLead() && title != null && title.equals(headline)) {
            return shown.named() == null || shown.named().title() == null
                    ? defaultTitle : shown.named().title();
        }
        return title == null ? defaultTitle : title;
    }

    private String withSubject(String noun) {
        String subject = properties.getSubject() == null || properties.getSubject().isBlank()
                ? "AI" : properties.getSubject();
        return subject.matches(".*[A-Za-z0-9]$") ? subject + " " + noun : subject + noun;
    }

    private Picture leadCover(String itemId, Instant now) {
        PublicItem item = null;
        for (PublicItem row : repository.findItemsByIds(List.of(itemId))) {
            if (itemId.equals(row.getArticleId())) {
                item = row;
                break;
            }
        }
        if (item == null) {
            return null;
        }
        List<PublicItem> candidates = new ArrayList<>();
        if (item.getStoryId() != null) {
            candidates.addAll(repository.listStoryCoverCandidates(item.getStoryId(), itemId, now));
        }
        if (candidates.stream().noneMatch(row -> itemId.equals(row.getArticleId()))) {
            candidates.add(item);
        }
        candidates.removeIf(row -> !listed(row, now) || "summary".equals(row.getBodyMode()));
        candidates.sort(Comparator
                .comparing((PublicItem row) -> !itemId.equals(row.getArticleId()))
                .thenComparing(row -> !row.isFirstParty())
                .thenComparing(row -> row.getScore() == null ? BigDecimal.ZERO : row.getScore(),
                        Comparator.reverseOrder())
                .thenComparing(PublicItem::getArticleId));
        for (PublicItem candidate : candidates) {
            Picture picture = usablePicture(candidate);
            if (picture == null) {
                continue;
            }
            String url = HotspotMediaUrls.proxied(picture.url(), "full", properties, now);
            if (url == null) {
                continue;
            }
            return new Picture(url,
                    HotspotMediaUrls.srcSet(picture.url(), "hero", properties, now),
                    picture.width(), picture.height());
        }
        return null;
    }

    private static Picture usablePicture(PublicItem item) {
        HotspotMediaUrls.Image image = HotspotMediaUrls.usableImage(item);
        return image == null ? null
                : new Picture(image.url(), null, image.width(), image.height());
    }

    private static Map<String, Integer> metricsOf(JSONObject content, ReportKind kind,
                                                  Map<String, Availability> avail, Shown shown) {
        Map<String, Integer> out = new LinkedHashMap<>();
        JSONObject raw = content.getJSONObject("metrics");
        if (raw == null) {
            return out;
        }
        for (Map.Entry<String, Object> entry : raw.entrySet()) {
            if (entry.getValue() instanceof Number number) {
                out.put(entry.getKey(), number.intValue());
            }
        }
        if (raw.containsKey("firstPartyEvents")) {
            out.put("firstPartyEvents", (int) shown.all().stream()
                    .filter(ReportCitation::firstParty).count());
        }
        if (raw.containsKey("sourcesCount")) {
            out.put("sourcesCount", citedSources(content, kind, avail));
        }
        return out;
    }

    private static int citedSources(JSONObject content, ReportKind kind,
                                    Map<String, Availability> avail) {
        Set<String> sources = new LinkedHashSet<>();
        for (JSONObject entry : entriesOf(content, kind)) {
            if (!stillPublic(entry, avail)) {
                continue;
            }
            addSource(sources, entry, avail);
            for (JSONObject related : objectList(entry.get("related"))) {
                if (stillPublic(related, avail)) {
                    addSource(sources, related, avail);
                }
            }
        }
        return sources.size();
    }

    private static void addSource(Set<String> sources, JSONObject raw,
                                  Map<String, Availability> avail) {
        String id = nonBlank(raw.getString("itemId"));
        Availability a = id == null ? null : avail.get(id);
        String sourceId = a != null && a.sourceId() != null ? a.sourceId()
                : nonBlank(raw.getString("sourceId"));
        if (sourceId != null) {
            sources.add(sourceId);
        }
    }

    private static int readingMinutes(JSONObject content, Shown shown) {
        StringBuilder text = new StringBuilder();
        JSONObject lead = content.getJSONObject("lead");
        if (lead != null && lead.getString("leadParagraph") != null) {
            text.append(lead.getString("leadParagraph"));
        }
        if (content.getString("overview") != null) {
            text.append(content.getString("overview"));
        }
        for (ReportCitation citation : shown.all()) {
            text.append(citation.title() == null ? "" : citation.title());
            text.append(citation.summary() == null ? "" : citation.summary());
            if (citation.related() != null) {
                for (ReportCitation related : citation.related()) {
                    text.append(related.title() == null ? "" : related.title());
                }
            }
        }
        int chars = text.codePointCount(0, text.length());
        return Math.max(1, (int) Math.floor(chars / 450.0 + 0.5));
    }

    static Map<String, Availability> issueAvailability(
            HotspotPublicQueryRepository repository, JSONObject content, Instant now) {
        Set<String> ids = new LinkedHashSet<>();
        for (JSONObject raw : issueObjects(content)) {
            addId(ids, raw.getString("itemId"));
            for (JSONObject related : objectList(raw.get("related"))) {
                addId(ids, related.getString("itemId"));
            }
        }
        Map<String, Availability> out = new LinkedHashMap<>();
        if (ids.isEmpty()) {
            return out;
        }
        for (PublicItem item : repository.findItemsByIds(new ArrayList<>(ids))) {
            out.put(item.getArticleId(), new Availability(
                    listed(item, now), item.getSummary(),
                    "T1".equalsIgnoreCase(item.getSourceTier()),
                    item.getSourceId(), item.getSourceName(), item.getSourceIcon(),
                    item.getPublishedAt() != null ? item.getPublishedAt() : item.getDiscoveredAt(),
                    item.getStoryPublicId()));
        }
        return out;
    }

    static List<JSONObject> issueObjects(JSONObject content) {
        List<JSONObject> out = new ArrayList<>();
        for (Object rawSection : array(content.get("sections"))) {
            if (rawSection instanceof JSONObject section) {
                out.addAll(objectList(section.get("items")));
            }
        }
        out.addAll(objectList(content.get("flashes")));
        for (Object rawTheme : array(content.get("themes"))) {
            if (rawTheme instanceof JSONObject theme) {
                out.addAll(objectList(theme.get("storyRefs")));
            }
        }
        out.addAll(objectList(content.get("picks")));
        return out;
    }

    static boolean listed(PublicItem item, Instant now) {
        return "public".equals(item.getVisibility()) && item.isEligible()
                && (!item.isSelected() || (item.getVisibleAfter() != null
                && !item.getVisibleAfter().isAfter(now)));
    }

    static Set<String> unavailableHeadlineIds(HotspotPublicQueryRepository repository,
                                              HotspotProperties properties,
                                              List<Report> reports, ReportKind kind,
                                              Instant now) {
        List<List<JSONObject>> candidatesList = new ArrayList<>();
        for (Report report : reports) {
            JSONObject content = contentOf(report);
            List<JSONObject> candidates = leadCandidates(content, kind,
                    entriesOf(content, kind), properties);
            if (!candidates.isEmpty()) {
                candidatesList.add(candidates);
            }
        }
        Set<String> gone = new HashSet<>();
        Set<String> checked = new HashSet<>();
        while (true) {
            List<String> ask = new ArrayList<>();
            for (List<JSONObject> items : candidatesList) {
                JSONObject first = null;
                for (JSONObject item : items) {
                    String id = nonBlank(item.getString("itemId"));
                    if (id == null || !gone.contains(id)) {
                        first = item;
                        break;
                    }
                }
                String id = first == null ? null : nonBlank(first.getString("itemId"));
                if (id != null && !checked.contains(id)) {
                    ask.add(id);
                }
            }
            if (ask.isEmpty()) {
                return gone;
            }
            for (String id : unavailableIds(repository, ask, now)) {
                gone.add(id);
            }
            checked.addAll(ask);
        }
    }

    static Set<String> unavailableIds(HotspotPublicQueryRepository repository,
                                      List<String> ids, Instant now) {
        Map<String, PublicItem> found = new HashMap<>();
        for (PublicItem item : repository.findItemsByIds(ids)) {
            found.putIfAbsent(item.getArticleId(), item);
        }
        Set<String> out = new HashSet<>();
        for (PublicItem item : found.values()) {
            if (!listed(item, now)) {
                out.add(item.getArticleId());
            }
        }
        return out;
    }

    private Shown issueAsShown(ReportKind kind, JSONObject content,
                               Map<String, Availability> avail, Set<String> gone,
                               Instant now) {
        List<ReportSection> sections = new ArrayList<>();
        if (kind == ReportKind.DAILY) {
            for (Object rawSection : array(content.get("sections"))) {
                if (!(rawSection instanceof JSONObject section)) {
                    continue;
                }
                sections.add(new ReportSection(
                        section.getString("key"),
                        section.getString("label") == null ? "" : section.getString("label"),
                        null,
                        citationsOf(objectList(section.get("items")), avail, now)));
            }
        } else {
            for (Object rawTheme : array(content.get("themes"))) {
                if (!(rawTheme instanceof JSONObject theme)) {
                    continue;
                }
                String label = theme.getString("heading");
                if (label == null) {
                    label = theme.getString("label");
                }
                sections.add(new ReportSection(null, label == null ? "" : label,
                        sectionSummary(theme, avail),
                        citationsOf(objectList(theme.get("storyRefs")), avail, now)));
            }
        }
        List<ReportCitation> all = new ArrayList<>();
        for (ReportSection section : sections) {
            all.addAll(section.items());
        }
        List<ReportCitation> highlightable = new ArrayList<>(all);
        highlightable.addAll(citationsOf(objectList(content.get("picks")), avail, now));
        List<String> highlightIds = idList(content.get("highlights"));
        List<ReportCitation> highlights = new ArrayList<>();
        if (!highlightIds.isEmpty()) {
            for (String id : highlightIds) {
                for (ReportCitation candidate : highlightable) {
                    if (id.equals(candidate.itemId())) {
                        highlights.add(candidate);
                        break;
                    }
                }
            }
        } else {
            highlights.addAll(all.subList(0, Math.min(3, all.size())));
        }
        List<ReportCitation> flashes = citationsOf(objectList(content.get("flashes")),
                avail, now);
        List<JSONObject> entries = entriesOf(content, kind);
        String citedLead = nonBlank(content.getString("leadItemId"));
        String writtenLead = citedLead == null
                ? writtenLeadId(content, kind, entries, properties) : null;
        boolean hasCitedLead = citedLead != null || writtenLead != null;
        LeadInfo named = hasCitedLead ? issueLead(content, kind, gone, properties) : null;
        ReportCitation leadItem;
        if (hasCitedLead) {
            leadItem = null;
            if (named != null && named.itemId() != null) {
                for (ReportCitation citation : all) {
                    if (named.itemId().equals(citation.itemId())) {
                        leadItem = citation;
                        break;
                    }
                }
            }
        } else if (kind == ReportKind.DAILY) {
            JSONObject lead = content.getJSONObject("lead");
            leadItem = leadItemOf(lead == null ? null : lead.getString("title"),
                    highlights, all);
        } else {
            leadItem = firstAvailable(highlights);
            if (leadItem == null) {
                leadItem = firstAvailable(all);
            }
        }
        String leadItemId = (kind == ReportKind.DAILY || citedLead != null)
                && leadItem != null && leadItem.available() ? leadItem.itemId() : null;
        return new Shown(List.copyOf(sections), List.copyOf(all),
                List.copyOf(highlights), List.copyOf(flashes), gone,
                hasCitedLead, named, leadItem, leadItemId);
    }

    static String sectionSummary(JSONObject section, Map<String, Availability> avail) {
        for (JSONObject ref : objectList(section.get("storyRefs"))) {
            if (!stillPublic(ref, avail)) {
                return null;
            }
        }
        String summary = section.getString("summary");
        return summary == null || summary.isEmpty() ? null : summary;
    }

    private List<ReportCitation> citationsOf(List<JSONObject> rows,
                                             Map<String, Availability> avail, Instant now) {
        List<ReportCitation> out = new ArrayList<>();
        for (JSONObject row : rows) {
            out.add(entryCitation(row, avail, now, properties));
        }
        return List.copyOf(out);
    }

    static ReportCitation entryCitation(JSONObject raw, Map<String, Availability> avail,
                                        Instant now, HotspotProperties properties) {
        ReportCitation citation = citationFrom(raw, avail, now, properties);
        if (!citation.available()) {
            return citation;
        }
        Integer otherSources = null;
        String storyId = null;
        Object rawSources = raw.get("sources");
        if (rawSources instanceof Number number && number.intValue() > 1) {
            otherSources = number.intValue() - 1;
            String id = nonBlank(raw.getString("itemId"));
            Availability a = id == null ? null : avail.get(id);
            storyId = a == null ? null : a.storyId();
        }
        List<ReportCitation> related = new ArrayList<>();
        for (JSONObject row : objectList(raw.get("related"))) {
            if (related.size() >= 4) {
                break;
            }
            related.add(withoutSummary(citationFrom(row, avail, now, properties)));
        }
        String followUp = raw.get("followUp") instanceof String value ? value : null;
        return new ReportCitation(citation.itemId(), citation.title(), citation.summary(),
                citation.sourceId(), citation.sourceName(), citation.sourceUrl(),
                citation.sourceIconUrl(), citation.sourceIconSrcSet(),
                citation.firstParty(), citation.publishedAt(),
                true, otherSources, storyId,
                related.isEmpty() ? null : List.copyOf(related), followUp);
    }

    static ReportCitation citationFrom(JSONObject raw, Map<String, Availability> avail,
                                       Instant now, HotspotProperties properties) {
        String id = nonBlank(raw.getString("itemId"));
        Availability a = id == null ? null : avail.get(id);
        if (!stillPublic(raw, avail)) {
            return new ReportCitation(id, rawTitle(raw), null, null, "", "",
                    null, null, false, null, false, null, null, null, null);
        }
        String summary = citationSummary(raw, a);
        String sourceName = citationSourceName(raw, a);
        String sourceUrl = citationSourceUrl(raw);
        Instant published = citationPublishedAt(raw, a);
        String sourceId = citationSourceId(raw, a);
        boolean firstParty = citationFirstParty(a);
        String icon = a == null || a.sourceIcon() == null ? null
                : HotspotMediaUrls.proxied(a.sourceIcon(), "avatar", properties, now);
        String iconSrcSet = a == null || a.sourceIcon() == null ? null
                : HotspotMediaUrls.srcSet(a.sourceIcon(), "avatar", properties, now);
        return new ReportCitation(id, rawTitle(raw), summary, sourceId,
                HotspotPublicText.publicSourceName(sourceName == null ? "" : sourceName),
                sourceUrl == null ? "" : sourceUrl, icon, iconSrcSet, firstParty,
                HotspotTime.format(published), true, null, null, null, null);
    }

    static String citationSummary(JSONObject raw, Availability availability) {
        String rawSummary = raw.getString("summary");
        return rawSummary != null ? rawSummary
                : availability == null ? null : availability.summary();
    }

    static String citationSourceName(JSONObject raw, Availability availability) {
        if (availability != null && availability.sourceName() != null) {
            return availability.sourceName();
        }
        String rawName = raw.getString("sourceName");
        return rawName != null ? rawName : nestedSourceName(raw);
    }

    static String citationSourceUrl(JSONObject raw) {
        String rawUrl = raw.getString("sourceUrl");
        return rawUrl != null ? rawUrl : nestedOriginalUrl(raw);
    }

    static Instant citationPublishedAt(JSONObject raw, Availability availability) {
        if (availability != null && availability.publishedAt() != null) {
            return availability.publishedAt();
        }
        return HotspotTime.parseInstant(raw.getString("publishedAt"));
    }

    static String citationSourceId(JSONObject raw, Availability availability) {
        if (availability != null && availability.sourceId() != null) {
            return availability.sourceId();
        }
        return raw.get("sourceId") instanceof String value ? value : null;
    }

    static boolean citationFirstParty(Availability availability) {
        return availability != null && availability.firstParty();
    }

    private static ReportCitation withoutSummary(ReportCitation citation) {
        return new ReportCitation(citation.itemId(), citation.title(), null,
                citation.sourceId(), citation.sourceName(), citation.sourceUrl(),
                citation.sourceIconUrl(), citation.sourceIconSrcSet(),
                citation.firstParty(), citation.publishedAt(), citation.available(),
                citation.otherSources(), citation.storyId(), citation.related(),
                citation.followUp());
    }

    static String rawTitle(JSONObject raw) {
        String title = raw.getString("title");
        return title == null ? "" : title;
    }

    static String nestedSourceName(JSONObject raw) {
        JSONObject source = raw.getJSONObject("source");
        return source == null ? null : source.getString("name");
    }

    static String nestedOriginalUrl(JSONObject raw) {
        JSONObject links = raw.getJSONObject("links");
        return links == null ? null : links.getString("original");
    }

    static boolean stillPublic(JSONObject raw, Map<String, Availability> avail) {
        String id = nonBlank(raw.getString("itemId"));
        if (id == null) {
            return true;
        }
        Availability a = avail.get(id);
        return a == null || a.available();
    }

    private static ReportCitation firstAvailable(List<ReportCitation> rows) {
        for (ReportCitation row : rows) {
            if (row.available()) {
                return row;
            }
        }
        return null;
    }

    private static ReportCitation leadItemOf(String leadTitle, List<ReportCitation> highlights,
                                             List<ReportCitation> all) {
        if (leadTitle == null || leadTitle.isBlank()) {
            ReportCitation highlight = firstAvailable(highlights);
            return highlight != null ? highlight : firstAvailable(all);
        }
        Set<String> want = bigrams(leadTitle);
        if (want.isEmpty()) {
            return null;
        }
        ReportCitation best = null;
        double bestShare = -1;
        for (ReportCitation citation : all) {
            Set<String> have = bigrams(citation.title());
            int shared = 0;
            for (String gram : want) {
                if (have.contains(gram)) {
                    shared++;
                }
            }
            double share = shared / (double) want.size();
            if (best == null || share > bestShare) {
                best = citation;
                bestShare = share;
            }
        }
        return bestShare >= 0.5 ? best : null;
    }

    static List<JSONObject> leadCandidates(JSONObject content, ReportKind kind,
                                           List<JSONObject> entries,
                                           HotspotProperties properties) {
        String leadId = nonBlank(content.getString("leadItemId"));
        if (leadId == null) {
            leadId = writtenLeadId(content, kind, entries, properties);
        }
        if (leadId == null) {
            String title = kind == ReportKind.DAILY
                    ? leadTitle(content) : periodicHeadline(content, properties);
            return title == null || title.isEmpty() ? entries : List.of();
        }
        Map<String, JSONObject> byId = new LinkedHashMap<>();
        for (JSONObject entry : entries) {
            String id = nonBlank(entry.getString("itemId"));
            if (id != null) {
                byId.putIfAbsent(id, entry);
            }
        }
        LinkedHashSet<String> order = new LinkedHashSet<>();
        order.add(leadId);
        order.addAll(idList(content.get("highlights")));
        for (JSONObject entry : entries) {
            String id = nonBlank(entry.getString("itemId"));
            if (id != null) {
                order.add(id);
            }
        }
        List<JSONObject> out = new ArrayList<>();
        for (String id : order) {
            JSONObject row = byId.get(id);
            if (row != null) {
                out.add(row);
            }
        }
        return out;
    }

    static LeadInfo issueLead(JSONObject content, ReportKind kind, Set<String> gone,
                              HotspotProperties properties) {
        List<JSONObject> entries = entriesOf(content, kind);
        List<JSONObject> candidates = leadCandidates(content, kind, entries, properties);
        if (candidates.isEmpty()) {
            String title = kind == ReportKind.DAILY
                    ? leadTitle(content) : periodicHeadline(content, properties);
            if (title == null || title.isEmpty()) {
                return null;
            }
            JSONObject lead = content.getJSONObject("lead");
            String paragraph = kind == ReportKind.DAILY && lead != null
                    ? lead.getString("leadParagraph") : null;
            return new LeadInfo(null, title, paragraph);
        }
        JSONObject first = null;
        for (JSONObject candidate : candidates) {
            String id = nonBlank(candidate.getString("itemId"));
            if (id == null || !gone.contains(id)) {
                first = candidate;
                break;
            }
        }
        if (first == null) {
            return null;
        }
        String firstId = nonBlank(first.getString("itemId"));
        String citedLead = nonBlank(content.getString("leadItemId"));
        String writtenLead = citedLead == null
                ? writtenLeadId(content, kind, entries, properties) : null;
        String title = rawTitle(first);
        String paragraph = null;
        if (writtenLead != null && writtenLead.equals(firstId)) {
            if (kind == ReportKind.DAILY) {
                JSONObject lead = content.getJSONObject("lead");
                if (lead != null && lead.getString("title") != null) {
                    title = lead.getString("title");
                }
                paragraph = lead == null ? null : lead.getString("leadParagraph");
            } else {
                String headline = periodicHeadline(content, properties);
                if (headline != null) {
                    title = headline;
                }
            }
        } else if (kind != ReportKind.DAILY) {
            paragraph = null;
        } else {
            JSONObject lead = content.getJSONObject("lead");
            boolean own = firstId != null && firstId.equals(citedLead)
                    && lead != null && lead.getString("leadParagraph") != null;
            if (own) {
                paragraph = lead.getString("leadParagraph");
            } else if ((citedLead != null || writtenLead != null)
                    && first.getString("summary") != null) {
                paragraph = first.getString("summary");
            }
        }
        return new LeadInfo(firstId, title, paragraph);
    }

    static List<JSONObject> entriesOf(JSONObject content, ReportKind kind) {
        List<JSONObject> out = new ArrayList<>();
        if (kind == ReportKind.DAILY) {
            for (Object rawSection : array(content.get("sections"))) {
                if (rawSection instanceof JSONObject section) {
                    out.addAll(objectList(section.get("items")));
                }
            }
        } else {
            for (Object rawTheme : array(content.get("themes"))) {
                if (rawTheme instanceof JSONObject theme) {
                    out.addAll(objectList(theme.get("storyRefs")));
                }
            }
        }
        return out;
    }

    private static String leadTitle(JSONObject content) {
        JSONObject lead = content.getJSONObject("lead");
        return lead == null ? null : lead.getString("title");
    }

    static String writtenLeadId(JSONObject content, ReportKind kind,
                                List<JSONObject> entries, HotspotProperties properties) {
        String title = kind == ReportKind.DAILY
                ? leadTitle(content) : periodicHeadline(content, properties);
        if (title == null || title.isBlank()) {
            return null;
        }
        Set<String> want = bigrams(title);
        if (want.isEmpty()) {
            return null;
        }
        JSONObject best = null;
        double bestShare = -1;
        for (JSONObject entry : entries) {
            Set<String> have = bigrams(rawTitle(entry));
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
        return bestShare >= 0.5 && best != null
                ? nonBlank(best.getString("itemId")) : null;
    }

    static String periodicHeadline(JSONObject content, HotspotProperties properties) {
        String text = content.getString("headline");
        if (text == null) {
            text = content.getString("title");
        }
        if (text == null || text.isEmpty()) {
            return null;
        }
        String site = properties.getSiteName() == null ? "" : properties.getSiteName();
        String prefix = site + " ";
        if (!site.isEmpty() && text.startsWith(prefix)) {
            String rest = text.substring(prefix.length());
            if (rest.matches("^[周月]报 · .*")) {
                return null;
            }
        }
        return text;
    }

    static String periodOverview(JSONObject content, ReportKind kind, Set<String> gone,
                                 HotspotProperties properties) {
        if (kind == ReportKind.DAILY) {
            return content.getString("overview");
        }
        List<JSONObject> entries = entriesOf(content, kind);
        boolean changed = false;
        for (JSONObject entry : entries) {
            String id = nonBlank(entry.getString("itemId"));
            if (id != null && gone.contains(id)) {
                changed = true;
                break;
            }
        }
        String written = content.getString("overview");
        if (!changed && written != null && !written.isEmpty()) {
            return written;
        }
        List<JSONObject> shown = new ArrayList<>();
        for (JSONObject candidate : leadCandidates(content, kind, entries, properties)) {
            String id = nonBlank(candidate.getString("itemId"));
            if (id == null || !gone.contains(id)) {
                shown.add(candidate);
            }
        }
        if (shown.isEmpty()) {
            return null;
        }
        List<String> titles = shown.stream().limit(3).map(HotspotReportQueryService::rawTitle).toList();
        return (kind == ReportKind.WEEKLY ? "本周" : "本月") + " " + shown.size()
                + " 件大事，最受关注的是：" + String.join("；", titles) + "。";
    }

    static Set<String> goneIn(Map<String, Availability> avail) {
        Set<String> out = new HashSet<>();
        for (Map.Entry<String, Availability> entry : avail.entrySet()) {
            if (!entry.getValue().available()) {
                out.add(entry.getKey());
            }
        }
        return out;
    }

    static List<String> idList(Object value) {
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

    static List<JSONObject> objectList(Object value) {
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

    private static void addId(Set<String> ids, String id) {
        if (id != null && !id.isBlank()) {
            ids.add(id);
        }
    }

    static String nonBlank(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first;
        }
        return second;
    }

    static JSONObject contentOf(Report report) {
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
        return ReportCalendar.windowEnd(kind, windowStart(kind, report));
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

    static List<?> array(Object value) {
        if (value instanceof JSONArray array) {
            return array;
        }
        if (value instanceof List<?> list) {
            return list;
        }
        return List.of();
    }

    record Availability(boolean available, String summary, boolean firstParty,
                        String sourceId, String sourceName, String sourceIcon,
                        Instant publishedAt, String storyId) {
    }

    record LeadInfo(String itemId, String title, String leadParagraph) {
    }

    private record Picture(String url, String srcSet, Integer width, Integer height) {
    }

    private record Shown(List<ReportSection> sections, List<ReportCitation> all,
                         List<ReportCitation> highlights, List<ReportCitation> flashes,
                         Set<String> gone, boolean hasCitedLead, LeadInfo named,
                         ReportCitation leadItem, String leadItemId) {
    }
}
