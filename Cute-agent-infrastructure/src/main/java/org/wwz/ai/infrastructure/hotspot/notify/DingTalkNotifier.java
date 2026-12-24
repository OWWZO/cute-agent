package org.wwz.ai.infrastructure.hotspot.notify;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.notify.HotspotNotifier;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.NotifyKind;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

@Component
public class DingTalkNotifier implements HotspotNotifier {

    private final HotspotProperties properties;
    private final Environment environment;

    public DingTalkNotifier(HotspotProperties properties, Environment environment) {
        this.properties = properties;
        this.environment = environment;
    }

    @Override
    public NotifyKind kind() {
        return NotifyKind.DINGTALK_WEBHOOK;
    }

    @Override
    public boolean enabled() {
        return properties.getNotify().isDingtalkEnabled();
    }

    @Override
    public Result send(String configRef, String targetKey, Object payload) {
        String url = resolve(configRef);
        if (url.isBlank()) {
            return new Result(Status.FAILED, "webhook not configured");
        }
        String secret = secret();
        if (!secret.isBlank()) {
            url = signedUrl(url, secret);
        }
        Object message = message(payload);
        return WebhookHttpSender.post(url, message, json -> json.get("errcode"));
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

    private String secret() {
        String secret = properties.getNotify().getDingtalkSecret();
        if (secret == null || secret.isBlank()) {
            secret = System.getenv("DINGTALK_PUSH_SECRET");
        }
        return secret == null ? "" : secret.trim();
    }

    private static String signedUrl(String url, String secret) {
        try {
            long timestamp = System.currentTimeMillis();
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal((timestamp + "\n" + secret).getBytes(StandardCharsets.UTF_8));
            String sign = URLEncoder.encode(
                    Base64.getEncoder().encodeToString(digest), StandardCharsets.UTF_8);
            return url + (url.contains("?") ? "&" : "?") + "timestamp=" + timestamp + "&sign=" + sign;
        } catch (Exception e) {
            throw new IllegalStateException("failed to sign DingTalk webhook", e);
        }
    }

    private static Object message(Object payload) {
        if (payload instanceof Map<?, ?> map && map.containsKey("msgtype")) {
            return payload;
        }
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("msgtype", "markdown");
        message.put("markdown", payload);
        return message;
    }
}
