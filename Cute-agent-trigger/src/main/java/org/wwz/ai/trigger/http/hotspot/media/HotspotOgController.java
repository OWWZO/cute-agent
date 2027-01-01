package org.wwz.ai.trigger.http.hotspot.media;

import com.alibaba.fastjson.JSONObject;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.application.hotspot.support.HotspotPublicTaxonomy;
import org.wwz.ai.application.hotspot.support.HotspotTime;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.model.Report;
import org.wwz.ai.domain.hotspot.model.Story;
import org.wwz.ai.domain.hotspot.policy.ReportCalendar;
import org.wwz.ai.domain.hotspot.publication.HotspotOgRendererPort;
import org.wwz.ai.domain.hotspot.publication.HotspotOgRendererPort.OgImage;
import org.wwz.ai.domain.hotspot.publication.HotspotOgRendererPort.OgRenderRequest;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.StoryLookup;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.ReportKind;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 分享图 / 海报：只对公开内容生成，强 ETag/304，按内容年龄设置缓存。
 */
@RestController
@RequestMapping({"/api/hotspot/og", "/api/feed/og"})
public class HotspotOgController {

    private static final String ALLOW = "GET, HEAD, OPTIONS";
    private static final String BRAND_CACHE = "public, max-age=86400";
    private static final String CONTENT_CACHE =
            "public, max-age=300, s-maxage=3600, must-revalidate";
    private static final String HISTORICAL_CACHE =
            "public, max-age=300, s-maxage=604800, must-revalidate";
    private static final Map<String, String[]> PAGES = Map.ofEntries(
            Map.entry("site", new String[]{"AI热点", "中文 AI 资讯站"}),
            Map.entry("topics", new String[]{"主题", "长期追踪的 AI 方向"}),
            Map.entry("about", new String[]{"关于 AI热点", "这个站点如何工作"}),
            Map.entry("hot", new String[]{"当前热点", "多个独立信源正在讨论的事件"}),
            Map.entry("stories", new String[]{"事件归档", "持续追踪的 AI 事件"}),
            Map.entry("daily", new String[]{"AI热点 日报", "每日精编 AI 资讯"}),
            Map.entry("weekly", new String[]{"AI热点 周报", "一周重点与总述"}),
            Map.entry("monthly", new String[]{"AI热点 月报", "一月重点与总述"}),
            Map.entry("search", new String[]{"搜索 AI热点", "按关键词查找最近 7 天"}),
            Map.entry("agent", new String[]{"给 Agent 的接入方式", "API、MCP 与 RSS"}),
            Map.entry("changelog", new String[]{"更新日志", "AI热点 的更新记录"}),
            Map.entry("terms", new String[]{"使用规则", "匿名访问不是无限制授权"}),
            Map.entry("privacy", new String[]{"隐私说明", "最少化收集与处理"}));

    private final HotspotPublicQueryRepository repository;
    private final HotspotOgRendererPort renderer;
    private final HotspotProperties properties;
    private final HotspotIndustryPack industry;

    public HotspotOgController(HotspotPublicQueryRepository repository,
                               HotspotOgRendererPort renderer,
                               HotspotProperties properties,
                               HotspotIndustryPack industry) {
        this.repository = repository;
        this.renderer = renderer;
        this.properties = properties;
        this.industry = industry;
    }

    @RequestMapping(value = "/site.png", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> site(HttpServletRequest request) {
        return render(request,
                renderRequest("site", 1200, 630, properties.getSiteName(),
                        "中文 AI 资讯站", "编辑精选、热点事件与日报周报月报"),
                BRAND_CACHE);
    }

    @RequestMapping(value = "/pages/{file}", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> page(@PathVariable String file, HttpServletRequest request) {
        String name = stripPng(file);
        if (name == null || !PAGES.containsKey(name)) {
            return notFound();
        }
        String[] card = PAGES.get(name);
        return render(request,
                renderRequest("page:" + name, 1200, 630, card[0], card[1], null),
                BRAND_CACHE);
    }

    @RequestMapping(value = "/items/{file}", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> item(@PathVariable String file, HttpServletRequest request) {
        String id = stripPng(file);
        if (id == null) {
            return notFound();
        }
        Optional<PublicItem> found = repository.findPublicItem(id);
        if (found.isEmpty()) {
            return notFound();
        }
        PublicItem item = found.get();
        String subtitle = joinNonBlank(item.getSourceName(), date(item.getTimelineAt()));
        return render(request,
                renderRequest("item:" + id + ":" + item.getRevision(), 1200, 630,
                        item.getTitle(), subtitle, item.getSummary()),
                contentCache(item.getTimelineAt()));
    }

    @RequestMapping(value = "/posters/{file}", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> poster(@PathVariable String file, HttpServletRequest request) {
        String id = stripPng(file);
        if (id == null) {
            return notFound();
        }
        Optional<PublicItem> found = repository.findPublicItem(id);
        if (found.isEmpty()) {
            return notFound();
        }
        PublicItem item = found.get();
        String subtitle = joinNonBlank(item.getSourceName(), date(item.getTimelineAt()));
        return render(request,
                renderRequest("poster:" + id + ":" + item.getRevision(), 1080, 1440,
                        item.getTitle(), subtitle, item.getSummary()),
                contentCache(item.getTimelineAt()));
    }

    @RequestMapping(value = "/reports/{kind}/{file}",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> report(@PathVariable String kind,
                                         @PathVariable String file,
                                         HttpServletRequest request) {
        ReportKind reportKind = switch (kind) {
            case "daily" -> ReportKind.DAILY;
            case "weekly" -> ReportKind.WEEKLY;
            case "monthly" -> ReportKind.MONTHLY;
            default -> null;
        };
        String key = stripPng(file);
        if (reportKind == null || key == null || !validReportKey(reportKind, key)) {
            return notFound();
        }
        Optional<Report> found = repository.findReport(reportKind, key);
        if (found.isEmpty()) {
            return notFound();
        }
        Report report = found.get();
        JSONObject content = HotspotJson.payload(report.getContent());
        JSONObject lead = content.getJSONObject("lead");
        String title = content.getString("title");
        if (title == null || title.isBlank()) {
            title = properties.getSiteName() + " " + reportName(reportKind) + " · " + key;
        }
        String subtitle = content.getString("headline");
        if (subtitle == null || subtitle.isBlank()) {
            subtitle = lead == null ? reportName(reportKind) : lead.getString("title");
        }
        String summary = content.getString("overview");
        if (summary == null || summary.isBlank()) {
            summary = lead == null ? null : lead.getString("leadParagraph");
        }
        return render(request,
                renderRequest("report:" + reportKind.value() + ":" + key + ":"
                                + report.getRevision(), 1200, 630, title, subtitle, summary),
                contentCache(report.getGeneratedAt()));
    }

    @RequestMapping(value = "/topics/{file}", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> topic(@PathVariable String file, HttpServletRequest request) {
        String slug = stripPng(file);
        if (slug == null || !HotspotPublicTaxonomy.keys(industry).contains(slug)) {
            return notFound();
        }
        String label = HotspotPublicTaxonomy.label(industry, slug);
        return render(request,
                renderRequest("topic:" + slug, 1200, 630, label, "AI热点 主题",
                        "持续追踪该方向的报道与事件"),
                BRAND_CACHE);
    }

    @RequestMapping(value = "/stories/{file}", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> story(@PathVariable String file, HttpServletRequest request) {
        String publicId = stripPng(file);
        if (publicId == null || publicId.length() > 128) {
            return notFound();
        }
        Optional<StoryLookup> lookup = repository.resolveStory(publicId);
        if (lookup.isEmpty() || lookup.get().getKind() == StoryLookup.Kind.NOT_FOUND) {
            return notFound();
        }
        if (lookup.get().getKind() == StoryLookup.Kind.MERGED) {
            return ResponseEntity.status(308)
                    .header(HttpHeaders.LOCATION,
                            "/api/hotspot/og/stories/" + lookup.get().getTargetPublicId() + ".png")
                    .header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .build();
        }
        Optional<Story> story = repository.findStory(lookup.get().getStoryId());
        if (story.isEmpty()) {
            return notFound();
        }
        List<PublicItem> reports = repository.listStoryReports(lookup.get().getStoryId());
        if (reports.isEmpty()) {
            return notFound();
        }
        Story value = story.get();
        Set<String> sources = new java.util.LinkedHashSet<>();
        Instant latest = value.getLatestAt();
        for (PublicItem report : reports) {
            if (report.getSourceId() != null) {
                sources.add(report.getSourceId());
            }
            Instant at = report.getPublishedAt() == null
                    ? report.getTimelineAt() : report.getPublishedAt();
            if (at != null && (latest == null || at.isAfter(latest))) {
                latest = at;
            }
        }
        String digest = value.getDigest() == null || value.getDigest().isBlank()
                ? value.getSummary() : value.getDigest();
        return render(request,
                renderRequest("story:" + value.getPublicId() + ":" + value.getVersion(),
                        1200, 630, value.getTitle(),
                        reports.size() + " 篇报道 · " + sources.size() + " 个信源",
                        digest),
                contentCache(latest));
    }

    @RequestMapping(value = {"/**"}, method = {RequestMethod.POST, RequestMethod.PUT,
            RequestMethod.PATCH, RequestMethod.DELETE})
    public ResponseEntity<byte[]> methodNotAllowed(HttpServletRequest request) {
        return ResponseEntity.status(405)
                .header(HttpHeaders.ALLOW, ALLOW)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                .body("Method not allowed".getBytes(StandardCharsets.UTF_8));
    }

    @RequestMapping(value = {"/**"}, method = RequestMethod.OPTIONS)
    public ResponseEntity<Void> options() {
        return ResponseEntity.status(204)
                .header(HttpHeaders.ALLOW, ALLOW)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .build();
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<byte[]> onFailure() {
        return ResponseEntity.status(503)
                .header(HttpHeaders.RETRY_AFTER, "30")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                .body("Share image temporarily unavailable".getBytes(StandardCharsets.UTF_8));
    }

    private ResponseEntity<byte[]> render(HttpServletRequest request, OgRenderRequest og,
                                          String cacheControl) {
        OgImage image = renderer.render(og);
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .header(HttpHeaders.CACHE_CONTROL, cacheControl)
                .header(HttpHeaders.ETAG, image.etag());
        if (HotspotPublicResponder.etagMatches(
                request.getHeader(HttpHeaders.IF_NONE_MATCH), image.etag())) {
            return ResponseEntity.status(304)
                    .header(HttpHeaders.CACHE_CONTROL, cacheControl)
                    .header(HttpHeaders.ETAG, image.etag())
                    .build();
        }
        if ("HEAD".equalsIgnoreCase(request.getMethod())) {
            builder.header(HttpHeaders.CONTENT_LENGTH, String.valueOf(image.png().length));
            return builder.build();
        }
        return builder.body(image.png());
    }

    private OgRenderRequest renderRequest(String cacheKey, int width, int height, String title,
                                          String subtitle, String summary) {
        return new OgRenderRequest(cacheKey, width, height, properties.getSiteName(),
                title, subtitle, summary);
    }

    private static ResponseEntity<byte[]> notFound() {
        return ResponseEntity.status(404)
                .header(HttpHeaders.CACHE_CONTROL, "public, max-age=300")
                .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                .body("Not found".getBytes(StandardCharsets.UTF_8));
    }

    private static String stripPng(String file) {
        if (file == null || !file.endsWith(".png") || file.length() <= 4) {
            return null;
        }
        return file.substring(0, file.length() - 4);
    }

    private static boolean validReportKey(ReportKind kind, String key) {
        return switch (kind) {
            case DAILY -> HotspotTime.isRealDate(key);
            case WEEKLY -> ReportCalendar.isoWeekRange(key) != null;
            case MONTHLY -> ReportCalendar.monthRange(key) != null;
        };
    }

    private static String contentCache(Instant at) {
        if (at == null) {
            return CONTENT_CACHE;
        }
        return Duration.between(at, Instant.now()).toHours() >= 24
                ? HISTORICAL_CACHE : CONTENT_CACHE;
    }

    private static String date(Instant at) {
        if (at == null) {
            return null;
        }
        return java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd")
                .format(at.atZone(HotspotTime.BEIJING));
    }

    private static String joinNonBlank(String... parts) {
        java.util.List<String> kept = new java.util.ArrayList<>();
        for (String part : parts) {
            if (part != null && !part.isBlank()) {
                kept.add(part);
            }
        }
        return String.join(" · ", kept);
    }

    private static String reportName(ReportKind kind) {
        return switch (kind) {
            case DAILY -> "日报";
            case WEEKLY -> "周报";
            case MONTHLY -> "月报";
        };
    }
}
