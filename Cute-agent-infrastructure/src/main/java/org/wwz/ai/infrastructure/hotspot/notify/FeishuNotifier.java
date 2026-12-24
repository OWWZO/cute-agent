package org.wwz.ai.infrastructure.hotspot.notify;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.notify.HotspotNotifier;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.NotifyKind;

import java.util.LinkedHashMap;
import java.util.Map;

@Component
public class FeishuNotifier implements HotspotNotifier {

    private final HotspotProperties properties;
    private final Environment environment;

    public FeishuNotifier(HotspotProperties properties, Environment environment) {
        this.properties = properties;
        this.environment = environment;
    }

    @Override
    public NotifyKind kind() {
        return NotifyKind.FEISHU_WEBHOOK;
    }

    @Override
    public boolean enabled() {
        return properties.getNotify().isFeishuEnabled();
    }

    @Override
    public Result send(String configRef, String targetKey, Object payload) {
        String url = resolve(configRef);
        if (url.isBlank()) {
            return new Result(Status.FAILED, "webhook not configured");
        }
        Object message = message(payload);
        return WebhookHttpSender.post(url, message, json -> json.containsKey("code")
                ? json.get("code") : json.get("StatusCode"));
    }

    private String resolve(String configRef) {
        if (configRef == null || configRef.isBlank()) {
            return "";
        }
        String value = environment.getProperty(configRef);
        if (value == null || value.isBlank()) {
            value = System.getenv(configRef);
        }
        return value == null ? "" : value.trim();
    }

    private static Object message(Object payload) {
        if (payload instanceof Map<?, ?> map && map.containsKey("msg_type")) {
            return payload;
        }
        if (payload instanceof String text) {
            Map<String, Object> content = new LinkedHashMap<>();
            content.put("text", text);
            Map<String, Object> message = new LinkedHashMap<>();
            message.put("msg_type", "text");
            message.put("content", content);
            return message;
        }
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("msg_type", "interactive");
        message.put("card", payload);
        return message;
    }
}
