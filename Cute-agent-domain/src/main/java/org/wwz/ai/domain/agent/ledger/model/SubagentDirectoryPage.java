package org.wwz.ai.domain.agent.ledger.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 直接子 Agent 目录分页结果。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SubagentDirectoryPage {

    private int revision;
    private List<String> childSessionIds;
    private List<SubagentDirectoryEntry> running;
    private int endedTotal;
    private List<SubagentDirectoryEntry> ended;
    private String nextCursor;
    private boolean hasMore;
    private boolean degraded;
}
