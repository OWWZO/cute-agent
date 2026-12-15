package org.wwz.ai.trigger.http.agent.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 会话直接子 Agent 目录响应。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SubagentDirectoryRespVO {

    private int revision;
    private List<String> childSessionIds;
    private List<SubagentDirectoryEntryRespVO> running;
    private Ended ended;
    private boolean degraded;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Ended {
        private int total;
        private List<SubagentDirectoryEntryRespVO> items;
        private String nextCursor;
        private boolean hasMore;
    }
}
