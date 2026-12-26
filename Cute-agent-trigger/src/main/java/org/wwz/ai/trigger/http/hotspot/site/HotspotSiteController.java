package org.wwz.ai.trigger.http.hotspot.site;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.GroupReportsResponse;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ItemAvailability;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ReportDetail;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.SiteItemDetail;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.StoryFollowupsResponse;
import org.wwz.ai.application.hotspot.publication.HotspotPublicException;
import org.wwz.ai.application.hotspot.publication.HotspotReportQueryService;
import org.wwz.ai.application.hotspot.publication.HotspotSiteQueryService;
import org.wwz.ai.application.hotspot.publication.HotspotSiteQueryService.MarkdownExport;
import org.wwz.ai.application.hotspot.publication.HotspotStoryQueryService;
import org.wwz.ai.application.hotspot.publication.HotspotTopicService;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder.CacheSpec;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 公开站点 API：匿名只读、宽松查询、弱 ETag、Problem JSON 与分层缓存头。
 */
@RestController
@RequestMapping("/api/hotspot/site")
public class HotspotSiteController {

    private static final String ALLOW = "GET, HEAD, OPTIONS";
    private static final Pattern ID_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,80}");
    private static final MediaType TEXT = new MediaType("text", "plain", StandardCharsets.UTF_8);
    private final HotspotSiteQueryService siteQuery;
    private final HotspotStoryQueryService storyQuery;
    private final HotspotReportQueryService reportQuery;
    private final HotspotTopicService topicService;
    private final HotspotPublicResponder responder;
    private final HotspotProperties properties;

    public HotspotSiteController(HotspotSiteQueryService siteQuery,
                                 HotspotStoryQueryService storyQuery,
                                 HotspotReportQueryService reportQuery,
                                 HotspotTopicService topicService,
                                 HotspotPublicResponder responder,
                                 HotspotProperties properties) {
        this.siteQuery = siteQuery;
        this.storyQuery = storyQuery;
        this.reportQuery = reportQuery;
        this.topicService = topicService;
        this.responder = responder;
        this.properties = properties;
    }

    @RequestMapping(value = "/meta", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> meta(HttpServletRequest request) {
        loose(request);
        return responder.json(request, cache("site", "site:meta", 60, 60, 60, false),
                "site-meta", siteQuery::meta, false);
    }

    @RequestMapping(value = "/contact", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> contact(HttpServletRequest request) {
        loose(request);
        return responder.json(request, cache("site", "site:contact", 300, 300, 300, false),
                "site-contact", siteQuery::contact, false);
    }

    @RequestMapping(value = "/changelog", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> changelog(HttpServletRequest request) {
        loose(request);
        return responder.json(request, cache("site", "site:changelog", 300, 300, 300, false),
                "site-changelog", siteQuery::changelog, false);
    }

    @RequestMapping(value = "/stats", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> stats(HttpServletRequest request) {
        loose(request);
        return responder.json(request, cache("site", "site:stats", 300, 300, 300, false),
                "site-stats", siteQuery::stats, false);
    }

    @RequestMapping(value = "/timeline", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> timeline(HttpServletRequest request) {
        Map<String, String> q = loose(request);
        int limit = clampedInt(q.get("limit"), 1, 40, 20);
        boolean english = "en".equalsIgnoreCase(q.get("lang"));
        String key = "site:timeline:" + String.join("|", safe(q.get("channel")),
                safe(q.get("category")), safe(q.get("tag")), safe(q.get("cursor")),
                String.valueOf(limit), english ? "en" : "zh");
        return responder.json(request, listCache(q, key),
                "site-timeline", () -> siteQuery.timeline(q.get("channel"), q.get("category"),
                        q.get("tag"), q.get("cursor"), limit, english), false);
    }

    @RequestMapping(value = "/pool", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> pool(HttpServletRequest request) {
        Map<String, String> q = loose(request);
        int page = clampedInt(q.get("page"), 1, 50, 1);
        boolean english = "en".equalsIgnoreCase(q.get("lang"));
        String key = "site:pool:" + String.join("|", safe(q.get("channel")),
                safe(q.get("category")), safe(q.get("tag")), safe(q.get("q")),
                safe(q.get("tab")), String.valueOf(page), english ? "en" : "zh");
        return responder.json(request, listCache(q, key),
                "site-pool", () -> siteQuery.pool(q.get("channel"), q.get("category"),
                        q.get("tag"), q.get("q"), q.get("tab"), page, english), false);
    }

    @RequestMapping(value = "/items/availability",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> availability(HttpServletRequest request) {
        Map<String, String> q = loose(request);
        List<String> ids = splitCsv(q.get("ids"), ID_PATTERN, 500);
        Map<String, ItemAvailability> payload = siteQuery.availability(ids);
        return responder.noStoreJson(payload);
    }

    @RequestMapping(value = "/items/{id}", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> item(@PathVariable String id, HttpServletRequest request) {
        Map<String, String> q = loose(request);
        boolean english = "en".equalsIgnoreCase(q.get("lang"));
        String suffix = english ? ":en" : "";
        return responder.jsonAged(request,
                CacheSpec.cached("site:item:" + id + suffix, "items", 60, 60, 300, true),
                "site-item", () -> siteQuery.itemDetail(id, false, english),
                value -> itemCache("site:item:" + id + suffix, (SiteItemDetail) value), false);
    }

    @RequestMapping(value = "/items/{id}/original",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> itemOriginal(@PathVariable String id,
                                               HttpServletRequest request) {
        Map<String, String> q = loose(request);
        boolean english = "en".equalsIgnoreCase(q.get("lang"));
        String suffix = english ? ":en" : "";
        return responder.jsonAged(request,
                CacheSpec.cached("site:item-original:" + id + suffix, "items", 60, 60, 300, true),
                "site-item-original", () -> siteQuery.itemDetail(id, true, english),
                value -> itemCache("site:item-original:" + id + suffix,
                        (SiteItemDetail) value), false);
    }

    @RequestMapping(value = "/items/{id}/markdown",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> itemMarkdown(@PathVariable String id,
                                               HttpServletRequest request) {
        loose(request);
        MarkdownExport export = siteQuery.itemMarkdown(id).orElse(null);
        if (export == null) {
            return ResponseEntity.status(404)
                    .contentType(TEXT)
                    .header(HttpHeaders.CACHE_CONTROL, "public, max-age=60")
                    .body("Not found".getBytes(StandardCharsets.UTF_8));
        }
        ResponseEntity<byte[]> response = responder.text(request,
                cache("items", "site:item-markdown:" + id, 300, 300, 3600, true),
                "text/markdown; charset=utf-8", "site-item-md", export::body, false, true);
        HttpHeaders headers = new HttpHeaders();
        headers.putAll(response.getHeaders());
        headers.set(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"" + export.filename() + "\"");
        headers.set("X-Robots-Tag", "noindex");
        headers.set(HttpHeaders.LINK,
                "<" + properties.getSiteUrl() + "/hotspot/items/" + id + ">; rel=\"canonical\"");
        return new ResponseEntity<>(response.getBody(), headers, response.getStatusCode());
    }

    @RequestMapping(value = "/hot", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> hot(HttpServletRequest request) {
        loose(request);
        return responder.json(request, cache("lists", "site:hot", 30, 30, 30, false),
                "site-hot", siteQuery::hot, false);
    }

    @RequestMapping(value = "/stories", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> stories(HttpServletRequest request) {
        Map<String, String> q = loose(request);
        String raw = q.get("page");
        int page;
        if (raw == null || raw.isBlank()) {
            page = 1;
        } else if (!raw.matches("\\d{1,6}")) {
            throw notFound("stories page not found");
        } else {
            page = Integer.parseInt(raw);
        }
        int sMaxAge = page > 1 ? 60 : 300;
        String key = "site:stories:" + page;
        return responder.json(request, cache("stories", key, 60, 60, sMaxAge, false),
                "site-stories", () -> storyQuery.archive(page), false);
    }

    @RequestMapping(value = "/stories/{publicId}",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> story(@PathVariable String publicId,
                                        HttpServletRequest request) {
        loose(request);
        return responder.json(request, cache("stories", "site:story:" + publicId,
                60, 60, 60, false), "site-story", () -> storyQuery.detail(publicId), false);
    }

    @RequestMapping(value = "/stories/{publicId}/followups",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> followups(@PathVariable String publicId,
                                            HttpServletRequest request) {
        Map<String, String> q = loose(request);
        List<String> exclude = splitCsv(q.get("exclude"), ID_PATTERN, 8);
        StoryFollowupsResponse payload = siteQuery.followups(publicId, exclude);
        return responder.noStoreJson(payload);
    }

    @RequestMapping(value = "/groups/{factId}/reports",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> groupReports(@PathVariable String factId,
                                               HttpServletRequest request) {
        Map<String, String> q = loose(request);
        List<String> also = splitCsv(q.get("also"), ID_PATTERN, 7);
        boolean english = "en".equalsIgnoreCase(q.get("lang"));
        GroupReportsResponse payload = siteQuery.groupReports(factId, also,
                q.get("channel"), q.get("category"), q.get("tag"), english);
        return responder.noStoreJson(payload);
    }

    @RequestMapping(value = "/topics", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> topics(HttpServletRequest request) {
        loose(request);
        return responder.json(request, cache("topics", "site:topics", 300, 300, 300, false),
                "site-topics", topicService::topics, false);
    }

    @RequestMapping(value = "/topics/{slug}",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> topic(@PathVariable String slug,
                                        HttpServletRequest request) {
        Map<String, String> q = loose(request);
        String raw = q.get("page");
        int page;
        if (raw == null || raw.isBlank()) {
            page = 1;
        } else if (!raw.matches("\\d{1,6}")) {
            throw notFound("topic page not found");
        } else {
            page = Integer.parseInt(raw);
        }
        int sMaxAge = page == 1 ? 3600 : 300;
        return responder.json(request, cache("topics", "site:topic:" + slug + ":" + page,
                300, 300, sMaxAge, false), "site-topic",
                () -> topicService.topicPage(slug, page), false);
    }

    @RequestMapping(value = "/search/suggestions",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> suggestions(HttpServletRequest request) {
        loose(request);
        return responder.json(request, cache("lists", "site:suggestions",
                30, 30, 30, true), "site-suggestions", topicService::suggestions, false);
    }

    @RequestMapping(value = "/reports/{kind}",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> reportIndex(@PathVariable String kind,
                                              HttpServletRequest request) {
        loose(request);
        return responder.json(request, cache("reports", "site:reports:" + kind,
                60, 60, 60, false), "site-reports", () -> reportQuery.index(kind), false);
    }

    @RequestMapping(value = "/reports/{kind}/latest-page",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> reportLatestPage(@PathVariable String kind,
                                                   HttpServletRequest request) {
        loose(request);
        return responder.json(request, cache("reports", "site:report-latest:" + kind,
                60, 60, 60, false), "site-report-latest",
                () -> reportQuery.latestPage(kind), false);
    }

    @RequestMapping(value = "/reports/{kind}/navigation/{key}",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> reportNavigation(@PathVariable String kind,
                                                   @PathVariable String key,
                                                   HttpServletRequest request) {
        loose(request);
        return responder.json(request, cache("reports",
                "site:report-nav:" + kind + ":" + key, 60, 60, 60, false),
                "site-report-nav", () -> reportQuery.navigation(kind, key), false);
    }

    @RequestMapping(value = "/reports/daily/months/{month}",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> reportMonth(@PathVariable String month,
                                              HttpServletRequest request) {
        loose(request);
        return responder.json(request, cache("reports", "site:report-month:" + month,
                60, 60, 60, false), "site-report-month",
                () -> reportQuery.month(month), false);
    }

    @RequestMapping(value = "/reports/{kind}/{key}",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> report(@PathVariable String kind, @PathVariable String key,
                                         HttpServletRequest request) {
        loose(request);
        String cacheKey = "site:report:" + kind + ":" + key;
        return responder.jsonAged(request,
                CacheSpec.cached(cacheKey, "reports", 120, 120, 300, true),
                "site-report", () -> reportQuery.detail(kind, key),
                value -> reportCache(kind, key, (ReportDetail) value), false);
    }

    @RequestMapping(value = "/**", method = {RequestMethod.POST, RequestMethod.PUT,
            RequestMethod.PATCH, RequestMethod.DELETE})
    public ResponseEntity<byte[]> methodNotAllowed(HttpServletRequest request) {
        return responder.methodNotAllowed(request, ALLOW);
    }

    @RequestMapping(value = "/**", method = RequestMethod.OPTIONS)
    public ResponseEntity<Void> options() {
        return responder.options(ALLOW, false, null);
    }

    @ExceptionHandler(HotspotPublicException.class)
    public ResponseEntity<byte[]> onPublicException(HotspotPublicException exception,
                                                    HttpServletRequest request) {
        if (exception.code() == HotspotPublicException.Code.WITHDRAWN) {
            return responder.problem(exception, request,
                    "public, max-age=60, s-maxage=3600");
        }
        return responder.problem(exception, request);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<byte[]> onMethodNotAllowed(HttpServletRequest request) {
        return responder.methodNotAllowed(request, ALLOW);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<byte[]> onUnexpected(Exception exception,
                                               HttpServletRequest request) {
        return responder.problem(new HotspotPublicException(
                        HotspotPublicException.Code.TEMPORARILY_UNAVAILABLE,
                        "temporarily unavailable", 10),
                request, "no-store");
    }

    private static Map<String, String> loose(HttpServletRequest request) {
        String rawQuery = request.getQueryString();
        if (containsNul(rawQuery)) {
            throw invalid("Query parameters must not contain NUL.");
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String[]> entry : request.getParameterMap().entrySet()) {
            String[] values = entry.getValue();
            if (values == null || values.length == 0) {
                out.put(entry.getKey(), "");
                continue;
            }
            String value = values[0] == null ? "" : values[0];
            if (containsNul(value)) {
                throw invalid("Query parameters must not contain NUL.");
            }
            out.put(entry.getKey(), value);
        }
        return out;
    }

    private static boolean containsNul(String raw) {
        if (raw == null) {
            return false;
        }
        String probe = raw;
        for (int i = 0; i < 3; i++) {
            if (probe.indexOf('\0') >= 0) {
                return true;
            }
            try {
                String decoded = java.net.URLDecoder.decode(probe, StandardCharsets.UTF_8);
                if (decoded.equals(probe)) {
                    return false;
                }
                probe = decoded;
            } catch (IllegalArgumentException e) {
                return false;
            }
        }
        return probe.indexOf('\0') >= 0;
    }

    private static int clampedInt(String raw, int min, int max, int defaultValue) {
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(raw.trim());
            return Math.min(max, Math.max(min, parsed));
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private static List<String> splitCsv(String raw, Pattern allowed, int max) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String part : raw.split(",")) {
            String value = part.trim();
            if (value.isEmpty() || !allowed.matcher(value).matches()) {
                continue;
            }
            out.add(value);
            if (out.size() >= max) {
                break;
            }
        }
        return List.copyOf(out);
    }

    /**
     * 列表读的缓存策略：页面「刷新」按钮带 refresh=1 时绕开服务端 60 秒缓存真重查，
     * 否则点刷新拿到的是同一份缓存快照，看起来像没生效。
     */
    private static CacheSpec listCache(Map<String, String> q, String key) {
        if ("1".equals(q.get("refresh"))) {
            return CacheSpec.none();
        }
        return cache("lists", key, 60, 60, 60, false);
    }

    private static CacheSpec cache(String scope, String key, int ttl, int maxAge,
                                   int sMaxAge, boolean mustRevalidate) {
        return CacheSpec.cached(key, scope, ttl, maxAge, sMaxAge, mustRevalidate);
    }

    private static CacheSpec itemCache(String key, SiteItemDetail detail) {
        Instant anchor = parse(detail.timelineAt() != null ? detail.timelineAt()
                : detail.publishedAt());
        boolean old = anchor != null && Duration.between(anchor, Instant.now()).toHours() >= 24;
        return old
                ? CacheSpec.cached(key, "items", 300, 300, 3600, true)
                : CacheSpec.cached(key, "items", 60, 60, 300, true);
    }

    private static CacheSpec reportCache(String kind, String key, ReportDetail detail) {
        Instant generated = parse(detail.generatedAt());
        boolean old = generated != null
                && Duration.between(generated, Instant.now()).toHours() >= 24;
        String cacheKey = "site:report:" + kind + ":" + key;
        return old
                ? CacheSpec.cached(cacheKey, "reports", 300, 300, 3600, true)
                : CacheSpec.cached(cacheKey, "reports", 120, 120, 300, true);
    }

    private static Instant parse(String iso) {
        if (iso == null || iso.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(iso);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static HotspotPublicException invalid(String message) {
        return new HotspotPublicException(HotspotPublicException.Code.INVALID_REQUEST, message);
    }

    private static HotspotPublicException notFound(String message) {
        return new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND, message);
    }
}
