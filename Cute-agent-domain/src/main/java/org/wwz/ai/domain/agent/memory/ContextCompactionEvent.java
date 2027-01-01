package org.wwz.ai.domain.agent.memory;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 压缩检查点读模型（表 agent_compactions，spec 034 第 2 批）。
 * 只记摘要与被替代 seq 范围，不再保存压缩前后正文副本。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ContextCompactionEvent {

    public static final String STATUS_COMPLETED = "completed";
    public static final String STATUS_FAILED = "failed";

    private String compactionId;
    private String sessionId;
    private String agentId;
    private String triggerRequestId;
    private String compactRequestId;
    private String strategy;
    private String status;
    private String summaryText;
    private Long replacedFirstSeq;
    private Long replacedLastSeq;
    private Long firstKeptSeq;
    private String previousCompactionId;
    private Integer tokensBefore;
    private Integer tokensAfter;
    private Integer thresholdTokens;
    private String modelName;
    private String errorMessage;
    private LocalDateTime createTime;
    private LocalDateTime completedAt;
}
