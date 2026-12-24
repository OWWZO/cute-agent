package org.wwz.ai.trigger.http.hotspot.support;

import jakarta.servlet.http.HttpServletRequest;
import org.wwz.ai.application.hotspot.publication.HotspotPublicException;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 公开 API v1 与 Agent Markdown 的严格查询解析：未知、重复、NUL、越界一律 invalid_request。
 */
public final class HotspotQueryParams {

    private HotspotQueryParams() {
    }

    public static Map<String, String> strict(HttpServletRequest request, Set<String> allowed) {
        String rawQuery = request.getQueryString();
        if (rawQuery != null && rawQuery.indexOf('\0') >= 0) {
            throw invalid("Query parameters must not contain NUL.");
        }
        Map<String, String> out = new HashMap<>();
        for (Map.Entry<String, String[]> entry : request.getParameterMap().entrySet()) {
            String key = entry.getKey();
            if (!allowed.contains(key)) {
                throw invalid("Unknown query parameter: " + key + ".");
            }
            String[] values = entry.getValue();
            if (values == null || values.length != 1) {
                throw invalid("Duplicate query parameter: " + key + ".");
            }
            String value = values[0] == null ? "" : values[0];
            if (value.indexOf('\0') >= 0) {
                throw invalid("Query parameters must not contain NUL.");
            }
            out.put(key, value);
        }
        return out;
    }

    public static String enumParam(Map<String, String> params, String name,
                                   Set<String> allowed, String defaultValue) {
        String value = params.get(name);
        if (value == null) {
            return defaultValue;
        }
        if (!allowed.contains(value)) {
            throw invalid(name + " must be one of: " + String.join(", ", allowed) + ".");
        }
        return value;
    }

    public static Integer intParam(Map<String, String> params, String name,
                                   int min, int max, Integer defaultValue) {
        String value = params.get(name);
        if (value == null) {
            return defaultValue;
        }
        if (!value.matches("-?\\d{1,9}")) {
            throw invalid(name + " must be an integer from " + min + " to " + max + ".");
        }
        int parsed = Integer.parseInt(value);
        if (parsed < min || parsed > max) {
            throw invalid(name + " must be an integer from " + min + " to " + max + ".");
        }
        return parsed;
    }

    public static String optional(Map<String, String> params, String name) {
        String value = params.get(name);
        return value == null || value.isBlank() ? null : value;
    }

    public static String required(Map<String, String> params, String name) {
        String value = params.get(name);
        if (value == null || value.isBlank()) {
            throw invalid(name + " is required.");
        }
        return value;
    }

    public static boolean isStrictlyNumeric(String value) {
        return value != null && value.matches("-?\\d{1,9}");
    }

    public static String lower(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }

    private static HotspotPublicException invalid(String message) {
        return new HotspotPublicException(HotspotPublicException.Code.INVALID_REQUEST, message);
    }
}
