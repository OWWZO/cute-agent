package org.wwz.ai.domain.agent.conversation;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * 会话行 wire payload（协议 v3）。
 *
 * <p>每种 {@link ConversationRowKind} 只允许一种 payload 形状。字段在这里是
 * 封闭集合：投影内部的 map 只作为归约载体，序列化时统一经
 * {@link ConversationRowPayloads#of(ConversationRowKind, java.util.Map)} 转换，
 * 多余键不会出现在 wire 上。</p>
 *
 * <p>{@code stage}、{@code input}、{@code output} 等是工具自有 JSON，
 * 用 {@link Object} 原样承载，不在这里二次建模。</p>
 */
public sealed interface ConversationRowPayload {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record TurnHeader(String title,
                      String startedAt,
                      String state,
                      String status,
                      String runOutcome,
                      String runKind,
                      String origin,
                      OriginMeta originMeta,
                      Boolean closed,
                      String conclusionRowId,
                      List<String> runIds,
                      Long toolCount,
                      Long stepCount,
                      Boolean hasTrajectory,
                      Boolean hasToolFailure,
                      List<WorkSegment> workSegments,
                      String endedAt,
                      Long activeMs,
                      Long durationMs) implements ConversationRowPayload {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record WorkSegment(String runId,
                       String state,
                       String startedAt,
                       String endedAt) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record OriginMeta(String backgroundSource,
                      String workId,
                      String title) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record UserInput(String text,
                     List<Attachment> attachments,
                     Boolean accepted) implements ConversationRowPayload {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Attachment(String id,
                      String name,
                      String url,
                      String previewUrl,
                      String downloadUrl,
                      String type,
                      Long size,
                      String relativePath) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record AssistantText(String text,
                         String phase,
                         String format) implements ConversationRowPayload {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Reasoning(String text) implements ConversationRowPayload {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ToolCall(String toolCallId,
                    String streamToolKey,
                    String toolName,
                    String status,
                    String inputText,
                    Boolean inputTruncated,
                    Long inputLength,
                    Long inputBodyLength,
                    Long inputLineCount,
                    Object input,
                    ToolOutput output,
                    ToolError error,
                    Object artifacts,
                    String childSessionId,
                    String childRequestId) implements ConversationRowPayload {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ToolOutput(String text, Object display, Boolean truncated) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ToolError(String code, String message) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Subagent(String childSessionId,
                    String childRequestId,
                    Object input,
                    String agentId,
                    String agentName,
                    String description,
                    String summary,
                    String state,
                    String subAgentPhase,
                    Long subAgentElapsedMs,
                    String subAgentLiveText,
                    List<String> subAgentProgressLines,
                    String toolCallId,
                    String backgroundTaskId,
                    Integer totalTokens,
                    String errorMsg) implements ConversationRowPayload {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Artifact(String path,
                    String title,
                    String mime,
                    String previewUrl,
                    String downloadUrl,
                    Long size,
                    String resourceKey,
                    String toolName,
                    Boolean fileListOnly) implements ConversationRowPayload {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Hitl(String interactionType,
                String prompt,
                Object options,
                String questionId,
                Object questions,
                Object answers,
                String controlId,
                String reason,
                String streamUrl,
                String sessionId,
                String approvalId,
                String planContent,
                String planFilePath,
                Boolean approved,
                String feedback,
                String hitlStatus,
                Boolean resolved) implements ConversationRowPayload {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Plan(String title,
                Object stages,
                Object steps,
                Object stepStatus,
                String text) implements ConversationRowPayload {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record SystemNotice(String messageType,
                        Object stage,
                        String level,
                        String message,
                        String code) implements ConversationRowPayload {
    }
}
