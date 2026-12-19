package org.wwz.ai.trigger.http.events;

import java.util.Locale;
import java.util.Map;

/**
 * 入站 WebHook 原始请求快照；headers 的 key 统一小写。
 */
public record WebhookRequest(Map<String, String> headers, String rawBody) {

    public static WebhookRequest of(Map<String, String> headers, String rawBody) {
        Map<String, String> lowered = new java.util.HashMap<>();
        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (entry.getKey() != null) {
                    lowered.put(entry.getKey().toLowerCase(Locale.ROOT), entry.getValue());
                }
            }
        }
        return new WebhookRequest(lowered, rawBody == null ? "" : rawBody);
    }

    public String header(String name) {
        return headers.get(name.toLowerCase(Locale.ROOT));
    }
}
