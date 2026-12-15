package org.wwz.ai.trigger.http.agent.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 直接子 Agent 目录条目。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SubagentDirectoryEntryRespVO {

    private String childSessionId;
    private String childRequestId;
    private String agentId;
    private String toolCallId;
    private String backgroundTaskId;
    private String subagentType;
    private String title;
    private String summary;
    private String status;
    private String startedAt;
    private String endedAt;
}
