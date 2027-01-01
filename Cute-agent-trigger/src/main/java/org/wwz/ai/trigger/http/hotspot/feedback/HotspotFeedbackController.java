package org.wwz.ai.trigger.http.hotspot.feedback;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartException;
import org.wwz.ai.application.hotspot.feedback.HotspotFeedbackService;
import org.wwz.ai.application.hotspot.feedback.HotspotFeedbackService.Rejection;
import org.wwz.ai.application.hotspot.feedback.HotspotFeedbackService.SubmitResult;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 匿名读者反馈入口：multipart 提交、截图上传、限流/封禁与 Problem JSON。
 */
@RestController
@RequestMapping({"/api/hotspot/site/feedback", "/api/feed/site/feedback"})
public class HotspotFeedbackController {

    private static final MediaType PROBLEM = MediaType.APPLICATION_PROBLEM_JSON;
    private static final Logger log = LoggerFactory.getLogger(HotspotFeedbackController.class);

    private final HotspotFeedbackService service;
    private final ObjectMapper objectMapper;

    public HotspotFeedbackController(HotspotFeedbackService service, ObjectMapper objectMapper) {
        this.service = service;
        this.objectMapper = objectMapper;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<byte[]> submit(
            @RequestParam(value = "content", required = false) String content,
            @RequestParam(value = "email", required = false) String email,
            @RequestParam(value = "pageUrl", required = false) String pageUrl,
            @RequestParam(value = "kind", required = false) String kind,
            @RequestPart(value = "screenshot", required = false) MultipartFile screenshot,
            HttpServletRequest request) throws IOException {
        byte[] bytes = screenshot == null || screenshot.isEmpty() ? null : screenshot.getBytes();
        SubmitResult result = service.submit(new HotspotFeedbackService.Input(
                content, email, pageUrl, kind, bytes,
                clientAddress(request), request.getHeader(HttpHeaders.USER_AGENT)));
        if (result.isRejected()) {
            return problem(result.rejection().status(), result.rejection().code(),
                    titleOf(result.rejection().status()), result.rejection().message(),
                    result.rejection().retryAfterSeconds(), request);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", result.id());
        return ResponseEntity.status(201)
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Request-Id", HotspotPublicResponder.requestId(request))
                .body(objectMapper.writeValueAsBytes(body));
    }

    @ExceptionHandler({MultipartException.class, org.springframework.web.multipart.support.MissingServletRequestPartException.class,
            org.springframework.web.bind.MissingServletRequestParameterException.class})
    public ResponseEntity<byte[]> onBadMultipart(Exception exception, HttpServletRequest request) {
        return problem(400, "invalid_request", "Bad request",
                "提交的数据不完整，请重新发送。", null, request);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<byte[]> onUnexpected(Exception exception, HttpServletRequest request) {
        log.error("feedback submit failed", exception);
        return problem(503, "temporarily_unavailable", "Temporarily unavailable",
                "暂时无法提交，请稍后再试。", 30, request);
    }

    private ResponseEntity<byte[]> problem(int status, String code, String title, String detail,
                                           Integer retryAfter, HttpServletRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "/problems/" + code.replace('_', '-'));
        body.put("title", title);
        body.put("status", status);
        body.put("detail", detail);
        body.put("code", code);
        body.put("requestId", HotspotPublicResponder.requestId(request));
        if (retryAfter != null) {
            body.put("retryAfter", retryAfter);
        }
        try {
            ResponseEntity.BodyBuilder builder = ResponseEntity.status(status)
                    .cacheControl(CacheControl.noStore())
                    .contentType(PROBLEM)
                    .header("X-Request-Id", HotspotPublicResponder.requestId(request));
            if (retryAfter != null) {
                builder.header(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfter));
            }
            return builder.body(objectMapper.writeValueAsBytes(body));
        } catch (Exception e) {
            throw new IllegalStateException("failed to serialize feedback problem", e);
        }
    }

    private static String titleOf(int status) {
        return switch (status) {
            case 400 -> "Bad request";
            case 403 -> "Forbidden";
            case 429 -> "Too many requests";
            default -> "Error";
        };
    }

    private static String clientAddress(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            String first = forwarded.split(",")[0].trim();
            if (!first.isEmpty()) {
                return first;
            }
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        return request.getRemoteAddr() == null ? "unknown" : request.getRemoteAddr();
    }
}
