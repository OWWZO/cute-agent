package org.wwz.ai.trigger.http.events;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.application.agent.events.EventIngestApplicationService;
import org.wwz.ai.domain.agent.runtime.events.EventIngestResult;
import org.wwz.ai.domain.agent.runtime.events.InboundEvent;
import org.wwz.ai.trigger.config.EventGatewayProperties;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 内部事件入口：自家 Python 服务通过 HMAC 回调写入事件与 Inbox。
 */
@Slf4j
@RestController
@RequestMapping("/internal/events")
@RequiredArgsConstructor
public class InternalEventController {

    private final EventIngestApplicationService eventIngestService;
    private final EventGatewayProperties properties;

    @PostMapping("/ingest")
    public ResponseEntity<Map<String, Object>> ingest(
            @RequestHeader(value = "X-Cute-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-Cute-Nonce", required = false) String nonce,
            @RequestHeader(value = "X-Cute-Signature", required = false) String signature,
            @RequestBody(required = false) String rawBody) {
        ResponseEntity<Map<String, Object>> unauthorized = verify(timestamp, nonce, signature, rawBody);
        if (unauthorized != null) {
            return unauthorized;
        }
        JSONObject json;
        try {
            json = JSON.parseObject(rawBody);
        } catch (Exception e) {
            return error(400, "invalid JSON body");
        }
        if (json == null) {
            return error(400, "empty JSON body");
        }
        InboundEvent event = InboundEvent.fromJson(json);
        EventIngestResult result = eventIngestService.ingest(event, InboundEvent.TRUST_INTERNAL);
        return toResponse(result);
    }

    @PostMapping("/{eventId}/replay")
    public ResponseEntity<Map<String, Object>> replay(
            @PathVariable("eventId") String eventId,
            @RequestHeader(value = "X-Cute-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-Cute-Nonce", required = false) String nonce,
            @RequestHeader(value = "X-Cute-Signature", required = false) String signature,
            @RequestBody(required = false) String rawBody) {
        ResponseEntity<Map<String, Object>> unauthorized = verify(timestamp, nonce, signature, rawBody);
        if (unauthorized != null) {
            return unauthorized;
        }
        EventIngestResult result = eventIngestService.replayExternalEvent(eventId);
        if (result == null) {
            return error(404, "event not found: " + eventId);
        }
        return toResponse(result);
    }

    private ResponseEntity<Map<String, Object>> verify(String timestamp,
                                                       String nonce,
                                                       String signature,
                                                       String rawBody) {
        String secret = properties.getInternalSecret();
        if (StringUtils.isBlank(secret)) {
            return error(503, "internal event secret is not configured");
        }
        boolean verified = InternalEventSecurity.verify(
                timestamp, nonce, signature, rawBody, secret,
                properties.getTimestampWindowSeconds());
        if (!verified) {
            return error(401, "internal event signature verification failed");
        }
        return null;
    }

    private ResponseEntity<Map<String, Object>> toResponse(EventIngestResult result) {
        int status;
        switch (StringUtils.defaultString(result.getStatus())) {
            case EventIngestResult.STATUS_ROUTED, EventIngestResult.STATUS_DUPLICATE,
                 EventIngestResult.STATUS_IGNORED -> status = 200;
            case EventIngestResult.STATUS_REJECTED -> status = 400;
            default -> status = isTargetFailure(result.getErrorMessage()) ? 409 : 500;
        }
        return ResponseEntity.status(status).body(body(result));
    }

    private static boolean isTargetFailure(String errorMessage) {
        String message = StringUtils.defaultString(errorMessage);
        return message.contains("not found")
                || message.contains("no parent session")
                || message.contains("no valid target session");
    }

    static Map<String, Object> body(EventIngestResult result) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("eventId", result.getEventId());
        body.put("status", result.getStatus());
        body.put("duplicate", result.duplicate());
        body.put("inboxItemId", result.getInboxItemId());
        body.put("wakeScheduled", result.isWakeScheduled());
        if (StringUtils.isNotBlank(result.getErrorMessage())) {
            body.put("error", result.getErrorMessage());
        }
        return body;
    }

    static ResponseEntity<Map<String, Object>> error(int status, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "ERROR");
        body.put("error", message);
        return ResponseEntity.status(status).body(body);
    }
}
