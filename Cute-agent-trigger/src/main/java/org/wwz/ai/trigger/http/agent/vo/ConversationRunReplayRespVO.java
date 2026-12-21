package org.wwz.ai.trigger.http.agent.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.wwz.ai.domain.agent.conversation.TurnOriginMeta;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineItemView;
import org.wwz.ai.domain.agent.runtime.llm.ContextUsagePayload;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 单 run 完整回放的旧响应形状。
 *
 * <p>canonical 行协议上线后，前端改用 {@code /rows}；该 VO 只为旧前端缓存
 * 保留一个兼容期，新代码不要继续依赖它。</p>
 *
 * @deprecated 使用 {@code /api/agent/featured-conversations/{featuredId}/rows}
 */
@Deprecated
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ConversationRunReplayRespVO {

    private String runUid;
    private String requestId;
    private String turnId;
    private String sessionId;
    private String entryAgent;
    private String status;
    private String runKind;
    private String turnOrigin;
    private TurnOriginMeta originMeta;
    private String queryText;
    private String finalSummaryText;
    private Integer llmCallCount;
    private Integer toolCallCount;
    private Integer artifactCount;
    private String errorCode;
    private String errorMsg;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private Long durationMs;
    private ContextUsagePayload contextUsage;

    @Builder.Default
    private List<AgentStreamResponseVO> replayFrames = new ArrayList<>();

    @Builder.Default
    private List<TimelineItemView> timelineItems = new ArrayList<>();
}
