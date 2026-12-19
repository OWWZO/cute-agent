package org.wwz.ai.trigger.http.events;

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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 外部 WebHook 入口：按 source 分发到适配器，统一走事件收件内核。
 */
@Slf4j
@RestController
@RequestMapping("/external/webhooks")
public class ExternalWebhookController {

    private final Map<String, ExternalEventAdapter> adapters = new LinkedHashMap<>();
    private final EventIngestApplicationService eventIngestService;

    public ExternalWebhookController(List<ExternalEventAdapter> adapters,
                                     EventIngestApplicationService eventIngestService) {
        this.eventIngestService = eventIngestService;
        if (adapters != null) {
            for (ExternalEventAdapter adapter : adapters) {
                if (adapter != null && StringUtils.isNotBlank(adapter.source())) {
                    this.adapters.put(adapter.source(), adapter);
                }
            }
        }
    }

    @PostMapping("/{source}")
    public ResponseEntity<Map<String, Object>> receive(
            @PathVariable("source") String source,
            @RequestHeader Map<String, String> headers,
            @RequestBody(required = false) String rawBody) {
        ExternalEventAdapter adapter = adapters.get(source);
        if (adapter == null) {
            return InternalEventController.error(404, "unknown webhook source: " + source);
        }
        InboundEvent event;
        try {
            event = adapter.adapt(WebhookRequest.of(headers, rawBody));
        } catch (WebhookException e) {
            return InternalEventController.error(e.statusCode(), e.getMessage());
        } catch (Exception e) {
            log.warn("webhook adapt failed source={}", source, e);
            return InternalEventController.error(500, "webhook adapt failed");
        }
        EventIngestResult result = eventIngestService.ingest(
                event, InboundEvent.TRUST_UNTRUSTED_EXTERNAL);
        int status;
        switch (StringUtils.defaultString(result.getStatus())) {
            case EventIngestResult.STATUS_REJECTED -> status = 400;
            case EventIngestResult.STATUS_FAILED -> status =
                    StringUtils.defaultString(result.getErrorMessage()).contains("not configured")
                            ? 500 : 202;
            default -> status = 202;
        }
        return ResponseEntity.status(status).body(InternalEventController.body(result));
    }
}
