package org.wwz.ai.domain.agent.conversation;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 投影内部 payload map → wire payload 的唯一转换点。
 *
 * <p>转换按 kind 白名单拷贝字段：未知键在这里被丢弃，不会上网。
 * 这里不做业务判断，只做形状收口。</p>
 */
public final class ConversationRowPayloads {

    private ConversationRowPayloads() {
    }

    public static ConversationRowPayload of(ConversationRowKind kind,
                                            Map<String, Object> payload) {
        Map<String, Object> source = payload == null ? Map.of() : payload;
        if (kind == null) {
            return systemNotice(source);
        }
        return switch (kind) {
            case TURN_HEADER -> turnHeader(source);
            case USER_INPUT -> userInput(source);
            case ASSISTANT_TEXT -> assistantText(source);
            case REASONING -> new ConversationRowPayload.Reasoning(text(source, "text"));
            case TOOL_CALL -> toolCall(source);
            case ARTIFACT -> artifact(source);
            case PLAN -> plan(source);
            case HITL -> hitl(source);
            case SUBAGENT -> subagent(source);
            case SYSTEM_NOTICE -> systemNotice(source);
        };
    }

    private static ConversationRowPayload.TurnHeader turnHeader(Map<String, Object> source) {
        return new ConversationRowPayload.TurnHeader(
                text(source, "title"),
                text(source, "startedAt"),
                text(source, "state"),
                text(source, "status"),
                text(source, "runOutcome"),
                text(source, "runKind"),
                text(source, "origin"),
                originMeta(source.get("originMeta")),
                bool(source, "closed"),
                text(source, "conclusionRowId"),
                strings(source.get("runIds")),
                number(source, "toolCount"),
                number(source, "stepCount"),
                bool(source, "hasTrajectory"),
                bool(source, "hasToolFailure"),
                segments(source.get("workSegments")),
                text(source, "endedAt"),
                number(source, "activeMs"),
                number(source, "durationMs")
        );
    }

    private static ConversationRowPayload.OriginMeta originMeta(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            return null;
        }
        String backgroundSource = mapText(map, "backgroundSource");
        String workId = mapText(map, "workId");
        String title = mapText(map, "title");
        if (backgroundSource == null && workId == null && title == null) {
            return null;
        }
        return new ConversationRowPayload.OriginMeta(backgroundSource, workId, title);
    }

    private static List<ConversationRowPayload.WorkSegment> segments(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return null;
        }
        List<ConversationRowPayload.WorkSegment> segments = new ArrayList<>(list.size());
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            segments.add(new ConversationRowPayload.WorkSegment(
                    mapText(map, "runId"),
                    mapText(map, "state"),
                    mapText(map, "startedAt"),
                    mapText(map, "endedAt")
            ));
        }
        return segments;
    }

    private static ConversationRowPayload.UserInput userInput(Map<String, Object> source) {
        return new ConversationRowPayload.UserInput(
                text(source, "text"),
                attachments(source.get("attachments")),
                bool(source, "accepted")
        );
    }

    private static List<ConversationRowPayload.Attachment> attachments(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return null;
        }
        List<ConversationRowPayload.Attachment> attachments = new ArrayList<>(list.size());
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            attachments.add(new ConversationRowPayload.Attachment(
                    mapText(map, "id"),
                    mapText(map, "name"),
                    mapText(map, "url"),
                    mapText(map, "previewUrl"),
                    mapText(map, "downloadUrl"),
                    mapText(map, "type"),
                    mapNumber(map, "size"),
                    mapText(map, "relativePath")
            ));
        }
        return attachments;
    }

    private static ConversationRowPayload.AssistantText assistantText(Map<String, Object> source) {
        return new ConversationRowPayload.AssistantText(
                text(source, "text"),
                text(source, "phase"),
                text(source, "format")
        );
    }

    private static ConversationRowPayload.ToolCall toolCall(Map<String, Object> source) {
        return new ConversationRowPayload.ToolCall(
                text(source, "toolCallId"),
                text(source, "streamToolKey"),
                text(source, "toolName"),
                text(source, "status"),
                text(source, "inputText"),
                bool(source, "inputTruncated"),
                number(source, "inputLength"),
                number(source, "inputBodyLength"),
                number(source, "inputLineCount"),
                source.get("input"),
                toolOutput(source.get("output")),
                toolError(source.get("error")),
                source.get("artifacts"),
                text(source, "childSessionId"),
                text(source, "childRequestId")
        );
    }

    private static ConversationRowPayload.ToolOutput toolOutput(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            return null;
        }
        return new ConversationRowPayload.ToolOutput(
                mapText(map, "text"),
                map.get("display"),
                mapBool(map, "truncated")
        );
    }

    private static ConversationRowPayload.ToolError toolError(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            return null;
        }
        String message = mapText(map, "message");
        if (message == null) {
            return null;
        }
        return new ConversationRowPayload.ToolError(mapText(map, "code"), message);
    }

    private static ConversationRowPayload.Subagent subagent(Map<String, Object> source) {
        return new ConversationRowPayload.Subagent(
                text(source, "childSessionId"),
                text(source, "childRequestId"),
                source.get("input"),
                text(source, "agentId"),
                text(source, "agentName"),
                text(source, "description"),
                text(source, "summary"),
                text(source, "state"),
                text(source, "subAgentPhase"),
                number(source, "subAgentElapsedMs"),
                text(source, "subAgentLiveText"),
                strings(source.get("subAgentProgressLines")),
                text(source, "toolCallId"),
                text(source, "backgroundTaskId"),
                integer(source, "totalTokens"),
                text(source, "errorMsg")
        );
    }

    private static ConversationRowPayload.Artifact artifact(Map<String, Object> source) {
        return new ConversationRowPayload.Artifact(
                text(source, "path"),
                text(source, "title"),
                text(source, "mime"),
                text(source, "previewUrl"),
                text(source, "downloadUrl"),
                number(source, "size"),
                text(source, "resourceKey"),
                text(source, "toolName"),
                bool(source, "fileListOnly")
        );
    }

    private static ConversationRowPayload.Hitl hitl(Map<String, Object> source) {
        return new ConversationRowPayload.Hitl(
                text(source, "interactionType"),
                text(source, "prompt"),
                source.get("options"),
                text(source, "questionId"),
                source.get("questions"),
                source.get("answers"),
                text(source, "controlId"),
                text(source, "reason"),
                text(source, "streamUrl"),
                text(source, "sessionId"),
                text(source, "approvalId"),
                text(source, "planContent"),
                text(source, "planFilePath"),
                bool(source, "approved"),
                text(source, "feedback"),
                text(source, "hitlStatus"),
                bool(source, "resolved")
        );
    }

    private static ConversationRowPayload.Plan plan(Map<String, Object> source) {
        return new ConversationRowPayload.Plan(
                text(source, "title"),
                source.get("stages"),
                source.get("steps"),
                source.get("stepStatus"),
                text(source, "text")
        );
    }

    private static ConversationRowPayload.SystemNotice systemNotice(Map<String, Object> source) {
        return new ConversationRowPayload.SystemNotice(
                text(source, "messageType"),
                source.get("stage"),
                text(source, "level"),
                text(source, "message"),
                text(source, "code")
        );
    }

    private static String text(Map<String, Object> source, String key) {
        Object value = source.get(key);
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return text.isBlank() ? null : text;
    }

    private static Long number(Map<String, Object> source, String key) {
        Object value = source.get(key);
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Integer integer(Map<String, Object> source, String key) {
        Long value = number(source, key);
        if (value == null) {
            return null;
        }
        return (int) Math.max(0L, Math.min(Integer.MAX_VALUE, value));
    }

    private static Boolean bool(Map<String, Object> source, String key) {
        Object value = source.get(key);
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof String text) {
            if ("true".equalsIgnoreCase(text)) {
                return Boolean.TRUE;
            }
            if ("false".equalsIgnoreCase(text)) {
                return Boolean.FALSE;
            }
        }
        return null;
    }

    private static List<String> strings(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return null;
        }
        List<String> values = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item != null && !String.valueOf(item).isBlank()) {
                values.add(String.valueOf(item));
            }
        }
        return values;
    }

    private static String mapText(Map<?, ?> source, String key) {
        Object value = source.get(key);
        return value == null || String.valueOf(value).isBlank()
                ? null
                : String.valueOf(value);
    }

    private static Long mapNumber(Map<?, ?> source, String key) {
        Object value = source.get(key);
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Boolean mapBool(Map<?, ?> source, String key) {
        Object value = source.get(key);
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof String text) {
            if ("true".equalsIgnoreCase(text)) {
                return Boolean.TRUE;
            }
            if ("false".equalsIgnoreCase(text)) {
                return Boolean.FALSE;
            }
        }
        return null;
    }
}
