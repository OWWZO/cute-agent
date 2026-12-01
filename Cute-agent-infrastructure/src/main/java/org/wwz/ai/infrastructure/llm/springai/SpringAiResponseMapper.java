package org.wwz.ai.infrastructure.llm.springai;

import lombok.extern.slf4j.Slf4j;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.lang3.StringUtils;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.chat.messages.part.ToolCallPart;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.openai.responses.OpenAiResponsesMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.runtime.llm.LlmResponse;
import org.wwz.ai.domain.agent.runtime.llm.LlmStreamEvent;
import org.wwz.ai.domain.agent.runtime.llm.LlmToolCall;
import org.wwz.ai.domain.agent.runtime.llm.LlmUsage;
import org.wwz.ai.domain.agent.runtime.llm.LlmUsageSnapshot;
import org.wwz.ai.domain.agent.runtime.llm.ReasoningContentExtractor;
import org.wwz.ai.domain.agent.runtime.util.StringUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 将 Spring AI 响应转换为 Domain completion/stream 模型。
 */
@Slf4j
@Component
public class SpringAiResponseMapper {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    public LlmResponse toResponse(ChatResponse response) {
        Generation generation = requireGeneration(response);
        AssistantMessage output = generation.getOutput();
        return LlmResponse.builder()
                .content(sanitize(output.getText()))
                .reasoningContent(resolveResponseReasoning(generation, response))
                .toolCalls(toToolCalls(output, true))
                .finishReason(generation.getMetadata() == null ? null : generation.getMetadata().getFinishReason())
                .usage(toUsage(response == null ? null : response.getMetadata()))
                .build();
    }

    public LlmStreamEvent toStreamEvent(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            return LlmStreamEvent.builder().usage(toUsage(response == null ? null : response.getMetadata())).build();
        }
        Generation generation = response.getResult();
        AssistantMessage output = generation.getOutput();
        return LlmStreamEvent.builder()
                .content(output.getText())
                .reasoningContent(resolveStreamReasoning(generation, response))
                .toolCalls(toToolCalls(output, false))
                .finishReason(generation.getMetadata() == null ? null : generation.getMetadata().getFinishReason())
                .usage(toUsage(response.getMetadata()))
                .build();
    }

    private Generation requireGeneration(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            throw new IllegalArgumentException("Empty or invalid response from LLM");
        }
        return response.getResult();
    }

    private List<LlmToolCall> toToolCalls(AssistantMessage output, boolean normalizeArguments) {
        List<LlmToolCall> toolCalls = new ArrayList<>();
        if (output == null || output.getToolCalls() == null) {
            return toolCalls;
        }
        int toolCallIndex = 0;
        for (AssistantMessage.ToolCall toolCall : output.getToolCalls()) {
            // item 的序号必须按 provider 原始工具调用位置推进：跳过一个非法调用后，
            // 后面的合法调用不能错位拿到被跳过项的 itemId。
            int sourceIndex = toolCallIndex++;
            if (toolCall == null || (normalizeArguments && StringUtils.isBlank(toolCall.name()))) {
                log.warn("skip invalid Spring AI tool call: {}", toolCall);
                continue;
            }
            String itemId = resolveItemId(output, toolCall, sourceIndex);
            toolCalls.add(LlmToolCall.builder()
                    .id(normalizeArguments
                            ? StringUtils.defaultIfBlank(toolCall.id(), StringUtil.getUUID())
                            : StringUtils.trimToNull(toolCall.id()))
                    .type(toolCall.type())
                    .name(toolCall.name())
                    .arguments(normalizeArguments ? normalizeArguments(toolCall.arguments()) : toolCall.arguments())
                    .itemId(StringUtils.trimToNull(itemId))
                    .build());
        }
        return toolCalls;
    }

    private String resolveItemId(AssistantMessage output,
                                 AssistantMessage.ToolCall target,
                                 int toolCallIndex) {
        if (output == null || output.getParts() == null) {
            return null;
        }
        List<ToolCallPart> toolParts = output.getParts().stream()
                .filter(ToolCallPart.class::isInstance)
                .map(ToolCallPart.class::cast)
                .toList();
        for (ToolCallPart part : toolParts) {
            if (part.toolCall() != null && sameToolCallIdentity(part.toolCall(), target)) {
                return itemIdOf(part);
            }
        }
        return toolCallIndex >= 0 && toolCallIndex < toolParts.size()
                ? itemIdOf(toolParts.get(toolCallIndex))
                : null;
    }

    private String itemIdOf(ToolCallPart part) {
        if (part == null || part.attributes() == null) {
            return null;
        }
        return part.attributes().get(OpenAiResponsesMetadata.ITEM_ID_ATTRIBUTE);
    }

    private boolean sameToolCallIdentity(AssistantMessage.ToolCall left,
                                         AssistantMessage.ToolCall right) {
        if (left == null || right == null) {
            return false;
        }
        if (StringUtils.isBlank(left.id()) || StringUtils.isBlank(right.id())) {
            return false;
        }
        return StringUtils.equals(left.id(), right.id());
    }

    private String normalizeArguments(String arguments) {
        if (StringUtils.isBlank(arguments)) {
            return "{}";
        }
        String value = arguments.trim();
        if (value.startsWith("\"") && value.endsWith("\"")) {
            try {
                value = OBJECT_MAPPER.readValue(value, String.class);
            } catch (Exception ignored) {
            }
        }
        if ((value.startsWith("{") && value.endsWith("}")) || (value.startsWith("[") && value.endsWith("]"))) {
            return value;
        }
        try {
            JsonNode parsed = OBJECT_MAPPER.readTree(value);
            return parsed.toString();
        } catch (Exception ignored) {
            return "{}";
        }
    }

    /**
     * Responses 非流式把 reasoning summary 放在 generation metadata；ReasoningPart 是后备。
     * 多个 reasoning item 用换行分隔，与 Spring AI 的扁平化视图保持一致。
     */
    private String resolveResponseReasoning(Generation generation, ChatResponse response) {
        String reasoning = extractGenerationReasoning(generation);
        if (StringUtils.isNotBlank(reasoning)) {
            return reasoning;
        }
        reasoning = extractPartReasoning(generation == null ? null : generation.getOutput(), "\n");
        if (StringUtils.isNotBlank(reasoning)) {
            return reasoning;
        }
        return extractLegacyReasoning(generation, response);
    }

    /**
     * Responses 流式 reasoning part 是增量，不能被 generation metadata 的累计快照覆盖。
     */
    private String resolveStreamReasoning(Generation generation, ChatResponse response) {
        String reasoning = extractPartReasoning(generation == null ? null : generation.getOutput(), "");
        if (StringUtils.isNotEmpty(reasoning)) {
            return reasoning;
        }
        reasoning = extractGenerationReasoning(generation);
        if (StringUtils.isNotBlank(reasoning)) {
            return reasoning;
        }
        return extractLegacyReasoning(generation, response);
    }

    private String extractPartReasoning(AssistantMessage output, String separator) {
        if (output == null || output.getReasoning() == null || output.getReasoning().isEmpty()) {
            return null;
        }
        StringBuilder joined = new StringBuilder();
        for (ReasoningPart part : output.getReasoning()) {
            if (part == null) {
                continue;
            }
            String text = StringUtils.isNotEmpty(part.summary()) ? part.summary() : part.text();
            if (text == null) {
                continue;
            }
            if (joined.length() > 0) {
                joined.append(separator);
            }
            joined.append(text);
        }
        return joined.length() == 0 ? null : joined.toString();
    }

    private String extractGenerationReasoning(Generation generation) {
        ChatGenerationMetadata metadata = generation == null ? null : generation.getMetadata();
        if (metadata == null || metadata.isEmpty()) {
            return null;
        }
        for (String key : List.of(ReasoningContentExtractor.METADATA_REASONING_CONTENT,
                ReasoningContentExtractor.METADATA_REASONING,
                ReasoningContentExtractor.METADATA_THINKING,
                "reasoning_content")) {
            Object value = metadata.get(key);
            if (value == null) {
                continue;
            }
            String text = String.valueOf(value);
            if (!"null".equals(text) && !text.isEmpty()) {
                return text;
            }
        }
        return null;
    }

    private String extractLegacyReasoning(Generation generation, ChatResponse response) {
        AssistantMessage output = generation == null ? null : generation.getOutput();
        String reasoning = output == null
                ? null
                : ReasoningContentExtractor.extractReasoningMetadata(output.getMetadata());
        if (StringUtils.isNotBlank(reasoning)) {
            return reasoning;
        }
        ChatResponseMetadata metadata = response == null ? null : response.getMetadata();
        if (metadata == null) {
            return null;
        }
        Object value = metadata.get(ReasoningContentExtractor.METADATA_REASONING_CONTENT);
        return value == null ? null : String.valueOf(value);
    }

    private LlmUsage toUsage(ChatResponseMetadata metadata) {
        if (metadata == null) {
            return LlmUsage.empty();
        }
        Usage usage = metadata.getUsage();
        Object nativeUsage = usage == null ? null : usage.getNativeUsage();
        if (nativeUsage == null) {
            nativeUsage = metadata.get("usage");
        }
        LlmUsage mapped = LlmUsage.builder().nativeUsage(nativeUsage)
                .promptTokens(usage == null ? null : usage.getPromptTokens())
                .completionTokens(usage == null ? null : usage.getCompletionTokens())
                .totalTokens(usage == null ? null : usage.getTotalTokens())
                .cacheWritePromptTokens(toInteger(usage == null ? null : usage.getCacheWriteInputTokens()))
                .build();
        LlmUsageSnapshot snapshot = LlmUsageSnapshot.resolve(mapped);
        // LlmUsage 不可变：回填快照字段必须派生新实例，不能就地 set。
        return mapped.toBuilder()
                .promptTokens(snapshot.getPromptTokens())
                .completionTokens(snapshot.getCompletionTokens())
                .totalTokens(snapshot.getTotalTokens())
                .cachedPromptTokens(snapshot.getCachedPromptTokens())
                .cacheWritePromptTokens(snapshot.getCacheWritePromptTokens())
                .promptTextTokens(snapshot.getPromptTextTokens())
                .promptAudioTokens(snapshot.getPromptAudioTokens())
                .promptImageTokens(snapshot.getPromptImageTokens())
                .completionTextTokens(snapshot.getCompletionTextTokens())
                .completionAudioTokens(snapshot.getCompletionAudioTokens())
                .reasoningTokens(snapshot.getReasoningTokens())
                .build();
    }

    private Integer toInteger(Long value) {
        return value == null ? null : value.intValue();
    }

    private String sanitize(String content) {
        return content == null || "null".equals(content) ? null : content;
    }
}
