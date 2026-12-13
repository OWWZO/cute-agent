package org.wwz.ai.domain.agent.runtime.llm;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.lang3.StringUtils;

import java.util.List;

/**
 * breakdown 的账本 JSON 编解码。失败时降级为空列表，不影响主流程。
 */
public final class ContextUsageBreakdownCodec {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<List<ContextUsageBreakdownItem>> TYPE = new TypeReference<>() {
    };

    private ContextUsageBreakdownCodec() {
    }

    public static String toJson(List<ContextUsageBreakdownItem> items) {
        if (items == null || items.isEmpty()) {
            return null;
        }
        try {
            return MAPPER.writeValueAsString(items);
        } catch (Exception e) {
            return null;
        }
    }

    public static List<ContextUsageBreakdownItem> fromJson(String json) {
        if (StringUtils.isBlank(json)) {
            return List.of();
        }
        try {
            List<ContextUsageBreakdownItem> items = MAPPER.readValue(json, TYPE);
            return items == null ? List.of() : List.copyOf(items);
        } catch (Exception e) {
            return List.of();
        }
    }
}
