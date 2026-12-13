package org.wwz.ai.domain.agent.ledger.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.lang3.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 账本 JSON 列的安全序列化。
 *
 * <p>{@code ai_agent_tool_invocation.input_json} 是 MySQL JSON 列，
 * 任何非 JSON 字符串都会让整条 run 在写账本时失败。这里统一保证写入值是
 * 一个合法 JSON object：合法对象原样保留，非对象包成 {@code _value}，
 * 非法文本包成 {@code _invalid + _raw}，从而把“展示摘要”和“JSON 列”解耦。</p>
 */
public final class LedgerJson {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private LedgerJson() {
    }

    public static String ensureJsonObject(String raw) {
        if (StringUtils.isBlank(raw)) {
            return "{}";
        }
        try {
            JsonNode node = MAPPER.readTree(raw);
            if (node != null && node.isObject()) {
                return raw;
            }
            Map<String, Object> wrapper = new LinkedHashMap<>();
            wrapper.put("_value", node);
            return MAPPER.writeValueAsString(wrapper);
        } catch (Exception e) {
            Map<String, Object> wrapper = new LinkedHashMap<>();
            wrapper.put("_invalid", true);
            wrapper.put("_raw", truncate(raw, 1800));
            try {
                return MAPPER.writeValueAsString(wrapper);
            } catch (Exception ignored) {
                return "{\"_invalid\":true}";
            }
        }
    }

    public static String toJsonObject(Map<String, ?> value) {
        try {
            return MAPPER.writeValueAsString(value == null ? Map.of() : value);
        } catch (Exception e) {
            return "{}";
        }
    }

    public static String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max) + "...(truncated)";
    }
}
