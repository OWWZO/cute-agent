package org.wwz.ai.application.hotspot.support;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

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

    /**
     * Deterministic JSON matching JavaScript stableJson: object keys sorted, null values kept.
     */
    public static String stableJson(Object value) {
        StringBuilder out = new StringBuilder();
        appendStable(out, value);
        return out.toString();
    }

    private static void appendStable(StringBuilder out, Object value) {
        if (value == null) {
            out.append("null");
        } else if (value instanceof String text) {
            appendString(out, text);
        } else if (value instanceof Boolean flag) {
            out.append(flag ? "true" : "false");
        } else if (value instanceof Number number) {
            out.append(number instanceof java.math.BigDecimal decimal
                    ? decimal.toPlainString() : number.toString());
        } else if (value instanceof Map<?, ?> map) {
            Map<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                sorted.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            out.append('{');
            boolean first = true;
            for (Map.Entry<String, Object> entry : sorted.entrySet()) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                appendString(out, entry.getKey());
                out.append(':');
                appendStable(out, entry.getValue());
            }
            out.append('}');
        } else if (value instanceof Iterable<?> iterable) {
            out.append('[');
            boolean first = true;
            for (Object item : iterable) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                appendStable(out, item);
            }
            out.append(']');
        } else if (value.getClass().isArray()) {
            out.append('[');
            int length = java.lang.reflect.Array.getLength(value);
            for (int index = 0; index < length; index++) {
                if (index > 0) {
                    out.append(',');
                }
                appendStable(out, java.lang.reflect.Array.get(value, index));
            }
            out.append(']');
        } else {
            appendString(out, String.valueOf(value));
        }
    }

    private static void appendString(StringBuilder out, String value) {
        out.append('"');
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            switch (character) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (character < 0x20) {
                        out.append(String.format("\\u%04x", (int) character));
                    } else {
                        out.append(character);
                    }
                }
            }
        }
        out.append('"');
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
        if (value instanceof Map<?, ?> map) {
            Object converted = JSON.toJSON(map);
            return converted instanceof JSONObject object ? object : null;
        }
        return JSON.parseObject(JSON.toJSONString(value));
    }
}
