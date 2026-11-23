package org.wwz.ai.infrastructure.llm.springai;

import org.apache.commons.lang3.StringUtils;
import org.springframework.ai.openai.responses.OpenAiResponsesChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.llm.LlmRequest;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 将供应商无关请求映射为 Spring AI Responses options。
 */
@Component
public class SpringAiResponsesOptionsMapper {

    private final SpringAiToolCallbackProvider toolCallbackProvider;

    public SpringAiResponsesOptionsMapper(SpringAiToolCallbackProvider toolCallbackProvider) {
        this.toolCallbackProvider = toolCallbackProvider;
    }

    public OpenAiResponsesChatOptions map(LlmRequest request) {
        LLMSettings settings = request.getSettings();
        if (settings == null) {
            throw new IllegalArgumentException("LLMSettings must not be null");
        }
        OpenAiResponsesChatOptions.Builder builder = OpenAiResponsesChatOptions.builder()
                .model(request.getModel())
                .maxOutputTokens(settings.getMaxTokens())
                .temperature(request.getTemperature() != null
                        ? request.getTemperature()
                        : settings.getTemperature());
        if (StringUtils.isNotBlank(settings.getReasoningEffort())) {
            builder.reasoningEffort(settings.getReasoningEffort());
        }
        applyExtParams(builder, settings.getExtParams());

        List<ToolCallback> callbacks = toolCallbackProvider.buildToolCallbacks(
                request.getTools(), request.getSessionId());
        if (!callbacks.isEmpty()) {
            builder.toolCallbacks(callbacks);
            if (StringUtils.isNotBlank(request.getToolChoice())) {
                builder.toolChoice(request.getToolChoice());
            }
        }
        return builder.build();
    }

    private void applyExtParams(OpenAiResponsesChatOptions.Builder builder, Map<String, Object> extParams) {
        if (extParams == null || extParams.isEmpty()) {
            return;
        }
        Map<String, Object> extraBody = new LinkedHashMap<>(extParams);
        Integer maxOutput = removeInteger(extraBody, "max_output_tokens", "maxOutputTokens");
        if (maxOutput != null) {
            builder.maxOutputTokens(maxOutput);
        }
        Double temperature = removeDouble(extraBody, "temperature");
        if (temperature != null) {
            builder.temperature(temperature);
        }
        String reasoningEffort = removeString(extraBody, "reasoning_effort", "reasoningEffort");
        if (StringUtils.isNotBlank(reasoningEffort)) {
            builder.reasoningEffort(reasoningEffort);
        }
        String reasoningSummary = removeString(extraBody, "reasoning_summary", "reasoningSummary");
        if (StringUtils.isNotBlank(reasoningSummary)) {
            builder.reasoningSummary(reasoningSummary);
        }
        String verbosity = removeString(extraBody, "verbosity");
        if (StringUtils.isNotBlank(verbosity)) {
            builder.verbosity(verbosity);
        }
        Boolean parallel = removeBoolean(extraBody, "parallel_tool_calls", "parallelToolCalls");
        if (parallel != null) {
            builder.parallelToolCalls(parallel);
        }
        String serviceTier = removeString(extraBody, "service_tier", "serviceTier");
        if (StringUtils.isNotBlank(serviceTier)) {
            builder.serviceTier(serviceTier);
        }
        String promptCacheKey = removeString(extraBody, "prompt_cache_key", "promptCacheKey");
        if (StringUtils.isNotBlank(promptCacheKey)) {
            builder.promptCacheKey(promptCacheKey);
        }
        String safetyIdentifier = removeString(extraBody, "safety_identifier", "safetyIdentifier");
        if (StringUtils.isNotBlank(safetyIdentifier)) {
            builder.safetyIdentifier(safetyIdentifier);
        }
        String truncation = removeString(extraBody, "truncation");
        if (StringUtils.isNotBlank(truncation)) {
            builder.truncation(truncation);
        }
        List<String> include = removeStringList(extraBody, "include");
        if (!include.isEmpty()) {
            builder.include(include);
        }
        if (!extraBody.isEmpty()) {
            builder.extraBody(extraBody);
        }
    }

    private static Double removeDouble(Map<String, Object> source, String... keys) {
        Object value = removeFirst(source, keys);
        if (value instanceof Number number) return number.doubleValue();
        if (value instanceof String text && StringUtils.isNotBlank(text)) return Double.parseDouble(text.trim());
        return null;
    }

    private static Integer removeInteger(Map<String, Object> source, String... keys) {
        Object value = removeFirst(source, keys);
        if (value instanceof Number number) return number.intValue();
        if (value instanceof String text && StringUtils.isNotBlank(text)) return Integer.parseInt(text.trim());
        return null;
    }

    private static Boolean removeBoolean(Map<String, Object> source, String... keys) {
        Object value = removeFirst(source, keys);
        if (value instanceof Boolean bool) return bool;
        if (value instanceof String text && StringUtils.isNotBlank(text)) return Boolean.parseBoolean(text.trim());
        return null;
    }

    private static String removeString(Map<String, Object> source, String... keys) {
        Object value = removeFirst(source, keys);
        return value == null ? null : String.valueOf(value);
    }

    private static List<String> removeStringList(Map<String, Object> source, String... keys) {
        Object value = removeFirst(source, keys);
        if (value instanceof List<?> list) {
            return list.stream().filter(item -> item != null).map(String::valueOf).toList();
        }
        return value instanceof String text && StringUtils.isNotBlank(text) ? List.of(text) : List.of();
    }

    private static Object removeFirst(Map<String, Object> source, String... keys) {
        for (String key : keys) {
            if (source.containsKey(key)) {
                return source.remove(key);
            }
        }
        return null;
    }
}
