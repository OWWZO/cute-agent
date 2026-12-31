package org.wwz.ai.domain.agent.memory;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 上下文链搜索行（agent_context_items + runtime_messages 联表）。
 * id 即 context seq，会话内稳定锚点；第 4 批 session_search 退役后删除。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ContextSearchMessage {

    private Long id;
    private String sessionId;
    private String requestId;
    private String originMessageKey;
    private String runId;
    private Long seqNo;
    private String role;
    private String content;
    private String reasoningContent;
    private String toolCallId;
    private String toolCallsJson;
    private String messageKind;
    private Double searchScore;
    /** 已被 active compaction 替代（不在 live 上下文，仍可检索）。 */
    private Boolean compactedAway;

    public String stableKey() {
        return String.valueOf(sessionId) + ":" + String.valueOf(requestId) + ":" +
                String.valueOf(seqNo);
    }
}
