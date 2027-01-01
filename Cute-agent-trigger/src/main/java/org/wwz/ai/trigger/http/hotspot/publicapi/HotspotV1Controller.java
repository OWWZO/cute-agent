package org.wwz.ai.trigger.http.hotspot.publicapi;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos;
import org.wwz.ai.application.hotspot.publication.HotspotPublicException;
import org.wwz.ai.application.hotspot.publication.HotspotSelectedSyncService;
import org.wwz.ai.application.hotspot.publication.HotspotV1QueryService;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder.CacheSpec;
import org.wwz.ai.trigger.http.hotspot.support.HotspotQueryParams;

import java.util.Map;
import java.util.Set;

/**
 * 公开 API v1：匿名只读、严格参数、弱 ETag/304 和 Problem JSON。
 */
@RestController
@RequestMapping({"/api/hotspot/v1", "/api/feed/v1"})
public class HotspotV1Controller {

    private static final Set<String> ITEM_KEYS = Set.of(
            "mode", "window", "by", "category", "q", "limit", "cursor");
    private static final Set<String> NONE = Set.of();
    private static final Set<String> LIMIT_KEYS = Set.of("limit");
    private static final Set<String> SNAPSHOT_KEYS = Set.of("fields", "limit", "page");
    private static final Set<String> CHANGES_KEYS = Set.of("cursor", "limit");
    private static final Set<String> MODES = Set.of("selected", "all");
    private static final Set<String> WINDOWS = Set.of("24h", "7d");
    private static final Set<String> ORDERINGS = Set.of("timeline", "published");
    private static final Set<String> FIELDS = Set.of("default", "minimal");
    private static final String ALLOW = "GET, HEAD, OPTIONS";

    private final HotspotV1QueryService queryService;
    private final HotspotSelectedSyncService selectedSyncService;
    private final HotspotPublicResponder responder;

    public HotspotV1Controller(HotspotV1QueryService queryService,
                               HotspotSelectedSyncService selectedSyncService,
                               HotspotPublicResponder responder) {
        this.queryService = queryService;
        this.selectedSyncService = selectedSyncService;
        this.responder = responder;
    }

    @RequestMapping(value = "/items", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> items(HttpServletRequest request) {
        Map<String, String> params = HotspotQueryParams.strict(request, ITEM_KEYS);
        String mode = HotspotQueryParams.enumParam(params, "mode", MODES, "selected");
        String window = HotspotQueryParams.enumParam(params, "window", WINDOWS, "7d");
        String by = HotspotQueryParams.enumParam(params, "by", ORDERINGS, "timeline");
        String category = HotspotQueryParams.optional(params, "category");
        String q = params.get("q");
        if (q != null) {
            int length = q.trim().codePointCount(0, q.trim().length());
            if (length < 2 || length > 200) {
                throw new HotspotPublicException(HotspotPublicException.Code.INVALID_REQUEST,
                        "q must contain 2 to 200 characters.");
            }
        }
        int limit = HotspotQueryParams.intParam(params, "limit", 1, 100, 50);
        String cursor = HotspotQueryParams.optional(params, "cursor");
        String key = "v1:items:" + String.join("|", mode, window, by,
                String.valueOf(category), String.valueOf(q), String.valueOf(limit),
                String.valueOf(cursor));
        return responder.json(request, cache("lists", key, 60, 60, 60),
                "v1-items", () -> queryService.items(mode, window, by, category, q, limit,
                        cursor), true);
    }

    @RequestMapping(value = "/hot-topics", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> hotTopics(HttpServletRequest request) {
        HotspotQueryParams.strict(request, NONE);
        return responder.json(request, cache("lists", "v1:hot-topics", 60, 60, 60),
                "v1-hot", queryService::hotTopics, true);
    }

    @RequestMapping(value = "/stories/{publicId}", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> story(@PathVariable String publicId,
                                        HttpServletRequest request) {
        HotspotQueryParams.strict(request, NONE);
        return responder.json(request, cache("stories", "v1:story:" + publicId, 60, 60, 60),
                "v1-story", () -> queryService.storyExact(publicId), true);
    }

    @RequestMapping(value = "/dailies", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> dailies(HttpServletRequest request) {
        Map<String, String> params = HotspotQueryParams.strict(request, LIMIT_KEYS);
        int limit = HotspotQueryParams.intParam(params, "limit", 1, 180, 30);
        return responder.json(request, cache("reports", "v1:dailies:" + limit, 60, 60, 60),
                "v1-dailies", () -> queryService.dailies(limit), true);
    }

    @RequestMapping(value = "/dailies/latest", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> dailyLatest(HttpServletRequest request) {
        HotspotQueryParams.strict(request, NONE);
        return responder.json(request, cache("reports", "v1:daily:latest", 60, 60, 60),
                "v1-daily", queryService::dailyLatest, true);
    }

    @RequestMapping(value = "/dailies/{date}", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> daily(@PathVariable String date, HttpServletRequest request) {
        HotspotQueryParams.strict(request, NONE);
        return responder.json(request, cache("reports", "v1:daily:" + date, 300, 300, 3600),
                "v1-daily", () -> queryService.daily(date), true);
    }

    @RequestMapping(value = "/weeklies", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> weeklies(HttpServletRequest request) {
        Map<String, String> params = HotspotQueryParams.strict(request, LIMIT_KEYS);
        int limit = HotspotQueryParams.intParam(params, "limit", 1, 60, 12);
        return responder.json(request, cache("reports", "v1:weeklies:" + limit, 300, 300, 600),
                "v1-weeklies", () -> queryService.weeklies(limit), true);
    }

    @RequestMapping(value = "/weeklies/latest", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> weeklyLatest(HttpServletRequest request) {
        HotspotQueryParams.strict(request, NONE);
        return responder.json(request, cache("reports", "v1:weekly:latest", 300, 300, 600),
                "v1-weekly", queryService::weeklyLatest, true);
    }

    @RequestMapping(value = "/weeklies/{week}", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> weekly(@PathVariable String week, HttpServletRequest request) {
        HotspotQueryParams.strict(request, NONE);
        return responder.json(request, cache("reports", "v1:weekly:" + week, 300, 300, 3600),
                "v1-weekly", () -> queryService.weekly(week), true);
    }

    @RequestMapping(value = "/monthlies", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> monthlies(HttpServletRequest request) {
        Map<String, String> params = HotspotQueryParams.strict(request, LIMIT_KEYS);
        int limit = HotspotQueryParams.intParam(params, "limit", 1, 60, 12);
        return responder.json(request, cache("reports", "v1:monthlies:" + limit, 300, 300, 600),
                "v1-monthlies", () -> queryService.monthlies(limit), true);
    }

    @RequestMapping(value = "/monthlies/latest", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> monthlyLatest(HttpServletRequest request) {
        HotspotQueryParams.strict(request, NONE);
        return responder.json(request, cache("reports", "v1:monthly:latest", 300, 300, 600),
                "v1-monthly", queryService::monthlyLatest, true);
    }

    @RequestMapping(value = "/monthlies/{month}", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> monthly(@PathVariable String month, HttpServletRequest request) {
        HotspotQueryParams.strict(request, NONE);
        return responder.json(request, cache("reports", "v1:monthly:" + month, 300, 300, 3600),
                "v1-monthly", () -> queryService.monthly(month), true);
    }

    @RequestMapping(value = "/selected/snapshot", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> selectedSnapshot(HttpServletRequest request) {
        Map<String, String> params = HotspotQueryParams.strict(request, SNAPSHOT_KEYS);
        String fields = HotspotQueryParams.enumParam(params, "fields", FIELDS, "default");
        int limit = HotspotQueryParams.intParam(params, "limit", 1, 1000, 500);
        String page = HotspotQueryParams.optional(params, "page");
        String key = "v1:selected:snapshot:" + fields + ":" + limit + ":" + page;
        return responder.json(request, cache("all", key, 300, 300, 300),
                "v1-selected", () -> selectedSyncService.snapshot(fields, limit, page), true);
    }

    @RequestMapping(value = "/selected/changes", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> selectedChanges(HttpServletRequest request) {
        Map<String, String> params = HotspotQueryParams.strict(request, CHANGES_KEYS);
        String cursor = HotspotQueryParams.optional(params, "cursor");
        int limit = HotspotQueryParams.intParam(params, "limit", 1, 100, 100);
        String key = "v1:selected:changes:" + cursor + ":" + limit;
        return responder.json(request, cache("all", key, 60, 60, 60),
                "v1-changes", () -> selectedSyncService.changes(cursor, limit), true);
    }

    @RequestMapping(value = "/**", method = {RequestMethod.POST, RequestMethod.PUT,
            RequestMethod.PATCH, RequestMethod.DELETE})
    public ResponseEntity<byte[]> methodNotAllowed(HttpServletRequest request) {
        return responder.methodNotAllowed(request, ALLOW);
    }

    @RequestMapping(value = "/**", method = RequestMethod.OPTIONS)
    public ResponseEntity<Void> options() {
        return responder.options(ALLOW, true, "public, max-age=86400");
    }

    @ExceptionHandler(HotspotPublicException.class)
    public ResponseEntity<byte[]> onPublicException(HotspotPublicException exception,
                                                    HttpServletRequest request) {
        return responder.problem(exception, request);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<byte[]> onMethodNotAllowed(HttpServletRequest request) {
        return responder.methodNotAllowed(request, ALLOW);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<byte[]> onUnexpected(Exception exception, HttpServletRequest request) {
        return responder.problem(503, "temporarily_unavailable", "Temporarily unavailable",
                "The public API is temporarily unavailable.", request, "no-store");
    }

    private static CacheSpec cache(String scope, String key, int ttl, int maxAge, int sMaxAge) {
        return CacheSpec.cached(key, scope, ttl, maxAge, sMaxAge, true);
    }
}
