package org.wwz.ai.application.hotspot.feed;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.application.hotspot.support.HotspotPublicTaxonomy;
import org.wwz.ai.application.hotspot.support.HotspotTime;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.model.Report;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.ItemQuery;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.ReportKind;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * RSS 2.0 信息流：只读取公开投影，摘要 feed 永不输出全文，全文 feed 只转载允许的来源。
 */
@Service
public class HotspotFeedService {

    public static final int ITEMS_KEPT = 50;
    private static final DateTimeFormatter RFC1123 = DateTimeFormatter.RFC_1123_DATE_TIME
            .withZone(ZoneOffset.UTC);

    private final HotspotPublicQueryRepository repository;
    private final HotspotProperties properties;
    private final HotspotIndustryPack industry;
    private final Set<String> categories;

    public HotspotFeedService(HotspotPublicQueryRepository repository,
                              HotspotProperties properties,
                              HotspotIndustryPack industry) {
        this.repository = repository;
        this.properties = properties;
        this.industry = industry;
        this.categories = HotspotPublicTaxonomy.keys(industry);
    }

    public boolean isPublicCategory(String slug) {
        return slug != null && categories.contains(slug);
    }

    public String itemFeed(ItemFeedKind kind, String category) {
        if (category != null && !categories.contains(category)) {
            throw new IllegalArgumentException("unknown category: " + category);
        }
        Instant now = Instant.now();
        boolean all = kind == ItemFeedKind.ALL;
        ItemQuery query = ItemQuery.builder()
                .mode(all ? "all" : "selected")
                .window("7d")
                .by("published")
                .category(category)
                .q(null)
                .windowStart(now.minus(Duration.ofDays(7)))
                .now(now)
                .limit(ITEMS_KEPT)
                .build();
        List<PublicItem> rows = repository.listPublicItems(query);
        boolean full = kind == ItemFeedKind.SELECTED_FULL;
        List<String> items = new ArrayList<>();
        for (PublicItem row : rows) {
            if (!"public".equals(row.getVisibility())) {
                continue;
            }
            items.add(itemXml(row, full));
        }
        FeedMeta meta = itemMeta(kind, category);
        return channel(meta, items);
    }

    public String reportFeed(ReportKind kind) {
        int limit = switch (kind) {
            case DAILY -> 30;
            case WEEKLY, MONTHLY -> 12;
        };
        List<Report> reports = repository.listReports(kind, limit);
        List<String> items = new ArrayList<>();
        for (Report report : reports) {
            items.add(issueXml(kind, report));
        }
        return channel(reportMeta(kind), items);
    }

    private String itemXml(PublicItem p, boolean full) {
        String aihot = properties.getSiteUrl() + "/hotspot/items/" + p.getArticleId();
        String summary = p.getSummary() == null ? "" : "<p>" + escapeXml(p.getSummary()) + "</p>\n";
        String description = summary
                + "<p>🔗 <a href=\"" + escapeXml(p.getUrl()) + "\">阅读原文</a></p>\n"
                + "<p>via " + escapeXml(properties.getSiteName()) + " · <a href=\""
                + escapeXml(aihot) + "\">" + escapeXml(aihot) + "</a></p>";
        StringBuilder xml = new StringBuilder();
        xml.append("    <item>\n");
        xml.append("      <title>").append(cdata(p.getTitle())).append("</title>\n");
        xml.append("      <link>").append(escapeXml(aihot)).append("</link>\n");
        xml.append("      <description>").append(cdata(description)).append("</description>\n");
        if (full && canIncludeFullText(p)) {
            String body = p.getBodyHtml();
            if (body == null || body.isBlank()) {
                body = "<p>" + escapeXml(p.getBodyText() == null ? "" : p.getBodyText()) + "</p>";
            }
            body += "<p>—— 本文由 " + escapeXml(properties.getSiteName())
                    + " 聚合整理，完整版与更多动态见 <a href=\"" + escapeXml(aihot) + "\">"
                    + escapeXml(aihot) + "</a></p>";
            xml.append("      <content:encoded>").append(cdata(body)).append("</content:encoded>\n");
        }
        if (p.getCategory() != null) {
            xml.append("      <category>")
                    .append(escapeXml(HotspotPublicTaxonomy.label(industry, p.getCategory())))
                    .append("</category>\n");
        }
        if (p.getPublishedAt() != null) {
            xml.append("      <pubDate>").append(RFC1123.format(p.getPublishedAt()))
                    .append("</pubDate>\n");
        }
        xml.append("      <guid isPermaLink=\"false\">").append(escapeXml(p.getArticleId()))
                .append("</guid>\n");
        xml.append("      <author>").append(escapeXml(authorAddress())).append(" (")
                .append(escapeXml(p.getSourceName() == null ? "" : p.getSourceName()))
                .append(")</author>\n");
        xml.append("    </item>");
        return xml.toString();
    }

    private static boolean canIncludeFullText(PublicItem p) {
        return p.isSyndicate()
                && "full".equals(p.getBodyMode())
                && !p.isSuppressOriginal()
                && "public".equals(p.getVisibility());
    }

    private String issueXml(ReportKind kind, Report report) {
        JSONObject content = HotspotJson.payload(report.getContent());
        String url = reportUrl(kind, report.getKey());
        String name = properties.getSiteName() + " " + reportName(kind);
        String headline = content.getString("headline");
        if (headline == null) {
            JSONObject lead = content.getJSONObject("lead");
            headline = lead == null ? null : lead.getString("title");
        }
        String title = headline == null || headline.isBlank()
                ? name + " · " + report.getKey()
                : name + " · " + report.getKey() + " — " + headline;
        String leadParagraph = content.getString("overview");
        if (leadParagraph == null || leadParagraph.isBlank()) {
            JSONObject lead = content.getJSONObject("lead");
            leadParagraph = lead == null ? null : lead.getString("leadParagraph");
        }
        List<String> sections = new ArrayList<>();
        if (kind == ReportKind.DAILY) {
            for (Object raw : asArray(content.get("sections"))) {
                if (!(raw instanceof JSONObject section)) {
                    continue;
                }
                List<String> entries = new ArrayList<>();
                for (Object rawItem : asArray(section.get("items"))) {
                    if (rawItem instanceof JSONObject entry) {
                        entryLink(entries, entry.getString("itemId"), entry.getString("title"));
                    }
                }
                if (!entries.isEmpty()) {
                    sections.add("<p><strong>" + escapeXml(section.getString("label"))
                            + "</strong></p>\n<ul>" + String.join("", entries) + "</ul>");
                }
            }
        } else {
            for (Object raw : asArray(content.get("themes"))) {
                if (!(raw instanceof JSONObject theme)) {
                    continue;
                }
                List<String> entries = new ArrayList<>();
                for (Object rawItem : asArray(theme.get("storyRefs"))) {
                    if (rawItem instanceof JSONObject entry) {
                        entryLink(entries, entry.getString("itemId"), entry.getString("title"));
                    }
                }
                if (!entries.isEmpty()) {
                    String label = theme.getString("heading");
                    if (label == null) {
                        label = theme.getString("label");
                    }
                    sections.add("<p><strong>" + escapeXml(label == null ? "" : label)
                            + "</strong></p>\n<ul>" + String.join("", entries) + "</ul>");
                }
            }
        }
        String description = (leadParagraph == null || leadParagraph.isBlank()
                ? "" : "<p>" + escapeXml(leadParagraph) + "</p>\n")
                + String.join("\n", sections)
                + "\n<p>via " + escapeXml(properties.getSiteName()) + " · <a href=\""
                + escapeXml(url) + "\">" + escapeXml(url) + "</a></p>";
        StringBuilder xml = new StringBuilder();
        xml.append("    <item>\n");
        xml.append("      <title>").append(cdata(title)).append("</title>\n");
        xml.append("      <link>").append(escapeXml(url)).append("</link>\n");
        xml.append("      <description>").append(cdata(description)).append("</description>\n");
        if (report.getGeneratedAt() != null) {
            xml.append("      <pubDate>").append(RFC1123.format(report.getGeneratedAt()))
                    .append("</pubDate>\n");
        }
        xml.append("      <guid isPermaLink=\"false\">").append(escapeXml(kind.value() + "-"
                + report.getKey())).append("</guid>\n");
        xml.append("      <author>").append(escapeXml(authorAddress())).append(" (")
                .append(escapeXml(properties.getSiteName())).append(")</author>\n");
        xml.append("    </item>");
        return xml.toString();
    }

    private void entryLink(List<String> entries, String itemId, String fallbackTitle) {
        if (itemId == null || itemId.isBlank()) {
            return;
        }
        var publicItem = repository.findPublicItem(itemId);
        if (publicItem.isEmpty() || !"public".equals(publicItem.get().getVisibility())) {
            return;
        }
        String title = publicItem.get().getTitle() == null
                ? fallbackTitle : publicItem.get().getTitle();
        if (title == null || title.isBlank()) {
            return;
        }
        String link = properties.getSiteUrl() + "/hotspot/items/" + itemId;
        entries.add("<li><a href=\"" + escapeXml(link) + "\">" + escapeXml(title) + "</a></li>");
    }

    private String channel(FeedMeta meta, List<String> items) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<rss version=\"2.0\" xmlns:atom=\"http://www.w3.org/2005/Atom\""
                + " xmlns:content=\"http://purl.org/rss/1.0/modules/content/\">\n"
                + "  <channel>\n"
                + "    <title>" + escapeXml(meta.title) + "</title>\n"
                + "    <link>" + escapeXml(properties.getSiteUrl() + meta.homePath) + "</link>\n"
                + "    <description>" + escapeXml(meta.description) + "</description>\n"
                + "    <language>zh-CN</language>\n"
                + "    <atom:link href=\"" + escapeXml(properties.getSiteUrl() + meta.selfPath)
                + "\" rel=\"self\" type=\"application/rss+xml\" />\n"
                + "    <ttl>" + meta.ttl + "</ttl>\n"
                + "    <generator>" + escapeXml(properties.getSiteName() + " ("
                + properties.getSiteUrl() + "/hotspot/agent)") + "</generator>\n"
                + String.join("\n", items) + (items.isEmpty() ? "" : "\n")
                + "  </channel>\n"
                + "</rss>\n";
    }

    private FeedMeta itemMeta(ItemFeedKind kind, String category) {
        String label = category == null ? null : HotspotPublicTaxonomy.label(industry, category);
        String name = properties.getSiteName();
        return switch (kind) {
            case SELECTED -> category == null
                    ? new FeedMeta(name + " — 精选", "/hotspot",
                            "最新 50 条 " + name + " 精选摘要，附站内阅读与原文链接；想在阅读器里直接看全文，可改订 /api/hotspot/feed/full.xml。",
                            "/api/hotspot/feed.xml", 30)
                    : new FeedMeta(name + " — " + label, "/hotspot",
                            name + "「" + label + "」分类精选摘要，方便只订阅自己关心的方向。",
                            "/api/hotspot/feed/category/" + category + ".xml", 30);
            case SELECTED_FULL -> category == null
                    ? new FeedMeta(name + " — 精选全文", "/hotspot",
                            "最新 50 条 " + name + " 精选；允许转载的来源会直接附上全文，其余提供摘要与阅读链接。",
                            "/api/hotspot/feed/full.xml", 30)
                    : new FeedMeta(name + " — " + label + "全文", "/hotspot",
                            name + "「" + label + "」分类精选：允许转载的来源直接附上全文，其余提供摘要与阅读链接。",
                            "/api/hotspot/feed/full/category/" + category + ".xml", 30);
            case ALL -> new FeedMeta(name + " — 全部动态", "/hotspot/all",
                    "最近 7 天发布的动态，按发布时间倒序，已过滤重复和低价值内容。",
                    "/api/hotspot/feed/all.xml", 30);
        };
    }

    private FeedMeta reportMeta(ReportKind kind) {
        String name = properties.getSiteName();
        return switch (kind) {
            case DAILY -> new FeedMeta(name + " 日报", "/hotspot/daily",
                    name + " 每日 08:00（北京时间）发布的精编日报，保留最近 30 期。",
                    "/api/hotspot/feed/daily.xml", 30);
            case WEEKLY -> new FeedMeta(name + " 周报", "/hotspot/weekly",
                    name + " 周报：整理自上周日报的重点，按栏目归类并附总述，保留最近 12 期。",
                    "/api/hotspot/feed/weekly.xml", 180);
            case MONTHLY -> new FeedMeta(name + " 月报", "/hotspot/monthly",
                    name + " 月报：整理自上月日报的重点，按栏目归类并附总述，保留最近 12 期。",
                    "/api/hotspot/feed/monthly.xml", 360);
        };
    }

    private String reportUrl(ReportKind kind, String key) {
        String segment = switch (kind) {
            case DAILY -> "daily";
            case WEEKLY -> "weekly";
            case MONTHLY -> "monthly";
        };
        return properties.getSiteUrl() + "/hotspot/" + segment + "/" + key;
    }

    private static String reportName(ReportKind kind) {
        return switch (kind) {
            case DAILY -> "日报";
            case WEEKLY -> "周报";
            case MONTHLY -> "月报";
        };
    }

    private String authorAddress() {
        try {
            String host = java.net.URI.create(properties.getSiteUrl()).getHost();
            return "noreply@" + (host == null || host.isBlank() ? "localhost" : host);
        } catch (RuntimeException e) {
            return "noreply@localhost";
        }
    }

    private static List<?> asArray(Object value) {
        if (value instanceof JSONArray array) {
            return array;
        }
        if (value instanceof List<?> list) {
            return list;
        }
        return List.of();
    }

    private static String escapeXml(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }

    private static String cdata(String value) {
        String clean = value == null ? ""
                : value.replaceAll("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]", "");
        return "<![CDATA[" + clean.replace("]]>", "]]]]><![CDATA[>") + "]]>";
    }

    public enum ItemFeedKind {
        SELECTED, SELECTED_FULL, ALL
    }

    private record FeedMeta(String title, String homePath, String description,
                            String selfPath, int ttl) {
    }
}
