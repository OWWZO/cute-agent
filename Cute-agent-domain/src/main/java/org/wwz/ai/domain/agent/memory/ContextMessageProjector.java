package org.wwz.ai.domain.agent.memory;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Message 与上下文链行（agent_context_items + runtime_messages）互转。
 * 正文进 runtime_messages；装配必需的 provider 变体字段
 * （origin 锚点、reasoning、toolCalls、原始 kind/visibility、microcompact 改写）
 * 进 context item 的 variant_json，不再复制第二份正文投影。
 */
@Slf4j
public class ContextMessageProjector {

    public List<ContextChainMessage> project(List<Message> messages,
                                             String sessionId,
                                             String requestId,
                                             Long runId) {
        return project(messages, sessionId, requestId, runId, 0L);
    }

    /**
     * @param seqOffset 本批消息在上下文链中的起始 seq（增量追加时接在已落库行之后），
     *                  origin 锚点默认 {@code requestId:seq} 全局唯一，避免跨 step delta 撞键。
     */
    public List<ContextChainMessage> project(List<Message> messages,
                                             String sessionId,
                                             String requestId,
                                             Long runId,
                                             long seqOffset) {
        if (messages == null || messages.isEmpty()) {
            return List.of();
        }
        List<ContextChainMessage> rows = new ArrayList<>(messages.size());
        int index = 0;
        for (Message message : messages) {
            if (message == null || message.getRole() == null) {
                index++;
                continue;
            }
            String origin = StringUtils.defaultIfBlank(message.getOriginMessageKey(),
                    StringUtils.defaultString(requestId) + ":" + (seqOffset + index));
            // 回填 origin 锚点：mid-run 压缩靠它把内存消息对回已落库 seq。
            if (StringUtils.isBlank(message.getOriginMessageKey())) {
                message.setOriginMessageKey(origin);
            }
            String rawKind = resolveMessageKind(message);
            String rawVisibility = Boolean.TRUE.equals(message.getModelOnly()) ? "MODEL_ONLY" : "ALL";
            ContextChainMessage row = ContextChainMessage.builder()
                    .sessionId(sessionId)
                    .requestId(requestId)
                    .runId(runId == null ? null : String.valueOf(runId))
                    .originMessageKey(origin)
                    .role(message.getRole().name())
                    .content(message.getContent())
                    .reasoningContent(message.getReasoningContent())
                    .toolCallId(message.getToolCallId())
                    .toolCallsJson(message.getToolCalls() == null || message.getToolCalls().isEmpty()
                            ? null
                            : JSON.toJSONString(message.getToolCalls()))
                    .contentBlocksJson(message.getModelContent() == null
                            ? null
                            : message.getModelContent().toJson())
                    .messageKind(rawKind)
                    .visibility(rawVisibility)
                    .itemKind(itemKindOf(message.getRole()))
                    .tokenEstimate(0)
                    .build();
            row.setVariantJson(buildVariantJson(row, null, false));
            rows.add(row);
            index++;
        }
        return rows;
    }

    public List<Message> hydrate(List<ContextChainMessage> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<Message> messages = new ArrayList<>(rows.size());
        for (ContextChainMessage row : rows) {
            if (row == null || StringUtils.isBlank(row.getRole())) {
                continue;
            }
            RoleType role = parseRole(row.getRole());
            if (role == null) {
                log.warn("context chain row skipped: unknown role={} sessionId={} seq={}",
                        row.getRole(), row.getSessionId(), row.getSeq());
                continue;
            }
            JSONObject variant = parseVariant(row.getVariantJson());
            String content = variant != null && variant.containsKey("microContent")
                    ? variant.getString("microContent")
                    : row.getContent();
            ModelContent modelContent = variant != null
                    && Boolean.TRUE.equals(variant.getBoolean("microClearModelContent"))
                    ? null
                    : parseModelContent(row.getContentBlocksJson());
            List<ToolCall> toolCalls = parseToolCalls(row.getToolCallsJson());
            String origin = row.getOriginMessageKey();
            Message message;
            if (role == RoleType.TOOL) {
                message = modelContent != null
                        ? Message.toolMessage(modelContent, row.getToolCallId(), origin)
                        : Message.toolMessage(content, row.getToolCallId(), (String) null, origin);
            } else if (role == RoleType.ASSISTANT && toolCalls != null && !toolCalls.isEmpty()) {
                message = Message.fromToolCalls(content, row.getReasoningContent(), toolCalls, origin);
                message.setModelContent(modelContent);
            } else {
                message = Message.builder()
                        .role(role)
                        .content(content)
                        .reasoningContent(role == RoleType.ASSISTANT ? row.getReasoningContent() : null)
                        .modelContent(modelContent)
                        .originMessageKey(origin)
                        .build();
            }
            if ("MODEL_ONLY".equalsIgnoreCase(row.getVisibility())) {
                message.setModelOnly(Boolean.TRUE);
                message.setModelOnlyKind(row.getMessageKind());
            }
            messages.add(message);
        }
        return messages;
    }

    /** variant_json 组装：装配变体字段 + 可选 microcompact 改写。 */
    public static String buildVariantJson(ContextChainMessage row, String microContent,
                                          boolean microClearModelContent) {
        JSONObject variant = new JSONObject(true);
        variant.put("originMessageKey", row.getOriginMessageKey());
        if (StringUtils.isNotBlank(row.getReasoningContent())) {
            variant.put("reasoningContent", row.getReasoningContent());
        }
        if (StringUtils.isNotBlank(row.getToolCallId())) {
            variant.put("toolCallId", row.getToolCallId());
        }
        if (StringUtils.isNotBlank(row.getToolCallsJson())) {
            variant.put("toolCallsJson", row.getToolCallsJson());
        }
        variant.put("messageKind", row.getMessageKind());
        variant.put("visibility", row.getVisibility());
        if (microContent != null) {
            variant.put("microContent", microContent);
            variant.put("microClearModelContent", microClearModelContent);
        }
        return variant.toJSONString();
    }

    public static JSONObject parseVariant(String variantJson) {
        if (StringUtils.isBlank(variantJson)) {
            return null;
        }
        try {
            return JSON.parseObject(variantJson);
        } catch (Exception e) {
            return null;
        }
    }

    public static String itemKindOf(RoleType role) {
        return switch (role) {
            case USER -> "user_message";
            case ASSISTANT -> "assistant_message";
            case TOOL -> "tool_output";
            case SYSTEM -> "system_note";
        };
    }

    /** runtime_messages.message_kind 口径（data-model）：input/intermediate/final/report/note。 */
    public static String runtimeMessageKind(String rawKind) {
        if (rawKind == null) {
            return "note";
        }
        return switch (rawKind) {
            case "query" -> "input";
            case "assistant", "tool_observation" -> "intermediate";
            case "final_summary" -> "final";
            default -> "note";
        };
    }

    public static String runtimeVisibility(String rawVisibility) {
        return "MODEL_ONLY".equalsIgnoreCase(rawVisibility) ? "hidden" : "visible";
    }

    private ModelContent parseModelContent(String json) {
        return StringUtils.isBlank(json) ? null : ModelContent.fromJsonLenient(json);
    }

    private String resolveMessageKind(Message message) {
        if (Boolean.TRUE.equals(message.getModelOnly())) {
            return StringUtils.defaultIfBlank(
                    message.getModelOnlyKind(),
                    Message.MODEL_ONLY_KIND_BACKGROUND_NOTIFICATION);
        }
        if (message.getRole() == RoleType.USER) {
            return "query";
        }
        if (message.getRole() == RoleType.TOOL) {
            return "tool_observation";
        }
        if (message.getRole() == RoleType.ASSISTANT) {
            return "assistant";
        }
        return "system_note";
    }

    private RoleType parseRole(String role) {
        try {
            return RoleType.valueOf(role.trim().toUpperCase());
        } catch (Exception e) {
            return null;
        }
    }

    private List<ToolCall> parseToolCalls(String json) {
        if (StringUtils.isBlank(json)) {
            return Collections.emptyList();
        }
        try {
            List<ToolCall> parsed = JSON.parseArray(json, ToolCall.class);
            return parsed == null ? Collections.emptyList() : parsed;
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }
}
