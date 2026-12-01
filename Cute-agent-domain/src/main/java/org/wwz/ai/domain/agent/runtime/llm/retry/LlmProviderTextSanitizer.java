package org.wwz.ai.domain.agent.runtime.llm.retry;

import java.util.regex.Pattern;

/**
 * provider 文本脱敏边界：URL、鉴权头、常见密钥形态统一替换，再限制长度。
 *
 * <p>分类器、流异常和账本都从这里取可持久化文本，避免各自维护一套脱敏规则。</p>
 */
public final class LlmProviderTextSanitizer {

    private static final Pattern URL = Pattern.compile("(?i)\\b(?:https?|wss?)://[^\\s\"']+");
    private static final Pattern AUTH_HEADER = Pattern.compile(
            "(?i)\\b(authorization|api[-_]?key|access[-_]?token|secret)\\b\\s*[:=]\\s*[^\\s,;]+");
    private static final Pattern BEARER = Pattern.compile("(?i)\\bbearer\\s+[A-Za-z0-9._~+/=-]+");
    private static final Pattern KNOWN_KEY = Pattern.compile("\\bsk-[A-Za-z0-9_-]{8,}");
    private static final int MAX_MESSAGE_LENGTH = 240;
    private static final int MAX_REQUEST_ID_LENGTH = 128;

    private LlmProviderTextSanitizer() {
    }

    public static String sanitizeMessage(String message) {
        return sanitize(message, MAX_MESSAGE_LENGTH, "Model request failed.");
    }

    public static String sanitizeResponseBody(String body) {
        return sanitize(body, 2048, null);
    }

    public static String sanitizeRequestId(String requestId) {
        if (requestId == null || requestId.isBlank()) {
            return null;
        }
        String value = requestId.trim();
        if (value.length() > MAX_REQUEST_ID_LENGTH) {
            value = value.substring(0, MAX_REQUEST_ID_LENGTH);
        }
        if (URL.matcher(value).find()
                || AUTH_HEADER.matcher(value).find()
                || BEARER.matcher(value).find()
                || KNOWN_KEY.matcher(value).find()
                || value.chars().anyMatch(Character::isISOControl)) {
            return null;
        }
        return value;
    }

    public static String sanitizeCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String value = code.trim();
        if (value.length() > 64
                || URL.matcher(value).find()
                || value.chars().anyMatch(Character::isISOControl)) {
            return null;
        }
        return value;
    }

    private static String sanitize(String value, int maxLength, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String sanitized = URL.matcher(value).replaceAll("[REDACTED]");
        sanitized = AUTH_HEADER.matcher(sanitized).replaceAll("$1=[REDACTED]");
        sanitized = BEARER.matcher(sanitized).replaceAll("Bearer [REDACTED]");
        sanitized = KNOWN_KEY.matcher(sanitized).replaceAll("[REDACTED]");
        sanitized = sanitized.replaceAll("[\\r\\n\\t]+", " ").trim();
        if (sanitized.length() > maxLength) {
            sanitized = sanitized.substring(0, maxLength);
        }
        return sanitized.isBlank() ? fallback : sanitized;
    }
}
