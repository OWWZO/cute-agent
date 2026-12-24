package org.wwz.ai.application.hotspot.support;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

public final class HotspotJson {

    private HotspotJson() {
    }

    public static JSONObject parseObject(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("empty JSON response");
        }
        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new IllegalArgumentException("model response is not a JSON object");
        }
        return JSON.parseObject(raw.substring(start, end + 1));
    }

    public static List<String> stringList(Object value) {
        List<String> out = new ArrayList<>();
        if (value instanceof JSONArray array) {
            for (Object item : array) {
                if (item != null) {
                    out.add(String.valueOf(item));
                }
            }
        } else if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item != null) {
                    out.add(String.valueOf(item));
                }
            }
        }
        return List.copyOf(out);
    }

    public static String collapse(String value) {
        return value == null ? "" : value.replaceAll("\\s+", " ").trim();
    }

    public static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    public static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((value == null ? "" : value).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static JSONObject payload(Object payload) {
        if (payload instanceof JSONObject json) {
            return json;
        }
        if (payload == null) {
            return new JSONObject();
        }
        return JSON.parseObject(JSON.toJSONString(payload));
    }

    /**
     * 读取可能以 JSON 对象、Map 或 JSON 字符串保存的字段。
     */
    public static JSONObject object(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof JSONObject json) {
            return json;
        }
        if (value instanceof String text) {
            return text.isBlank() ? null : JSON.parseObject(text);
        }
        return JSON.parseObject(JSON.toJSONString(value));
    }
}
