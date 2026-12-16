package org.wwz.ai.infrastructure.llm.springai;

import org.apache.commons.lang3.StringUtils;
import org.springframework.ai.chat.messages.AbstractMessage;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.messages.part.MessagePart;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.chat.messages.part.TextPart;
import org.springframework.ai.chat.messages.part.ToolCallPart;
import org.springframework.ai.content.Media;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Component;
import org.springframework.util.MimeType;
import org.springframework.util.MimeTypeUtils;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.llm.LlmMessage;
import org.wwz.ai.domain.agent.runtime.llm.LlmToolCall;
import org.wwz.ai.domain.agent.runtime.llm.ReasoningContentExtractor;
import org.wwz.ai.domain.agent.runtime.llm.content.FileBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.ImageBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContentBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.ResourceLinkBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.TextBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.VideoBlock;
import org.wwz.ai.domain.agent.runtime.util.StringUtil;

import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Domain Message 到 Spring AI Message 的防腐层转换。
 */
@Component
public class SpringAiMessageMapper {

    @Resource
    private CuteConfig cuteConfig;

    @Resource
    private ResponsesContinuationCodec responsesContinuationCodec;

    public List<org.springframework.ai.chat.messages.Message> convert(List<LlmMessage> messages) {
        return convert(messages, null);
    }

    public List<org.springframework.ai.chat.messages.Message> convert(List<LlmMessage> messages,
                                                                       LLMSettings settings) {
        List<org.springframework.ai.chat.messages.Message> convertedMessages = new ArrayList<>();
        Map<String, String> toolCallNameIndex = new LinkedHashMap<>();
        if (messages == null || messages.isEmpty()) {
            return convertedMessages;
        }

        for (LlmMessage message : messages) {
            if (message == null || message.getRole() == null) {
                continue;
            }
            if (message.getRole() == RoleType.TOOL) {
                String toolCallId = StringUtils.trimToEmpty(message.getToolCallId());
                if (StringUtils.isBlank(toolCallNameIndex.get(toolCallId))) {
                    continue;
                }
                ProjectedModelContent projected = project(message.getModelContent(), message.getContent());
                convertedMessages.add(toToolResponseMessage(message, toolCallNameIndex, projected.text()));
                if (!projected.media().isEmpty()) {
                    convertedMessages.add(toToolMediaUserMessage(message, toolCallNameIndex, projected.media()));
                }
            } else {
                org.springframework.ai.chat.messages.Message converted = convertMessage(message, settings);
                if (converted != null) {
                    convertedMessages.add(converted);
                }
            }
            indexAssistantToolCalls(message, toolCallNameIndex);
        }
        return convertedMessages;
    }

    private org.springframework.ai.chat.messages.Message convertMessage(LlmMessage message,
                                                                        LLMSettings settings) {
        return switch (message.getRole()) {
            case SYSTEM -> new SystemMessage(StringUtils.defaultString(message.getContent()));
            case USER -> toUserMessage(message);
            case ASSISTANT -> toAssistantMessage(message, settings);
            default -> throw new IllegalArgumentException("Unsupported message role: " + message.getRole());
        };
    }

    private UserMessage toUserMessage(LlmMessage message) {
        ProjectedModelContent projected = project(message.getModelContent(), message.getContent());
        if (projected.media().isEmpty()) {
            return new UserMessage(projected.text());
        }
        return UserMessage.builder()
                .text(projected.text())
                .media(projected.media())
                .build();
    }

    private AssistantMessage toAssistantMessage(LlmMessage message, LLMSettings settings) {
        ProjectedModelContent projected = project(message.getModelContent(), message.getContent());
        Map<String, Object> properties = new LinkedHashMap<>();
        if (StringUtils.isNotBlank(message.getReasoningContent())) {
            properties.put(ReasoningContentExtractor.METADATA_REASONING_CONTENT, message.getReasoningContent());
        }
        if (StringUtils.isNotBlank(message.getProviderStateJson())) {
            properties.put("providerStateJson", message.getProviderStateJson());
        }
        AssistantMessage.Builder builder = AssistantMessage.builder()
                .properties(properties);
        if (StringUtils.isNotBlank(projected.text())) {
            builder.content(projected.text());
        }
        List<MessagePart> parts = mergeParts(message, settings, projected.text());
        if (!parts.isEmpty()) {
            builder.parts(parts);
        }
        if (!projected.media().isEmpty()) {
            builder.media(projected.media());
        }
        return builder.build();
    }

    /**
     * Responses 的 provider state 只是隐藏附件的骨架；正文和工具调用以领域消息为准。
     * provider part 缺失、为空或只带半截参数时，必须由领域消息补齐，不能反过来覆盖它。
     */
    private List<MessagePart> mergeParts(LlmMessage message, LLMSettings settings, String projectedText) {
        List<MessagePart> providerParts = StringUtils.isBlank(message.getProviderStateJson())
                ? List.of()
                : responsesContinuationCodec.restore(message.getProviderStateJson(), settings);
        List<LlmToolCall> domainToolCalls = message.getToolCalls() == null
                ? List.of()
                : message.getToolCalls();
        Map<String, LlmToolCall> domainById = new LinkedHashMap<>();
        for (LlmToolCall toolCall : domainToolCalls) {
            if (toolCall != null && StringUtils.isNotBlank(toolCall.getId())) {
                domainById.put(toolCall.getId(), toolCall);
            }
        }

        boolean domainOwnsToolCalls = !domainToolCalls.isEmpty();
        Set<String> mergedToolCallIds = new HashSet<>();
        List<MessagePart> merged = new ArrayList<>();
        for (MessagePart part : providerParts) {
            if (part instanceof TextPart textPart) {
                if (StringUtils.isBlank(textPart.text()) && textPart.payload() == null) {
                    continue;
                }
                // content 由 builder.content 统一写入，避免 provider 文本与领域正文重复。
                if (StringUtils.isNotBlank(projectedText)) {
                    continue;
                }
                merged.add(part);
            } else if (part instanceof ReasoningPart reasoningPart) {
                if (StringUtils.isBlank(reasoningPart.text())
                        && StringUtils.isBlank(reasoningPart.summary())
                        && reasoningPart.payload() == null) {
                    continue;
                }
                merged.add(part);
            } else if (part instanceof ToolCallPart toolCallPart) {
                String toolCallId = toolCallPart.toolCall() == null
                        ? null
                        : toolCallPart.toolCall().id();
                if (domainOwnsToolCalls) {
                    LlmToolCall domainToolCall = domainById.get(toolCallId);
                    if (domainToolCall == null || mergedToolCallIds.contains(toolCallId)) {
                        // 领域层已经有完整工具调用清单，provider 里对不上的旧调用不能回放成孤儿调用。
                        continue;
                    }
                    // 保留 provider 的 itemId / opaque payload，参数换回领域层的完整值。
                    merged.add(new ToolCallPart(
                            toSpringToolCall(domainToolCall),
                            toolCallPart.payload(),
                            toolCallPart.attributes()));
                    mergedToolCallIds.add(toolCallId);
                } else {
                    // HITL resume 等场景：工具调用只存在于 provider state，必须保留。
                    merged.add(part);
                }
            } else {
                merged.add(part);
            }
        }

        for (LlmToolCall toolCall : domainToolCalls) {
            if (toolCall != null && !mergedToolCallIds.contains(toolCall.getId())) {
                // Spring AI 的 getToolCalls() 从完整 ToolCallPart 派生，不能再调 builder.toolCalls 造成重复。
                merged.add(ToolCallPart.of(toSpringToolCall(toolCall)));
                if (StringUtils.isNotBlank(toolCall.getId())) {
                    mergedToolCallIds.add(toolCall.getId());
                }
            }
        }
        if (StringUtils.isNotBlank(message.getReasoningContent()) && !hasReasoningPart(merged)) {
            int toolCallIndex = firstToolCallIndex(merged);
            merged.add(toolCallIndex < 0 ? merged.size() : toolCallIndex,
                    ReasoningPart.of(message.getReasoningContent()));
        }
        return merged;
    }

    private boolean hasReasoningPart(List<MessagePart> parts) {
        for (MessagePart part : parts) {
            if (part instanceof ReasoningPart reasoningPart
                    && (StringUtils.isNotBlank(reasoningPart.text())
                    || StringUtils.isNotBlank(reasoningPart.summary())
                    || reasoningPart.payload() != null)) {
                return true;
            }
        }
        return false;
    }

    private int firstToolCallIndex(List<MessagePart> parts) {
        for (int i = 0; i < parts.size(); i++) {
            if (parts.get(i) instanceof ToolCallPart) {
                return i;
            }
        }
        return -1;
    }

    private AssistantMessage.ToolCall toSpringToolCall(LlmToolCall toolCall) {
        return new AssistantMessage.ToolCall(
                toolCall.getId(),
                toolCall.getType(),
                toolCall.getName(),
                toolCall.getArguments());
    }

    private ToolResponseMessage toToolResponseMessage(LlmMessage message,
                                                      Map<String, String> toolCallNameIndex,
                                                      String content) {
        String toolCallId = StringUtils.trimToEmpty(message.getToolCallId());
        String toolName = StringUtils.defaultIfBlank(toolCallNameIndex.get(toolCallId), "tool");
        String responseData = StringUtil.textDesensitization(
                StringUtils.defaultString(content), cuteConfig.getSensitivePatterns());
        ToolResponseMessage.ToolResponse response =
                new ToolResponseMessage.ToolResponse(toolCallId, toolName, responseData);
        return ToolResponseMessage.builder()
                .responses(List.of(response))
                .metadata(Map.of(AbstractMessage.MESSAGE_TYPE, MessageType.TOOL.getValue()))
                .build();
    }

    private UserMessage toToolMediaUserMessage(LlmMessage message,
                                               Map<String, String> toolCallNameIndex,
                                               List<Media> media) {
        String toolCallId = StringUtils.trimToEmpty(message.getToolCallId());
        String toolName = toolCallNameIndex.getOrDefault(toolCallId, "tool");
        return UserMessage.builder()
                .text("[tool media] tool=" + toolName + " tool_call_id=" + toolCallId)
                .media(media)
                .build();
    }

    private void indexAssistantToolCalls(LlmMessage message, Map<String, String> toolCallNameIndex) {
        if (message.getToolCalls() == null || message.getToolCalls().isEmpty()) {
            return;
        }
        for (LlmToolCall toolCall : message.getToolCalls()) {
            if (toolCall == null || StringUtils.isBlank(toolCall.getId())) {
                continue;
            }
            toolCallNameIndex.put(toolCall.getId(), StringUtils.defaultIfBlank(toolCall.getName(), "tool"));
        }
    }

    private record ProjectedModelContent(String text, List<Media> media) {
    }

    private ProjectedModelContent project(ModelContent content, String fallbackText) {
        if (content == null) {
            return new ProjectedModelContent(StringUtils.defaultString(fallbackText), List.of());
        }
        StringBuilder text = new StringBuilder(content.text());
        List<Media> media = new ArrayList<>();
        for (ModelContentBlock block : content.blocks()) {
            if (block instanceof TextBlock) {
                continue;
            } else if (block instanceof ImageBlock image) {
                if (!addMedia(media, image.getMediaType(), image.getDataUrl())) {
                    appendLine(text, "[image omitted: missing or invalid image data]");
                }
            } else if (block instanceof VideoBlock video) {
                appendLine(text, "[video omitted: " + StringUtils.defaultIfBlank(video.getMediaType(), "video")
                        + "; current model does not accept video media]");
            } else if (block instanceof FileBlock file) {
                if (StringUtils.isNotBlank(file.getText())) {
                    appendLine(text, file.getText());
                } else {
                    appendLine(text, filePlaceholder(file));
                }
            } else if (block instanceof ResourceLinkBlock link) {
                appendLine(text, "[resource_link] name=" + StringUtils.defaultString(link.getName())
                        + ", title=" + StringUtils.defaultString(link.getTitle())
                        + ", uri=" + StringUtils.defaultString(link.getUri()));
            }
        }
        return new ProjectedModelContent(text.toString(), List.copyOf(media));
    }

    private String filePlaceholder(FileBlock file) {
        return "[file omitted: name=" + StringUtils.defaultString(file.getName())
                + ", mediaType=" + StringUtils.defaultString(file.getMediaType())
                + ", uri=" + StringUtils.defaultString(file.getUri())
                + "; current model does not accept file media]";
    }

    private void appendLine(StringBuilder text, String line) {
        if (StringUtils.isBlank(line)) {
            return;
        }
        if (text.length() > 0) {
            text.append('\n');
        }
        text.append(line);
    }

    private boolean addMedia(List<Media> target, String mediaType, String dataUrl) {
        if (StringUtils.isBlank(dataUrl)) {
            return false;
        }
        try {
            target.add(buildMedia(mediaType, dataUrl));
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private Media buildMedia(String mediaType, String dataUrl) {
        String normalized = dataUrl.trim();
        MimeType mimeType = parseMimeType(mediaType);
        if (normalized.startsWith("data:")) {
            int commaIndex = normalized.indexOf(',');
            String metadata = commaIndex > 0 ? normalized.substring(5, commaIndex) : "";
            String mimeTypeValue = metadata.split(";")[0];
            if (StringUtils.isNotBlank(mimeTypeValue)) {
                mimeType = parseMimeType(mimeTypeValue);
            }
            normalized = commaIndex > 0 ? normalized.substring(commaIndex + 1) : normalized;
        }
        return new Media(mimeType, new ByteArrayResource(Base64.getDecoder().decode(normalized)));
    }

    private MimeType parseMimeType(String mediaType) {
        if (StringUtils.isBlank(mediaType)) {
            return MimeTypeUtils.IMAGE_JPEG;
        }
        try {
            return MimeType.valueOf(mediaType);
        } catch (Exception ignored) {
            return MimeTypeUtils.APPLICATION_OCTET_STREAM;
        }
    }
}
