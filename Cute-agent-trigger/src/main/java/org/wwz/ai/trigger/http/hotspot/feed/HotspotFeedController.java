package org.wwz.ai.trigger.http.hotspot.feed;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.application.hotspot.feed.HotspotFeedService;
import org.wwz.ai.application.hotspot.feed.HotspotFeedService.ItemFeedKind;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder.CacheSpec;
import org.wwz.ai.types.hotspot.enums.ReportKind;

import java.nio.charset.StandardCharsets;

/**
 * RSS 信息流：无 CORS、弱 ETag、300 秒缓存，失败返回 503 text/plain。
 */
@RestController
@RequestMapping({"/api/hotspot", "/api/feed"})
public class HotspotFeedController {

    private static final String RSS_TYPE = "application/rss+xml; charset=utf-8";
    private static final String ALLOW = "GET, HEAD, OPTIONS";

    private final HotspotFeedService feedService;
    private final HotspotPublicResponder responder;

    public HotspotFeedController(HotspotFeedService feedService,
                                 HotspotPublicResponder responder) {
        this.feedService = feedService;
        this.responder = responder;
    }

    @RequestMapping(value = "/feed.xml", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> selected(HttpServletRequest request) {
        return itemFeed(request, ItemFeedKind.SELECTED, null);
    }

    @RequestMapping(value = "/feed/full.xml", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> selectedFull(HttpServletRequest request) {
        return itemFeed(request, ItemFeedKind.SELECTED_FULL, null);
    }

    @RequestMapping(value = "/feed/all.xml", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> all(HttpServletRequest request) {
        return itemFeed(request, ItemFeedKind.ALL, null);
    }

    @RequestMapping(value = "/feed/daily.xml", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> daily(HttpServletRequest request) {
        return reportFeed(request, ReportKind.DAILY);
    }

    @RequestMapping(value = "/feed/weekly.xml", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> weekly(HttpServletRequest request) {
        return reportFeed(request, ReportKind.WEEKLY);
    }

    @RequestMapping(value = "/feed/monthly.xml", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> monthly(HttpServletRequest request) {
        return reportFeed(request, ReportKind.MONTHLY);
    }

    @RequestMapping(value = "/feed/category/{file}",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> category(@PathVariable String file,
                                           HttpServletRequest request) {
        String slug = validCategory(file);
        if (slug == null) {
            return notFound();
        }
        return itemFeed(request, ItemFeedKind.SELECTED, slug);
    }

    @RequestMapping(value = "/feed/full/category/{file}",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> fullCategory(@PathVariable String file,
                                               HttpServletRequest request) {
        String slug = validCategory(file);
        if (slug == null) {
            return notFound();
        }
        return itemFeed(request, ItemFeedKind.SELECTED_FULL, slug);
    }

    @RequestMapping(value = {"/feed.xml", "/feed/**"},
            method = {RequestMethod.POST, RequestMethod.PUT, RequestMethod.PATCH,
                    RequestMethod.DELETE})
    public ResponseEntity<byte[]> methodNotAllowed(HttpServletRequest request) {
        return responder.methodNotAllowed(request, ALLOW);
    }

    @RequestMapping(value = {"/feed.xml", "/feed/**"}, method = RequestMethod.OPTIONS)
    public ResponseEntity<Void> options() {
        return responder.options(ALLOW, false, null);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<byte[]> onFailure(HttpServletRequest request) {
        return ResponseEntity.status(503)
                .header("Retry-After", "60")
                .header("Cache-Control", "no-store")
                .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                .body("Feed temporarily unavailable".getBytes(StandardCharsets.UTF_8));
    }

    private ResponseEntity<byte[]> itemFeed(HttpServletRequest request, ItemFeedKind kind,
                                            String category) {
        try {
            String key = "rss:" + kind.name().toLowerCase() + ":"
                    + (category == null ? "all" : category);
            return responder.text(request, CacheSpec.cached(key, "lists", 300, 300, 300, true),
                    RSS_TYPE, "rss", () -> feedService.itemFeed(kind, category), false, true);
        } catch (RuntimeException e) {
            return feedUnavailable();
        }
    }

    private ResponseEntity<byte[]> reportFeed(HttpServletRequest request, ReportKind kind) {
        try {
            String key = "rss:report:" + kind.value();
            return responder.text(request, CacheSpec.cached(key, "reports", 300, 300, 300, true),
                    RSS_TYPE, "rss", () -> feedService.reportFeed(kind), false, true);
        } catch (RuntimeException e) {
            return feedUnavailable();
        }
    }

    private static ResponseEntity<byte[]> feedUnavailable() {
        return ResponseEntity.status(503)
                .header("Retry-After", "60")
                .header("Cache-Control", "no-store")
                .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                .body("Feed temporarily unavailable".getBytes(StandardCharsets.UTF_8));
    }

    private String validCategory(String file) {
        if (file == null || !file.endsWith(".xml")) {
            return null;
        }
        String slug = file.substring(0, file.length() - 4);
        return feedService.isPublicCategory(slug) ? slug : null;
    }

    private static ResponseEntity<byte[]> notFound() {
        return ResponseEntity.status(404)
                .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                .body("Not found".getBytes(StandardCharsets.UTF_8));
    }
}
