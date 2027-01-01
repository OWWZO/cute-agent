package org.wwz.ai.trigger.http.hotspot.agent;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.api.hotspot.v1.HotspotV1Dtos;
import org.wwz.ai.application.hotspot.agent.HotspotAgentAnswerService;
import org.wwz.ai.application.hotspot.publication.HotspotPublicException;
import org.wwz.ai.application.hotspot.publication.HotspotV1QueryService;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder.CacheSpec;
import org.wwz.ai.trigger.http.hotspot.support.HotspotQueryParams;
import org.wwz.ai.types.hotspot.enums.ReportKind;

import java.util.Map;
import java.util.Set;

/**
 * Agent Markdown 出口：与 MCP 工具同源，只读公开投影。
 */
@RestController
@RequestMapping({"/api/hotspot/v1/agent", "/api/feed/v1/agent"})
public class HotspotAgentController {

    private static final String MARKDOWN = "text/markdown; charset=utf-8";
    private static final String ALLOW = "GET, HEAD, OPTIONS";
    private static final Set<String> NONE = Set.of();
    private static final Set<String> LIST_KEYS = Set.of("window", "mode", "category", "limit");
    private static final Set<String> SEARCH_KEYS = Set.of("q", "window", "category", "limit");
    private static final Set<String> HOT_KEYS = Set.of("limit");
    private static final Set<String> STORY_KEYS = Set.of("limit");
    private static final Set<String> WINDOWS = Set.of("24h", "7d");
    private static final Set<String> MODES = Set.of("selected", "all");

    private final HotspotV1QueryService queryService;
    private final HotspotAgentAnswerService answerService;
    private final HotspotPublicResponder responder;

    public HotspotAgentController(HotspotV1QueryService queryService,
                                  HotspotAgentAnswerService answerService,
                                  HotspotPublicResponder responder) {
        this.queryService = queryService;
        this.answerService = answerService;
        this.responder = responder;
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> guide(HttpServletRequest request) {
        HotspotQueryParams.strict(request, NONE);
        return responder.text(request,
                CacheSpec.cached("agent:guide", "all", 300, 300, 0, true),
                MARKDOWN, "agent-guide", answerService::guide, false, true);
    }

    @RequestMapping(value = "/latest", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> latest(HttpServletRequest request) {
        Map<String, String> params = HotspotQueryParams.strict(request, LIST_KEYS);
        String window = HotspotQueryParams.enumParam(params, "window", WINDOWS, "24h");
        String mode = HotspotQueryParams.enumParam(params, "mode", MODES, "selected");
        String category = HotspotQueryParams.optional(params, "category");
        int limit = HotspotQueryParams.intParam(params, "limit", 1,
                HotspotAgentAnswerService.AGENT_ITEM_MAX,
                HotspotAgentAnswerService.AGENT_ITEM_DEFAULT);
        String key = "agent:latest:" + String.join("|", window, mode,
                String.valueOf(category), String.valueOf(limit));
        return responder.text(request, CacheSpec.cached(key, "lists", 60, 60, 60, true),
                MARKDOWN, "agent-latest", () -> answerService.latest(
                        queryService.items(mode, window, "timeline", category, null, limit,
                                null), window, mode, category, limit), false, true);
    }

    @RequestMapping(value = "/search", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> search(HttpServletRequest request) {
        Map<String, String> params = HotspotQueryParams.strict(request, SEARCH_KEYS);
        String q = HotspotQueryParams.required(params, "q").trim();
        int length = q.codePointCount(0, q.length());
        if (length < 2 || length > 200) {
            throw new HotspotPublicException(HotspotPublicException.Code.INVALID_REQUEST,
                    "q must contain 2 to 200 characters.");
        }
        String window = HotspotQueryParams.enumParam(params, "window", WINDOWS, "7d");
        String category = HotspotQueryParams.optional(params, "category");
        int limit = HotspotQueryParams.intParam(params, "limit", 1,
                HotspotAgentAnswerService.AGENT_ITEM_MAX,
                HotspotAgentAnswerService.AGENT_ITEM_DEFAULT);
        String key = "agent:search:" + String.join("|", q, window,
                String.valueOf(category), String.valueOf(limit));
        return responder.text(request, CacheSpec.cached(key, "lists", 60, 60, 60, true),
                MARKDOWN, "agent-search", () -> {
                    HotspotV1Dtos.V1ItemsResponse picks = queryService.items("selected",
                            window, "timeline", category, q, limit, null);
                    boolean expanded = picks.items().isEmpty();
                    HotspotV1Dtos.V1ItemsResponse payload = expanded
                            ? queryService.items("all", window, "timeline", category, q,
                                    limit, null)
                            : picks;
                    return answerService.search(payload, q, window, category, expanded);
                }, false, true);
    }

    @RequestMapping(value = "/hot", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> hot(HttpServletRequest request) {
        Map<String, String> params = HotspotQueryParams.strict(request, HOT_KEYS);
        int limit = HotspotQueryParams.intParam(params, "limit", 1, 10, 10);
        return responder.text(request,
                CacheSpec.cached("agent:hot:" + limit, "lists", 60, 60, 60, true),
                MARKDOWN, "agent-hot", () -> answerService.hot(
                        queryService.hotTopics(limit), limit,
                        HotspotAgentAnswerService.Via.HTTP), false, true);
    }

    @RequestMapping(value = "/stories/{publicId}",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> story(@PathVariable String publicId,
                                        HttpServletRequest request) {
        Map<String, String> params = HotspotQueryParams.strict(request, STORY_KEYS);
        int limit = HotspotQueryParams.intParam(params, "limit", 1, 50, 20);
        if (publicId.length() > 128) {
            throw new HotspotPublicException(HotspotPublicException.Code.NOT_FOUND,
                    "没有这个公开事件。只使用热点结果里给出的「来龙去脉」地址，不要猜。");
        }
        return responder.text(request,
                CacheSpec.cached("agent:story:" + publicId + ":" + limit, "stories",
                        60, 60, 60, true),
                MARKDOWN, "agent-story", () -> answerService.story(
                        queryService.story(publicId), limit,
                        HotspotAgentAnswerService.Via.HTTP), false, true);
    }

    @RequestMapping(value = "/daily", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> dailyLatest(HttpServletRequest request) {
        HotspotQueryParams.strict(request, NONE);
        return responder.text(request,
                CacheSpec.cached("agent:daily:latest", "reports", 60, 60, 60, true),
                MARKDOWN, "agent-daily", () -> answerService.daily(
                        queryService.dailyLatest(), HotspotAgentAnswerService.Via.HTTP),
                false, true);
    }

    @RequestMapping(value = "/daily/{date}", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> daily(@PathVariable String date, HttpServletRequest request) {
        HotspotQueryParams.strict(request, NONE);
        return responder.text(request,
                CacheSpec.cached("agent:daily:" + date, "reports", 300, 300, 3600, true),
                MARKDOWN, "agent-daily", () -> answerService.daily(
                        queryService.daily(date), HotspotAgentAnswerService.Via.HTTP),
                false, true);
    }

    @RequestMapping(value = "/weekly", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> weeklyLatest(HttpServletRequest request) {
        HotspotQueryParams.strict(request, NONE);
        return responder.text(request,
                CacheSpec.cached("agent:weekly:latest", "reports", 300, 300, 600, true),
                MARKDOWN, "agent-weekly", () -> answerService.period(
                        queryService.weeklyLatest(), ReportKind.WEEKLY,
                        HotspotAgentAnswerService.Via.HTTP), false, true);
    }

    @RequestMapping(value = "/weekly/{week}", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> weekly(@PathVariable String week, HttpServletRequest request) {
        HotspotQueryParams.strict(request, NONE);
        return responder.text(request,
                CacheSpec.cached("agent:weekly:" + week, "reports", 300, 300, 3600, true),
                MARKDOWN, "agent-weekly", () -> answerService.period(
                        queryService.weekly(week), ReportKind.WEEKLY,
                        HotspotAgentAnswerService.Via.HTTP), false, true);
    }

    @RequestMapping(value = "/monthly", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> monthlyLatest(HttpServletRequest request) {
        HotspotQueryParams.strict(request, NONE);
        return responder.text(request,
                CacheSpec.cached("agent:monthly:latest", "reports", 300, 300, 600, true),
                MARKDOWN, "agent-monthly", () -> answerService.period(
                        queryService.monthlyLatest(), ReportKind.MONTHLY,
                        HotspotAgentAnswerService.Via.HTTP), false, true);
    }

    @RequestMapping(value = "/monthly/{month}", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<byte[]> monthly(@PathVariable String month, HttpServletRequest request) {
        HotspotQueryParams.strict(request, NONE);
        return responder.text(request,
                CacheSpec.cached("agent:monthly:" + month, "reports", 300, 300, 3600, true),
                MARKDOWN, "agent-monthly", () -> answerService.period(
                        queryService.monthly(month), ReportKind.MONTHLY,
                        HotspotAgentAnswerService.Via.HTTP), false, true);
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
        String cache = exception.code() == HotspotPublicException.Code.NOT_FOUND
                ? "public, max-age=60" : "no-store";
        return responder.problem(exception, request, cache);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<byte[]> onMethodNotAllowed(HttpServletRequest request) {
        return responder.methodNotAllowed(request, ALLOW);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<byte[]> onUnexpected(Exception exception, HttpServletRequest request) {
        return responder.problem(503, "temporarily_unavailable", "Temporarily unavailable",
                "The Agent guide is temporarily unavailable.", request, "no-store");
    }
}
