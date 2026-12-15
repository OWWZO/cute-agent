package org.wwz.ai.trigger.http.agent.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.wwz.ai.domain.agent.runtime.llm.ContextUsagePayload;
import org.wwz.ai.domain.agent.conversation.TurnOriginMeta;

import java.time.LocalDateTime;

/**
 * Run summary without replay or rich output fields.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ConversationRunSummaryRespVO {

    private String requestId;

    private String turnId;

    private String entryAgent;

    private String status;

    private String runKind;

    private String turnOrigin;

    private TurnOriginMeta originMeta;

    private String queryPreview;

    private String finalSummaryPreview;

    private String finalSummaryText;

    private ContextUsagePayload contextUsage;

    private Integer llmCallCount;

    private Integer toolCallCount;

    private Integer artifactCount;

    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;

    private Long durationMs;

    private Boolean hasReplay;
}
