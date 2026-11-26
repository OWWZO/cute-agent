package org.wwz.ai.domain.agent.runtime.llm;

import com.alibaba.fastjson.JSON;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.lang.reflect.RecordComponent;
import java.util.Map;

/**
 * LLM 接口返回的 usage 快照，优先取原生响应字段。
 *
 * <pre>
 * usage: {
 *   prompt_tokens, completion_tokens, total_tokens,
 *   prompt_tokens_details: { cached_tokens, cache_write_tokens, text_tokens, audio_tokens, image_tokens },
 *   completion_tokens_details: { text_tokens, audio_tokens, reasoning_tokens }
 * }
 * </pre>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LlmUsageSnapshot {

    private Integer promptTokens;
    private Integer completionTokens;
    private Integer totalTokens;
    private Integer cachedPromptTokens;
    private Integer cacheWritePromptTokens;
    private Integer promptTextTokens;
    private Integer promptAudioTokens;
    private Integer promptImageTokens;
    private Integer completionTextTokens;
    private Integer completionAudioTokens;
    private Integer reasoningTokens;

    public static LlmUsageSnapshot empty() {
        return new LlmUsageSnapshot();
    }

    /**
     * 优先从 adapter 转换的原生 usage 解析；缺失字段再回退标准字段。
     */
    public static LlmUsageSnapshot resolve(LlmUsage usage) {
        if (usage == null) {
            return empty();
        }
        LlmUsageSnapshot snapshot = fromObject(usage.getNativeUsage());
        if (snapshot.getPromptTokens() == null) {
            snapshot.setPromptTokens(usage.getPromptTokens());
        }
        if (snapshot.getCompletionTokens() == null) {
            snapshot.setCompletionTokens(usage.getCompletionTokens());
        }
        if (snapshot.getTotalTokens() == null) {
            snapshot.setTotalTokens(usage.getTotalTokens());
        }
        if (snapshot.getCachedPromptTokens() == null) {
            snapshot.setCachedPromptTokens(usage.getCachedPromptTokens());
        }
        if (snapshot.getCacheWritePromptTokens() == null) {
            snapshot.setCacheWritePromptTokens(usage.getCacheWritePromptTokens());
        }
        if (snapshot.getPromptTextTokens() == null) {
            snapshot.setPromptTextTokens(usage.getPromptTextTokens());
        }
        if (snapshot.getPromptAudioTokens() == null) {
            snapshot.setPromptAudioTokens(usage.getPromptAudioTokens());
        }
        if (snapshot.getPromptImageTokens() == null) {
            snapshot.setPromptImageTokens(usage.getPromptImageTokens());
        }
        if (snapshot.getCompletionTextTokens() == null) {
            snapshot.setCompletionTextTokens(usage.getCompletionTextTokens());
        }
        if (snapshot.getCompletionAudioTokens() == null) {
            snapshot.setCompletionAudioTokens(usage.getCompletionAudioTokens());
        }
        if (snapshot.getReasoningTokens() == null) {
            snapshot.setReasoningTokens(usage.getReasoningTokens());
        }
        fillTotalIfMissing(snapshot);
        return snapshot;
    }

    public static LlmUsageSnapshot fromJsonNode(JsonNode usageNode) {
        if (usageNode == null || usageNode.isNull() || !usageNode.isObject()) {
            return empty();
        }
        LlmUsageSnapshot snapshot = empty();
        snapshot.setPromptTokens(firstInt(usageNode, "prompt_tokens", "input_tokens", "promptTokens"));
        snapshot.setCompletionTokens(firstInt(usageNode, "completion_tokens", "output_tokens", "completionTokens"));
        snapshot.setTotalTokens(firstInt(usageNode, "total_tokens", "totalTokens"));

        JsonNode promptDetails = firstNode(usageNode, "prompt_tokens_details", "input_tokens_details", "promptTokensDetails");
        if (promptDetails != null && promptDetails.isObject()) {
            snapshot.setCachedPromptTokens(firstInt(promptDetails, "cached_tokens", "cachedTokens"));
            snapshot.setCacheWritePromptTokens(firstInt(promptDetails,
                    "cache_write_tokens", "cacheWriteTokens"));
            snapshot.setPromptTextTokens(firstInt(promptDetails, "text_tokens", "textTokens"));
            snapshot.setPromptAudioTokens(firstInt(promptDetails, "audio_tokens", "audioTokens"));
            snapshot.setPromptImageTokens(firstInt(promptDetails, "image_tokens", "imageTokens"));
        }
        if (snapshot.getCachedPromptTokens() == null) {
            snapshot.setCachedPromptTokens(firstInt(usageNode,
                    "cached_tokens", "cachedTokens", "cache_read_input_tokens", "cacheReadInputTokens"));
        }
        if (snapshot.getCacheWritePromptTokens() == null) {
            snapshot.setCacheWritePromptTokens(firstInt(usageNode,
                    "cache_write_tokens", "cacheWriteTokens",
                    "cache_write_input_tokens", "cacheWriteInputTokens",
                    "cache_creation_input_tokens", "cacheCreationInputTokens"));
        }

        JsonNode completionDetails = firstNode(usageNode,
                "completion_tokens_details", "output_tokens_details", "completionTokensDetails");
        if (completionDetails != null && completionDetails.isObject()) {
            snapshot.setCompletionTextTokens(firstInt(completionDetails, "text_tokens", "textTokens"));
            snapshot.setCompletionAudioTokens(firstInt(completionDetails, "audio_tokens", "audioTokens"));
            snapshot.setReasoningTokens(firstInt(completionDetails, "reasoning_tokens", "reasoningTokens"));
        }
        if (snapshot.getReasoningTokens() == null) {
            snapshot.setReasoningTokens(firstInt(usageNode, "reasoning_tokens", "reasoningTokens"));
        }
        fillTotalIfMissing(snapshot);
        return snapshot;
    }

    public static LlmUsageSnapshot fromObject(Object raw) {
        if (raw == null) {
            return empty();
        }
        if (raw instanceof JsonNode node) {
            return fromJsonNode(node);
        }
        if (raw.getClass().isRecord()) {
            return fromObject(recordToMap(raw));
        }
        if (isOpenAiResponseUsage(raw)) {
            return fromObject(openAiResponseUsageToMap(raw));
        }
        if (raw instanceof Map<?, ?> map) {
            LlmUsageSnapshot snapshot = empty();
            snapshot.setPromptTokens(firstNumber(map,
                    "prompt_tokens", "input_tokens", "promptTokens", "inputTokens"));
            snapshot.setCompletionTokens(firstNumber(map,
                    "completion_tokens", "output_tokens", "completionTokens", "outputTokens"));
            snapshot.setTotalTokens(firstNumber(map, "total_tokens", "totalTokens"));

            Object promptDetails = normalizeStructuredObject(
                    firstValue(map, "prompt_tokens_details", "input_tokens_details",
                            "promptTokensDetails", "inputTokensDetails"));
            if (promptDetails instanceof Map<?, ?> details) {
                snapshot.setCachedPromptTokens(firstNumber(details, "cached_tokens", "cachedTokens"));
                snapshot.setCacheWritePromptTokens(firstNumber(details,
                        "cache_write_tokens", "cacheWriteTokens"));
                snapshot.setPromptTextTokens(firstNumber(details, "text_tokens", "textTokens"));
                snapshot.setPromptAudioTokens(firstNumber(details, "audio_tokens", "audioTokens"));
                snapshot.setPromptImageTokens(firstNumber(details, "image_tokens", "imageTokens"));
            } else if (promptDetails instanceof JsonNode details) {
                // Jackson 反序列化出的 payload 可能把嵌套对象保留为 JsonNode，不能只认 Map。
                snapshot.setCachedPromptTokens(firstInt(details, "cached_tokens", "cachedTokens"));
                snapshot.setCacheWritePromptTokens(firstInt(details,
                        "cache_write_tokens", "cacheWriteTokens"));
                snapshot.setPromptTextTokens(firstInt(details, "text_tokens", "textTokens"));
                snapshot.setPromptAudioTokens(firstInt(details, "audio_tokens", "audioTokens"));
                snapshot.setPromptImageTokens(firstInt(details, "image_tokens", "imageTokens"));
            }
            if (snapshot.getCachedPromptTokens() == null) {
                snapshot.setCachedPromptTokens(firstNumber(map,
                        "cached_tokens", "cachedTokens", "cache_read_input_tokens", "cacheReadInputTokens"));
            }
            if (snapshot.getCacheWritePromptTokens() == null) {
                snapshot.setCacheWritePromptTokens(firstNumber(map,
                        "cache_write_tokens", "cacheWriteTokens",
                        "cache_write_input_tokens", "cacheWriteInputTokens",
                        "cache_creation_input_tokens", "cacheCreationInputTokens"));
            }

            Object completionDetails = normalizeStructuredObject(firstValue(map,
                    "completion_tokens_details", "output_tokens_details", "completionTokensDetails",
                    "completionTokenDetails", "outputTokensDetails"));
            if (completionDetails instanceof Map<?, ?> details) {
                snapshot.setCompletionTextTokens(firstNumber(details, "text_tokens", "textTokens"));
                snapshot.setCompletionAudioTokens(firstNumber(details, "audio_tokens", "audioTokens"));
                snapshot.setReasoningTokens(firstNumber(details, "reasoning_tokens", "reasoningTokens"));
            } else if (completionDetails instanceof JsonNode details) {
                snapshot.setCompletionTextTokens(firstInt(details, "text_tokens", "textTokens"));
                snapshot.setCompletionAudioTokens(firstInt(details, "audio_tokens", "audioTokens"));
                snapshot.setReasoningTokens(firstInt(details, "reasoning_tokens", "reasoningTokens"));
            }
            if (snapshot.getReasoningTokens() == null) {
                snapshot.setReasoningTokens(firstNumber(map, "reasoning_tokens", "reasoningTokens"));
            }
            fillTotalIfMissing(snapshot);
            return snapshot;
        }
        try {
            // 字符串本身就是 JSON 文本时直接解析；先 toJSONString 会给它加引号，
            // 解析结果又变回 String，永远进不了 Map 分支。
            Object parsed = raw instanceof String text
                    ? JSON.parse(text)
                    : JSON.parse(JSON.toJSONString(raw));
            if (parsed instanceof Map<?, ?> || parsed instanceof JsonNode) {
                return fromObject(parsed);
            }
        } catch (Exception ignored) {
        }
        return empty();
    }

    private static Map<String, Object> recordToMap(Object record) {
        Map<String, Object> values = new java.util.LinkedHashMap<>();
        for (RecordComponent component : record.getClass().getRecordComponents()) {
            try {
                values.put(component.getName(), component.getAccessor().invoke(record));
            } catch (Exception ignored) {
            }
        }
        return values;
    }

    private static Object normalizeStructuredObject(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Map<?, ?> || raw instanceof JsonNode) {
            return raw;
        }
        if (raw.getClass().isRecord()) {
            return recordToMap(raw);
        }
        String className = raw.getClass().getName();
        if (className.equals("com.openai.models.responses.ResponseUsage$InputTokensDetails")) {
            return accessorMap(raw, "cachedTokens", "cacheWriteTokens");
        }
        if (className.equals("com.openai.models.responses.ResponseUsage$OutputTokensDetails")) {
            return accessorMap(raw, "reasoningTokens");
        }
        return raw;
    }

    private static boolean isOpenAiResponseUsage(Object raw) {
        return raw.getClass().getName().equals("com.openai.models.responses.ResponseUsage");
    }

    private static Map<String, Object> openAiResponseUsageToMap(Object usage) {
        return accessorMap(usage,
                "inputTokens", "outputTokens", "totalTokens",
                "inputTokensDetails", "outputTokensDetails");
    }

    private static Map<String, Object> accessorMap(Object source, String... accessors) {
        Map<String, Object> values = new java.util.LinkedHashMap<>();
        for (String accessor : accessors) {
            try {
                values.put(accessor, source.getClass().getMethod(accessor).invoke(source));
            } catch (ReflectiveOperationException ignored) {
            }
        }
        return values;
    }

    /**
     * 流式场景：用新快照覆盖旧值中仍为空的字段；新快照非空字段优先。
     */
    public LlmUsageSnapshot mergeLatest(LlmUsageSnapshot incoming) {
        if (incoming == null || incoming.isEmpty()) {
            return this;
        }
        return mergePreferPrimary(this, incoming);
    }

    public boolean isEmpty() {
        return promptTokens == null
                && completionTokens == null
                && totalTokens == null
                && cachedPromptTokens == null
                && cacheWritePromptTokens == null
                && promptTextTokens == null
                && promptAudioTokens == null
                && promptImageTokens == null
                && completionTextTokens == null
                && completionAudioTokens == null
                && reasoningTokens == null;
    }

    private static LlmUsageSnapshot mergePreferPrimary(LlmUsageSnapshot base, LlmUsageSnapshot primary) {
        if (primary == null || primary.isEmpty()) {
            return base == null ? empty() : base;
        }
        if (base == null || base.isEmpty()) {
            return copyOf(primary);
        }
        LlmUsageSnapshot out = copyOf(base);
        boolean promptOrCompletionUpdated = false;
        if (primary.getPromptTokens() != null) {
            out.setPromptTokens(primary.getPromptTokens());
            promptOrCompletionUpdated = true;
        }
        if (primary.getCompletionTokens() != null) {
            out.setCompletionTokens(primary.getCompletionTokens());
            promptOrCompletionUpdated = true;
        }
        if (primary.getTotalTokens() != null) {
            out.setTotalTokens(primary.getTotalTokens());
        } else if (promptOrCompletionUpdated
                && out.getPromptTokens() != null
                && out.getCompletionTokens() != null) {
            // 流式后到的 usage 可能只带 prompt/completion，重算 total 覆盖旧值
            out.setTotalTokens(out.getPromptTokens() + out.getCompletionTokens());
        }
        if (primary.getCachedPromptTokens() != null) {
            out.setCachedPromptTokens(primary.getCachedPromptTokens());
        }
        if (primary.getCacheWritePromptTokens() != null) {
            out.setCacheWritePromptTokens(primary.getCacheWritePromptTokens());
        }
        if (primary.getPromptTextTokens() != null) {
            out.setPromptTextTokens(primary.getPromptTextTokens());
        }
        if (primary.getPromptAudioTokens() != null) {
            out.setPromptAudioTokens(primary.getPromptAudioTokens());
        }
        if (primary.getPromptImageTokens() != null) {
            out.setPromptImageTokens(primary.getPromptImageTokens());
        }
        if (primary.getCompletionTextTokens() != null) {
            out.setCompletionTextTokens(primary.getCompletionTextTokens());
        }
        if (primary.getCompletionAudioTokens() != null) {
            out.setCompletionAudioTokens(primary.getCompletionAudioTokens());
        }
        if (primary.getReasoningTokens() != null) {
            out.setReasoningTokens(primary.getReasoningTokens());
        }
        fillTotalIfMissing(out);
        return out;
    }

    private static LlmUsageSnapshot copyOf(LlmUsageSnapshot src) {
        if (src == null) {
            return empty();
        }
        return LlmUsageSnapshot.builder()
                .promptTokens(src.getPromptTokens())
                .completionTokens(src.getCompletionTokens())
                .totalTokens(src.getTotalTokens())
                .cachedPromptTokens(src.getCachedPromptTokens())
                .cacheWritePromptTokens(src.getCacheWritePromptTokens())
                .promptTextTokens(src.getPromptTextTokens())
                .promptAudioTokens(src.getPromptAudioTokens())
                .promptImageTokens(src.getPromptImageTokens())
                .completionTextTokens(src.getCompletionTextTokens())
                .completionAudioTokens(src.getCompletionAudioTokens())
                .reasoningTokens(src.getReasoningTokens())
                .build();
    }

    private static void fillTotalIfMissing(LlmUsageSnapshot snapshot) {
        if (snapshot == null || snapshot.getTotalTokens() != null) {
            return;
        }
        if (snapshot.getPromptTokens() != null && snapshot.getCompletionTokens() != null) {
            snapshot.setTotalTokens(snapshot.getPromptTokens() + snapshot.getCompletionTokens());
        }
    }

    private static Integer firstNumber(Map<?, ?> map, String... keys) {
        Object value = firstValue(map, keys);
        if (value instanceof Number n) {
            return n.intValue();
        }
        if (value instanceof JsonNode node) {
            if (node.isNumber()) {
                return node.asInt();
            }
            if (node.isTextual()) {
                try {
                    return Integer.parseInt(node.asText().trim());
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
            return null;
        }
        if (value instanceof String s && !s.isBlank()) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return null;
    }

    private static Object firstValue(Map<?, ?> map, String... keys) {
        if (map == null || keys == null) {
            return null;
        }
        for (String key : keys) {
            if (!map.containsKey(key)) {
                continue;
            }
            Object value = map.get(key);
            // 显式 null/空白别名不能遮蔽后续真实别名（如 input_tokens）。
            if (value == null || (value instanceof String text && text.isBlank())) {
                continue;
            }
            return value;
        }
        return null;
    }

    private static Integer firstInt(JsonNode node, String... keys) {
        JsonNode value = firstNode(node, keys);
        if (value == null || value.isNull()) {
            return null;
        }
        if (value.isNumber()) {
            return value.asInt();
        }
        if (value.isTextual()) {
            try {
                return Integer.parseInt(value.asText().trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return null;
    }

    private static JsonNode firstNode(JsonNode node, String... keys) {
        if (node == null || keys == null) {
            return null;
        }
        for (String key : keys) {
            if (!node.has(key)) {
                continue;
            }
            JsonNode value = node.get(key);
            if (value == null || value.isNull() || (value.isTextual() && value.asText().isBlank())) {
                continue;
            }
            return value;
        }
        return null;
    }

    /**
     * 把 usage 快照回填到工具调用响应；任一侧为空时不做任何事。
     */
    public static void applyTo(LLM.ToolCallResponse response, LlmUsageSnapshot usage) {
        if (response == null || usage == null) {
            return;
        }
        response.setPromptTokens(usage.getPromptTokens());
        response.setCompletionTokens(usage.getCompletionTokens());
        response.setTotalTokens(usage.getTotalTokens());
        response.setCachedPromptTokens(usage.getCachedPromptTokens());
        response.setCacheWritePromptTokens(usage.getCacheWritePromptTokens());
        response.setPromptTextTokens(usage.getPromptTextTokens());
        response.setPromptAudioTokens(usage.getPromptAudioTokens());
        response.setPromptImageTokens(usage.getPromptImageTokens());
        response.setCompletionTextTokens(usage.getCompletionTextTokens());
        response.setCompletionAudioTokens(usage.getCompletionAudioTokens());
        response.setReasoningTokens(usage.getReasoningTokens());
    }
}
