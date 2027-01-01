package org.wwz.ai.trigger.http.hotspot.ingest;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.application.hotspot.ingest.HotspotIngestService;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 外部推送入口，独立 Bearer 鉴权与限流，不依赖用户登录态。
 */
@RestController
@RequestMapping({"/api/hotspot/ingest", "/api/feed/ingest"})
public class HotspotIngestController {

    private final HotspotIngestService ingestService;

    public HotspotIngestController(HotspotIngestService ingestService) {
        this.ingestService = ingestService;
    }

    @PostMapping("/items")
    public ResponseEntity<?> ingest(@RequestHeader(value = "Authorization", required = false) String authorization,
                                    @RequestBody(required = false) Map<String, Object> body,
                                    HttpServletRequest request) {
        String client = clientAddress(request);
        try {
            JSONObject payload = body == null ? null
                    : JSON.parseObject(JSON.toJSONString(body));
            int created = ingestService.ingest(authorization, client, payload);
            return json(200, Map.of("ok", true, "created", created));
        } catch (HotspotException e) {
            HotspotErrorCode code = e.getErrorCode();
            return switch (code) {
                case UNAUTHORIZED -> ResponseEntity.status(401)
                        .cacheControl(CacheControl.noStore())
                        .contentType(new MediaType(MediaType.TEXT_PLAIN, StandardCharsets.UTF_8))
                        .body("Unauthorized");
                case RATE_LIMITED -> ResponseEntity.status(429)
                        .cacheControl(CacheControl.noStore())
                        .header("Retry-After", "60")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(error("rate limited"));
                case PAYLOAD_TOO_LARGE -> json(413, error("items[] exceeds max "
                        + HotspotIngestService.MAX_ITEMS + " per request"));
                case CONFLICT -> json(409, error("source paused"));
                case INVALID_REQUEST -> json(400, error(e.getMessage()));
                default -> json(code.httpStatus(), error(e.getMessage()));
            };
        } catch (RuntimeException e) {
            return json(500, error("internal error"));
        }
    }

    private static Map<String, Object> error(String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", false);
        body.put("error", message == null || message.isBlank() ? "request failed" : message);
        return body;
    }

    private static ResponseEntity<Map<String, Object>> json(int status, Map<String, Object> body) {
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body);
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
