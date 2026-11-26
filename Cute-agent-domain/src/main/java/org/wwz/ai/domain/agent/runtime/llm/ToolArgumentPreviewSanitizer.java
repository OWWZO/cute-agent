package org.wwz.ai.domain.agent.runtime.llm;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.apache.commons.lang3.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 工具参数预览脱敏和截断。
 *
 * <p>只用于实时预览，不改变实际执行参数。无法解析的半截 JSON 也会先按键名脱敏，
 * 再按长度截断，避免预览成为新的敏感信息泄漏面。</p>
 */
public final class ToolArgumentPreviewSanitizer {

    public static final int DEFAULT_MAX_LENGTH = 4096;
    public static final String REDACTED = "[REDACTED]";
    public static final String TRUNCATED = "...[truncated]";

    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "password", "passwd", "token", "secret", "apikey", "api_key",
            "authorization", "cookie", "credential", "privatekey", "private_key",
            "access_token", "refresh_token", "session_token"
    );

    private static final Pattern QUOTED_SENSITIVE_VALUE = Pattern.compile(
            "(?i)(\"(?:password|passwd|token|secret|api[_-]?key|authorization|cookie|"
                    + "credential|private[_-]?key|access[_-]?token|refresh[_-]?token|"
                    + "session[_-]?token)\"\\s*:\\s*)\"(?:\\\\.|[^\"\\\\])*\"");

    private static final Pattern SECRET_LIKE_TEXT = Pattern.compile(
            // 左边界避免把 task-management / disk-usage 这类普通单词误判成 key。
            "(?i)((?<![A-Za-z0-9])sk-[A-Za-z0-9_-]{8,}|Bearer\\s+[A-Za-z0-9._-]{8,})");

    private ToolArgumentPreviewSanitizer() {
    }

    public static String sanitize(String rawArguments) {
        return sanitize(rawArguments, DEFAULT_MAX_LENGTH);
    }

    public static String sanitize(String rawArguments, int maxLength) {
        if (rawArguments == null) {
            return null;
        }
        int limit = maxLength <= 0 ? DEFAULT_MAX_LENGTH : maxLength;
        String sanitized = sanitizeParsedJson(rawArguments);
        if (sanitized == null) {
            sanitized = QUOTED_SENSITIVE_VALUE.matcher(rawArguments)
                    .replaceAll("$1\"" + REDACTED + "\"");
        }
        if (sanitized != null) {
            sanitized = SECRET_LIKE_TEXT.matcher(sanitized).replaceAll(REDACTED);
        }
        return truncate(sanitized, limit);
    }

    public static Map<String, Object> sanitizeMap(Map<String, Object> value) {
        if (value == null) {
            return null;
        }
        Object sanitized = sanitizeValue(value);
        if (!(sanitized instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((key, item) -> result.put(String.valueOf(key), item));
        return result;
    }

    public static Object sanitizeValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> target = new LinkedHashMap<>();
            map.forEach((key, item) -> {
                String name = String.valueOf(key);
                target.put(name, isSensitiveKey(name) ? REDACTED : sanitizeValue(item));
            });
            return target;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(ToolArgumentPreviewSanitizer::sanitizeValue).toList();
        }
        if (value instanceof String text) {
            // 键名不敏感不代表值安全：note/header 这类键里同样可能直接放密钥。
            return truncate(SECRET_LIKE_TEXT.matcher(text).replaceAll(REDACTED), DEFAULT_MAX_LENGTH);
        }
        return value;
    }

    private static String sanitizeParsedJson(String rawArguments) {
        if (StringUtils.isBlank(rawArguments)) {
            return rawArguments;
        }
        try {
            Object parsed = JSON.parse(rawArguments);
            return JSON.toJSONString(sanitizeValue(parsed));
        } catch (Exception ignored) {
            return null;
        }
    }

    private static boolean isSensitiveKey(String key) {
        if (key == null) {
            return false;
        }
        String normalized = key.replaceAll("[^A-Za-z0-9]", "").toLowerCase(Locale.ROOT);
        return SENSITIVE_KEYS.stream()
                .map(candidate -> candidate.replaceAll("[^A-Za-z0-9]", ""))
                .anyMatch(normalized::contains);
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        int keep = Math.max(0, maxLength - TRUNCATED.length());
        return value.substring(0, keep) + TRUNCATED;
    }
}
