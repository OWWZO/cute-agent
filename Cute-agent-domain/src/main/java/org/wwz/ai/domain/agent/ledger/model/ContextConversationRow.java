package org.wwz.ai.domain.agent.ledger.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 上下文链会话消息只读联表行（agent_context_items + runtime_messages）。
 * seq 为链内顺序；messageId 为 runtime_messages 主键。
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class ContextConversationRow {

    private String messageId;
    private String sessionId;
    private String requestId;
    private String runId;
    private Long seq;
    private String role;
    private String content;
    private String toolCallId;
    private String toolCallsJson;
    private String messageKind;
    private String visibility;
    private String variantJson;
    private Integer tokenEstimate;
    private LocalDateTime createTime;
}
