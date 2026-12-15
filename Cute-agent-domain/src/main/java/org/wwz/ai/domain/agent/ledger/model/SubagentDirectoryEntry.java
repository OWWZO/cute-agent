package org.wwz.ai.domain.agent.ledger.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 会话直接子 Agent 目录条目。
 *
 * <p>由直接子会话、直接后台任务和父工具派发三方按稳定身份合并，不能按
 * spawn 顺序配对父子。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SubagentDirectoryEntry {

    private String childSessionId;
    private String childRequestId;
    private String agentId;
    private String toolCallId;
    private String backgroundTaskId;
    private String subagentType;
    private String title;
    private String summary;
    /** running / waiting / blocked / success / failed / cancelled / lost */
    private String status;
    private LocalDateTime startedAt;
    private LocalDateTime endedAt;
    private LocalDateTime createTime;
}
