package org.wwz.ai.application.hotspot.notify;

import com.alibaba.fastjson.JSON;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ReportCitation;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ReportDetail;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ReportLead;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ReportSection;
import org.wwz.ai.application.hotspot.publication.HotspotReportQueryService;
import org.wwz.ai.application.hotspot.reports.HotspotReportScheduler;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.model.Report;
import org.wwz.ai.domain.hotspot.notify.HotspotDeliveryRepository;
import org.wwz.ai.domain.hotspot.notify.HotspotDeliveryRepository.Target;
import org.wwz.ai.domain.hotspot.reports.HotspotReportRepository;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.ReportKind;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 到期日报、周报、月报推送到飞书报告群：按报告去重，不补推启用前的期次，长日报按飞书 20KB 限制拆卡。
 */
@Service
public class HotspotReportNotifyService {

    public static final String REPORT_TARGET = "feishu-reports";
    private static final Logger log = LoggerFactory.getLogger(HotspotReportNotifyService.class);
    private static final int MAX_CARD_BYTES = 19_900;
    private static final Map<ReportKind, String> LABELS = Map.of(
            ReportKind.DAILY, "日报",
            ReportKind.WEEKLY, "周报",
            ReportKind.MONTHLY, "月报");

    private final HotspotDeliveryRepository deliveryRepository;
    private final HotspotDeliveryService deliveryService;
    private final HotspotReportRepository reports;
    private final HotspotReportQueryService reportQuery;
    private final HotspotReportScheduler scheduler;
    private final HotspotProperties properties;

    public HotspotReportNotifyService(HotspotDeliveryRepository deliveryRepository,
                                      HotspotDeliveryService deliveryService,
                                      HotspotReportRepository reports,
                                      HotspotReportQueryService reportQuery,
                                      HotspotReportScheduler scheduler,
                                      HotspotProperties properties) {
        this.deliveryRepository = deliveryRepository;
        this.deliveryService = deliveryService;
        this.reports = reports;
        this.reportQuery = reportQuery;
        this.scheduler = scheduler;
        this.properties = properties;
    }

    public Map<String, String> pushDue(Instant now) {
        Map<String, String> results = new LinkedHashMap<>();
        Target target = deliveryRepository.findTarget(REPORT_TARGET).orElse(null);
        if (target == null || !target.enabled()) {
            return results;
        }
        for (ReportKind kind : List.of(ReportKind.DAILY, ReportKind.WEEKLY, ReportKind.MONTHLY)) {
            String key = switch (kind) {
                case DAILY -> scheduler.dueDaily(now);
                case WEEKLY -> scheduler.dueWeekly(now);
                case MONTHLY -> scheduler.dueMonthly(now);
            };
            String subjectId = kind.value() + ":" + key;
            String dedupeKey = "report:" + subjectId;
            Report report = reports.find(kind, key).orElse(null);
            if (report == null) {
                continue;
            }
            Instant contentAt = report.getCreatedAt() != null
                    ? report.getCreatedAt() : report.getGeneratedAt();
            if (target.enabledAt() != null && contentAt != null
                    && contentAt.isBefore(target.enabledAt())) {
                continue;
            }
            if (deliveryRepository.findDelivery(REPORT_TARGET, dedupeKey).isPresent()) {
                continue;
            }
            ReportDetail detail;
            try {
                detail = reportQuery.detail(kind.value(), key);
            } catch (RuntimeException e) {
                log.warn("Hotspot report {}:{} unavailable for push: {}", kind.value(), key,
                        e.getMessage());
                continue;
            }
            String title = siteName() + " " + LABELS.get(kind) + " · " + key;
            String intro = intro(detail);
            List<Map<String, Object>> cards = kind == ReportKind.DAILY
                    ? dailyCards(detail, title, intro)
                    : List.of(periodCard(title, intro, reportUrl(kind, key)));
            for (int index = 0; index < cards.size(); index++) {
                boolean last = index == cards.size() - 1;
                String part = subjectId + ":part:" + (index + 1);
                String partKey = last ? dedupeKey : "report:" + part;
                HotspotDeliveryService.DeliveryResult delivery = deliveryService.deliverToTarget(
                        target, "report", cards.size() == 1 ? subjectId : part, partKey,
                        cards.get(index));
                if (delivery != null) {
                    results.put(last ? subjectId : part, delivery.status());
                }
            }
        }
        return results;
    }

    private List<Map<String, Object>> dailyCards(ReportDetail detail, String title, String intro) {
        Map<String, ReportCitation> items = new LinkedHashMap<>();
        List<ReportCitation> citations = new ArrayList<>();
        for (ReportSection section : nullSafe(detail.sections())) {
            citations.addAll(nullSafe(section.items()));
        }
        citations.addAll(nullSafe(detail.highlights()));
        citations.addAll(nullSafe(detail.flashes()));
        for (ReportCitation item : citations) {
            if (item == null || !item.available()) {
                continue;
            }
            String key = firstNonBlank(item.itemId(), item.sourceUrl(), item.title());
            if (key != null) {
                items.putIfAbsent(key, item);
            }
        }
        String fullReportUrl = reportUrl(ReportKind.DAILY, detail.key());
        Map<String, Object> fullReport = button("阅读完整报告", fullReportUrl, "primary");
        if (items.isEmpty()) {
            return List.of(card(title, List.of(
                    paragraph(intro.isEmpty() ? "本期暂无新闻。" : intro), fullReport)));
        }
        List<List<Map<String, Object>>> pages = new ArrayList<>();
        pages.add(new ArrayList<>());
        int index = 0;
        for (ReportCitation item : items.values()) {
            index++;
            String summary = HotspotJson.truncate(HotspotJson.collapse(item.summary()), 120);
            String headline = HotspotJson.truncate(HotspotJson.collapse(item.title()), 100);
            String text = summary.isEmpty()
                    ? index + ". " + headline : index + ". " + headline + "\n" + summary;
            List<Map<String, Object>> elements = new ArrayList<>();
            elements.add(paragraph(text));
            String originalUrl = safeHttpUrl(item.sourceUrl());
            if (originalUrl != null) {
                Map<String, Object> original = button("查看原文", originalUrl, "default");
                List<Map<String, Object>> withOriginal = new ArrayList<>(elements);
                withOriginal.add(original);
                if (fits(title, withOriginal, fullReport)) {
                    elements.add(original);
                } else {
                    elements.set(0, paragraph(text + "\n原文链接超出飞书长度限制。"));
                }
            }
            List<Map<String, Object>> page = pages.get(pages.size() - 1);
            List<Map<String, Object>> candidate = new ArrayList<>(page);
            candidate.addAll(elements);
            if (fits(title, candidate, fullReport)) {
                page.addAll(elements);
            } else {
                pages.add(new ArrayList<>(elements));
            }
        }
        List<Map<String, Object>> cards = new ArrayList<>();
        for (int i = 0; i < pages.size(); i++) {
            String pageTitle = pages.size() == 1
                    ? title : title + " · " + (i + 1) + "/" + pages.size();
            List<Map<String, Object>> elements = new ArrayList<>(pages.get(i));
            elements.add(fullReport);
            cards.add(card(pageTitle, elements));
        }
        return cards;
    }

    private Map<String, Object> periodCard(String title, String intro, String url) {
        List<Map<String, Object>> elements = new ArrayList<>();
        if (!intro.isEmpty()) {
            elements.add(paragraph(intro));
        }
        elements.add(button("阅读完整报告", url, "primary"));
        return card(title, elements);
    }

    private static String intro(ReportDetail detail) {
        ReportLead lead = detail.lead();
        String head = lead == null ? null : lead.title();
        String body = detail.overview() != null && !detail.overview().isBlank()
                ? detail.overview() : lead == null ? null : lead.leadParagraph();
        StringBuilder out = new StringBuilder();
        if (head != null && !head.isBlank()) {
            out.append(head);
        }
        if (body != null && !body.isBlank()) {
            if (!out.isEmpty()) {
                out.append("\n\n");
            }
            out.append(body);
        }
        return HotspotJson.truncate(out.toString(), 800);
    }

    private String reportUrl(ReportKind kind, String key) {
        String base = properties.getSiteUrl() == null ? "" : properties.getSiteUrl().trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/hotspot/" + kind.value() + "/" + key;
    }

    private String siteName() {
        String name = properties.getSiteName();
        return name == null || name.isBlank() ? "AI热点" : name;
    }

    private static boolean fits(String title, List<Map<String, Object>> elements,
                                Map<String, Object> fullReport) {
        List<Map<String, Object>> all = new ArrayList<>(elements);
        all.add(fullReport);
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("msg_type", "interactive");
        message.put("card", card(title, all));
        return JSON.toJSONString(message).getBytes(StandardCharsets.UTF_8).length <= MAX_CARD_BYTES;
    }

    private static Map<String, Object> card(String title, List<Map<String, Object>> elements) {
        Map<String, Object> headerTitle = new LinkedHashMap<>();
        headerTitle.put("tag", "plain_text");
        headerTitle.put("content", title);
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("title", headerTitle);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("elements", elements);
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("schema", "2.0");
        card.put("header", header);
        card.put("body", body);
        return card;
    }

    private static Map<String, Object> paragraph(String text) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("tag", "plain_text");
        content.put("content", text);
        Map<String, Object> element = new LinkedHashMap<>();
        element.put("tag", "div");
        element.put("text", content);
        return element;
    }

    private static Map<String, Object> button(String label, String url, String type) {
        Map<String, Object> text = new LinkedHashMap<>();
        text.put("tag", "plain_text");
        text.put("content", label);
        Map<String, Object> behavior = new LinkedHashMap<>();
        behavior.put("type", "open_url");
        behavior.put("default_url", url);
        Map<String, Object> button = new LinkedHashMap<>();
        button.put("tag", "button");
        button.put("type", type);
        button.put("text", text);
        button.put("behaviors", List.of(behavior));
        return button;
    }

    private static String safeHttpUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(raw.trim());
            if (uri.getScheme() == null || uri.getHost() == null
                    || uri.getUserInfo() != null) {
                return null;
            }
            String scheme = uri.getScheme().toLowerCase();
            return "http".equals(scheme) || "https".equals(scheme) ? uri.toString() : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private static <T> List<T> nullSafe(List<T> items) {
        return items == null ? List.of() : items;
    }
}
