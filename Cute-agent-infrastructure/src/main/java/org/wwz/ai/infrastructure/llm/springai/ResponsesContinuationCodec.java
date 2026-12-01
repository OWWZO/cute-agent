package org.wwz.ai.infrastructure.llm.springai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.lang3.StringUtils;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.part.MessagePart;
import org.springframework.ai.chat.messages.part.OpaquePayload;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.chat.messages.part.TextPart;
import org.springframework.ai.chat.messages.part.ToolCallPart;
import org.springframework.ai.chat.messages.part.UnknownPart;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.runtime.llm.ApiMode;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Responses 隐藏续接状态编解码。
 *
 * <p>只保存 Spring AI 已经识别出的有序 provider parts；状态携带 API、模型和协议指纹，
 * 任一不匹配就 fail-closed，避免把另一条连接的 opaque item 发回供应商。</p>
 */
@Component
public class ResponsesContinuationCodec {

    public static final String METADATA_KEY = "providerStateJson";
    private static final int VERSION = 1;
    private static final String PROVIDER = "openai.responses";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    public String capture(ChatResponse response, LLMSettings settings) {
        if (!isResponses(settings) || response == null || response.getResult() == null
                || response.getResult().getOutput() == null) {
            return null;
        }
        AssistantMessage output = response.getResult().getOutput();
        if (output.getParts() == null || output.getParts().isEmpty()) {
            return null;
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (MessagePart part : output.getParts()) {
            if (!isMeaningful(part)) {
                continue;
            }
            Map<String, Object> item = encodePart(part);
            if (item != null) {
                items.add(item);
            }
        }
        if (items.isEmpty()) {
            return null;
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("version", VERSION);
        root.put("protocol", ApiMode.RESPONSES.value());
        root.put("apiId", StringUtils.trimToNull(settings.getApiId()));
        root.put("model", StringUtils.trimToNull(settings.getModel()));
        root.put("items", items);
        try {
            return OBJECT_MAPPER.writeValueAsString(root);
        } catch (Exception e) {
            throw new IllegalStateException("Responses 续接状态序列化失败", e);
        }
    }

    public List<MessagePart> restore(String json, LLMSettings settings) {
        if (StringUtils.isBlank(json)) {
            return List.of();
        }
        if (!isResponses(settings)) {
            throw new IllegalStateException("非 Responses 请求不能恢复 Responses 续接状态");
        }
        try {
            JsonNode root = OBJECT_MAPPER.readTree(json);
            if (root == null || root.path("version").asInt(-1) != VERSION
                    || !ApiMode.RESPONSES.value().equalsIgnoreCase(root.path("protocol").asText())) {
                throw new IllegalStateException("Responses 续接状态版本或协议不匹配");
            }
            if (!same(root.path("apiId"), settings.getApiId())
                    || !same(root.path("model"), settings.getModel())) {
                throw new IllegalStateException("Responses 续接状态与当前 API/模型不匹配");
            }
            JsonNode items = root.path("items");
            if (!items.isArray()) {
                throw new IllegalStateException("Responses 续接状态缺少 items");
            }
            List<MessagePart> parts = new ArrayList<>();
            for (JsonNode item : items) {
                MessagePart part = decodePart(item);
                if (part == null) {
                    throw new IllegalStateException("Responses 续接状态包含不支持的 item");
                }
                parts.add(part);
            }
            return List.copyOf(parts);
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Responses 续接状态损坏", e);
        }
    }

    private boolean isMeaningful(MessagePart part) {
        if (part instanceof TextPart textPart) {
            return StringUtils.isNotBlank(textPart.text()) || textPart.payload() != null;
        }
        if (part instanceof ReasoningPart reasoningPart) {
            return StringUtils.isNotBlank(reasoningPart.text())
                    || StringUtils.isNotBlank(reasoningPart.summary())
                    || reasoningPart.payload() != null;
        }
        if (part instanceof ToolCallPart toolCallPart) {
            AssistantMessage.ToolCall toolCall = toolCallPart.toolCall();
            return toolCall != null
                    && (StringUtils.isNotBlank(toolCall.id())
                    || StringUtils.isNotBlank(toolCall.name())
                    || StringUtils.isNotBlank(toolCall.arguments()));
        }
        if (part instanceof UnknownPart unknownPart) {
            return StringUtils.isNotBlank(unknownPart.rawJson()) || unknownPart.payload() != null;
        }
        return true;
    }

    private Map<String, Object> encodePart(MessagePart part) {
        if (part instanceof TextPart textPart) {
            Map<String, Object> item = base("text", textPart.payload(), textPart.attributes());
            item.put("text", textPart.text());
            return item;
        }
        if (part instanceof ReasoningPart reasoningPart) {
            Map<String, Object> item = base("reasoning", reasoningPart.payload(), reasoningPart.attributes());
            item.put("text", reasoningPart.text());
            item.put("summary", reasoningPart.summary());
            return item;
        }
        if (part instanceof ToolCallPart toolCallPart) {
            AssistantMessage.ToolCall call = toolCallPart.toolCall();
            Map<String, Object> item = base("tool_call", toolCallPart.payload(), toolCallPart.attributes());
            if (call != null) {
                item.put("id", call.id());
                item.put("toolCallType", call.type());
                item.put("name", call.name());
                item.put("arguments", call.arguments());
            }
            return item;
        }
        if (part instanceof UnknownPart unknownPart) {
            Map<String, Object> item = base("unknown", unknownPart.payload(), unknownPart.attributes());
            item.put("provider", unknownPart.provider());
            item.put("kind", unknownPart.kind());
            item.put("rawJson", unknownPart.rawJson());
            return item;
        }
        return null;
    }

    private MessagePart decodePart(JsonNode item) {
        String type = item.path("type").asText();
        OpaquePayload payload = decodePayload(item.path("payload"));
        Map<String, String> attributes = decodeAttributes(item.path("attributes"));
        return switch (type) {
            case "text" -> new TextPart(nullableText(item, "text"), payload, attributes);
            case "reasoning" -> new ReasoningPart(
                    nullableText(item, "text"), nullableText(item, "summary"), payload, attributes);
            case "tool_call" -> new ToolCallPart(
                    new AssistantMessage.ToolCall(
                            nullableText(item, "id"),
                            nullableText(item, "toolCallType"),
                            nullableText(item, "name"),
                            nullableText(item, "arguments")),
                    payload,
                    attributes);
            case "unknown" -> new UnknownPart(
                    StringUtils.defaultIfBlank(nullableText(item, "provider"), PROVIDER),
                    StringUtils.defaultIfBlank(nullableText(item, "kind"), "unknown"),
                    nullableText(item, "rawJson"),
                    payload,
                    attributes);
            default -> null;
        };
    }

    private Map<String, Object> base(String type, OpaquePayload payload, Map<String, String> attributes) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("type", type);
        if (payload != null) {
            Map<String, Object> encoded = new LinkedHashMap<>();
            encoded.put("provider", payload.provider());
            encoded.put("kind", payload.kind());
            encoded.put("data", payload.data());
            item.put("payload", encoded);
        }
        if (attributes != null && !attributes.isEmpty()) {
            item.put("attributes", attributes);
        }
        return item;
    }

    private OpaquePayload decodePayload(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        return new OpaquePayload(
                nullableText(node, "provider"),
                nullableText(node, "kind"),
                nullableText(node, "data"));
    }

    private Map<String, String> decodeAttributes(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return Map.of();
        }
        Map<String, String> attributes = new LinkedHashMap<>();
        node.fields().forEachRemaining(entry -> {
            if (!entry.getValue().isNull()) {
                attributes.put(entry.getKey(), entry.getValue().asText());
            }
        });
        return attributes;
    }

    private static String nullableText(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private static boolean same(JsonNode stored, String current) {
        String left = stored == null || stored.isNull() ? null : StringUtils.trimToNull(stored.asText());
        String right = StringUtils.trimToNull(current);
        return StringUtils.equals(left, right);
    }

    private static boolean isResponses(LLMSettings settings) {
        return settings != null && ApiMode.RESPONSES.value().equalsIgnoreCase(
                StringUtils.defaultIfBlank(settings.getApiMode(), ApiMode.RESPONSES.value()));
    }
}
