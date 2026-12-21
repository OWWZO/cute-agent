package org.wwz.ai.trigger.http.events;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.runtime.events.InboundEvent;
import org.wwz.ai.trigger.config.EventGatewayProperties;

import java.util.UUID;

/**
 * 通用 HMAC WebHook 适配器：复用内部验签协议，调用方只能传 type/summary/payload。
 */
@Component
public class GenericWebhookAdapter implements ExternalEventAdapter {

    private final EventGatewayProperties properties;

    public GenericWebhookAdapter(EventGatewayProperties properties) {
        this.properties = properties;
    }

    @Override
    public String source() {
        return InboundEvent.SOURCE_GENERIC;
    }

    @Override
    public InboundEvent adapt(WebhookRequest request) {
        String secret = properties.getGenericSecret();
        if (StringUtils.isBlank(secret)) {
            throw new WebhookException(401, "generic webhook secret is not configured");
        }
        boolean verified = InternalEventSecurity.verify(
                InboundEvent.SOURCE_GENERIC,
                request.header("x-cute-timestamp"),
                request.header("x-cute-nonce"),
                request.header("x-cute-signature"),
                request.rawBody(),
                secret,
                properties.getTimestampWindowSeconds());
        if (!verified) {
            throw new WebhookException(401, "generic webhook signature verification failed");
        }
        JSONObject body;
        try {
            body = JSON.parseObject(request.rawBody());
        } catch (Exception e) {
            throw new WebhookException(400, "invalid JSON body");
        }
        if (body == null) {
            throw new WebhookException(400, "empty JSON body");
        }
        String type = StringUtils.trimToNull(body.getString("type"));
        String summary = StringUtils.trimToNull(body.getString("summary"));
        if (type == null || type.length() > 64) {
            throw new WebhookException(400, "type is required and must be <= 64 chars");
        }
        if (summary == null || summary.length() > 1024) {
            throw new WebhookException(400, "summary is required and must be <= 1024 chars");
        }
        JSONObject payload = body.getJSONObject("payload");
        if (payload == null) {
            payload = new JSONObject();
        }
        String eventId = StringUtils.defaultIfBlank(
                StringUtils.trimToNull(request.header("x-cute-event-id")),
                "generic-" + UUID.randomUUID().toString().replace("-", ""));
        String idempotencyKey = StringUtils.defaultIfBlank(
                StringUtils.trimToNull(request.header("x-cute-idempotency-key")),
                eventId);
        return InboundEvent.builder()
                .eventId(eventId)
                .idempotencyKey(idempotencyKey)
                .source(InboundEvent.SOURCE_GENERIC)
                .type(type)
                .occurredAtMs(System.currentTimeMillis())
                .summary(summary)
                .payloadJson(payload.toJSONString())
                .trustLevel(InboundEvent.TRUST_UNTRUSTED_EXTERNAL)
                .deliveryMode(InboundEvent.DELIVERY_INBOX_ONLY)
                .build();
    }
}
