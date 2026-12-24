package org.wwz.ai.application.hotspot.admin;

import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.time.Instant;
import java.util.Map;

/**
 * 后台 Map 请求体的统一严格取值与必填说明。
 */
public final class HotspotAdminParams {

    private HotspotAdminParams() {
    }

    public static String text(Map<String, Object> body, String key) {
        Object value = body == null ? null : body.get(key);
        return value == null ? null : String.valueOf(value);
    }

    public static String text(Map<String, Object> body, String key, String fallback) {
        String value = text(body, key);
        return value == null || value.isBlank() ? fallback : value;
    }

    public static String requireText(Map<String, Object> body, String key) {
        String value = text(body, key);
        if (value == null || value.isBlank()) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, key + " 不能为空");
        }
        return value.trim();
    }

    public static String requireReason(Map<String, Object> body) {
        return requireText(body, "reason");
    }

    public static Integer integer(Map<String, Object> body, String key) {
        Object value = body == null ? null : body.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, key + " 必须是整数");
        }
    }

    public static int integer(Map<String, Object> body, String key, int fallback) {
        Integer value = integer(body, key);
        return value == null ? fallback : value;
    }

    public static Long longValue(Map<String, Object> body, String key) {
        Object value = body == null ? null : body.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, key + " 必须是整数");
        }
    }

    public static Boolean bool(Map<String, Object> body, String key) {
        Object value = body == null ? null : body.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof Boolean flag) {
            return flag;
        }
        String text = String.valueOf(value).trim();
        if ("true".equalsIgnoreCase(text) || "1".equals(text)) {
            return true;
        }
        if ("false".equalsIgnoreCase(text) || "0".equals(text)) {
            return false;
        }
        throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, key + " 必须是布尔值");
    }

    public static Instant instant(Map<String, Object> body, String key) {
        String value = text(body, key);
        if (value == null) {
            return null;
        }
        return Instant.parse(value);
    }

    public static int page(Map<String, String> query) {
        return Math.max(1, parsePositive(query.get("page"), 1));
    }

    public static int pageSize(Map<String, String> query) {
        return Math.min(100, Math.max(1, parsePositive(query.get("pageSize"), 20)));
    }

    private static int parsePositive(String raw, int fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "分页参数必须是整数");
        }
    }
}
