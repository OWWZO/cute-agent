package org.wwz.ai.domain.agent.ledger.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 父会话工具账本里的直接子 Agent 派发身份。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SubagentDispatchView {

    private Long id;
    private Long runId;
    private String requestId;
    private String sessionId;
    private String toolCallId;
    private String parentToolCallId;
    private String subAgentId;
    private String subAgentType;
    private String subAgentDescription;
    private String childSessionId;
    private String childRequestId;
    private Integer status;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private LocalDateTime createTime;
}
