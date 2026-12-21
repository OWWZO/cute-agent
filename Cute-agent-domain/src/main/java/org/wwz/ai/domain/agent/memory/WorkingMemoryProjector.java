package org.wwz.ai.domain.agent.memory;

import com.alibaba.fastjson.JSON;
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
 * Memory Message 与 working_memory 行表互转。
 */
@Slf4j
public class WorkingMemoryProjector {

    public List<WorkingMemoryMessage> project(List<Message> messages, String sessionId, String requestId, Long runId) {
        return project(messages, sessionId, WorkingMemoryScopes.MAIN, requestId, runId);
    }

    public List<WorkingMemoryMessage> project(List<Message> messages,
                                              String sessionId,
                                              String memoryScope,
                                              String requestId,
                                              Long runId) {
        return project(messages, sessionId, memoryScope, requestId, runId, 0);
    }

    /**
     * @param seqOffset 本批消息在目标 turn 内的起始 seq（增量追加时接在已有行之后）
     */
    public List<WorkingMemoryMessage> project(List<Message> messages,
                                              String sessionId,
                                              String memoryScope,
                                              String requestId,
                                              Long runId,
                                              int seqOffset) {
        // working_memory 是跨轮 prompt 的投影，不是历史回放账本；这里只保存下一轮 hydrate 所需字段。
        if (messages == null || messages.isEmpty()) {
            return List.of();
        }
        String scope = WorkingMemoryScopes.normalize(memoryScope);
        List<WorkingMemoryMessage> rows = new ArrayList<>(messages.size());
        int seq = Math.max(0, seqOffset);
        for (Message message : messages) {
            if (message == null || message.getRole() == null) {
                continue;
            }
            // session_env 必须入库：跨轮 messages 前缀续写依赖首轮 env
            rows.add(WorkingMemoryMessage.builder()
                    .sessionId(sessionId)
                    .memoryScope(scope)
                    .requestId(requestId)
                    .originMessageKey(StringUtils.defaultIfBlank(message.getOriginMessageKey(),
                            StringUtils.defaultString(requestId) + ":" + seq))
                    .runId(runId)
                    .seqNo(seq++)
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
                    .messageKind(resolveMessageKind(message))
                    .visibility(Boolean.TRUE.equals(message.getModelOnly()) ? "MODEL_ONLY" : "ALL")
                    .tokenEstimate(0)
                    .deleted(0)
                    .build());
        }
        return rows;
    }

    public List<Message> hydrate(List<WorkingMemoryMessage> rows) {
        // 行表按 sequence 恢复为 Memory 消息，未知 kind 仍保留正文，避免投影升级导致历史内容丢失。
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<Message> messages = new ArrayList<>(rows.size());
        for (WorkingMemoryMessage row : rows) {
            if (row == null || StringUtils.isBlank(row.getRole())) {
                continue;
            }
            RoleType role = parseRole(row.getRole());
            if (role == null) {
                // 未来/损坏的 role 不能猜成 USER：那会把历史内容当成用户输入塞回 prompt。
                log.warn("working_memory row skipped: unknown role={} sessionId={} seqNo={}",
                        row.getRole(), row.getSessionId(), row.getSeqNo());
                continue;
            }
            List<ToolCall> toolCalls = parseToolCalls(row.getToolCallsJson());
            ModelContent modelContent = parseModelContent(row.getContentBlocksJson());
            // originMessageKey 是跨投影身份；hydrate 必须带回它，
            // 否则 Responses 的 llm:<invocationId> 锚点会在重新投影时丢失。
            String originMessageKey = row.getOriginMessageKey();
            if (role == RoleType.TOOL) {
                Message message = modelContent != null
                        ? Message.toolMessage(modelContent, row.getToolCallId(), originMessageKey)
                        : Message.toolMessage(row.getContent(), row.getToolCallId(), (String) null, originMessageKey);
                messages.add(message);
            } else if (role == RoleType.ASSISTANT && toolCalls != null && !toolCalls.isEmpty()) {
                Message message = Message.fromToolCalls(row.getContent(), row.getReasoningContent(),
                        toolCalls, originMessageKey);
                message.setModelContent(modelContent);
                messages.add(message);
            } else if (role == RoleType.ASSISTANT) {
                messages.add(Message.builder()
                        .role(RoleType.ASSISTANT)
                        .content(row.getContent())
                        .reasoningContent(row.getReasoningContent())
                        .modelContent(modelContent)
                        .originMessageKey(originMessageKey)
                        .build());
            } else if (role == RoleType.SYSTEM) {
                messages.add(Message.builder()
                        .role(RoleType.SYSTEM)
                        .content(row.getContent())
                        .modelContent(modelContent)
                        .originMessageKey(originMessageKey)
                        .build());
            } else {
                messages.add(Message.builder()
                        .role(RoleType.USER)
                        .content(row.getContent())
                        .modelContent(modelContent)
                        .originMessageKey(originMessageKey)
                        .build());
            }
            // 投影时写进 visibility 的「只给模型看」必须还原回来：
            // 否则重新投影会按普通消息处理，把后台任务通知渲染给用户。
            if ("MODEL_ONLY".equalsIgnoreCase(row.getVisibility())) {
                messages.get(messages.size() - 1).setModelOnly(Boolean.TRUE);
                messages.get(messages.size() - 1).setModelOnlyKind(row.getMessageKind());
            }
        }
        return messages;
    }

    private ModelContent parseModelContent(String json) {
        return StringUtils.isBlank(json) ? null : ModelContent.fromJsonLenient(json);
    }

    private String resolveMessageKind(Message message) {
        // 后台任务通知、附件清单等「只给模型看、不展示给用户」的消息单独归类，
        // 回放时才能靠 messageKind 还原 modelOnly，而不是当成普通用户提问。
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
