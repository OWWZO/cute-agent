package org.wwz.ai.domain.agent.memory;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 上下文链行：agent_context_items 与 runtime_messages 的联表投影。
 * 正文只存 runtime_messages 一份；toolCalls/reasoning/origin 等装配字段
 * 存 context item 的 variant_json，联表时展开到本 DTO。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ContextChainMessage {

    private String contextItemId;
    private String ownerUserId;
    private String sessionId;
    private String agentId;
    private Long seq;
    private String itemKind;
    private String requestId;
    private String runId;
    private String originMessageKey;
    private String role;
    private String content;
    private String reasoningContent;
    private String toolCallId;
    private String toolCallsJson;
    private String contentBlocksJson;
    private String messageKind;
    private String visibility;
    private String variantJson;
    private Integer tokenEstimate;
    private LocalDateTime createTime;
}
