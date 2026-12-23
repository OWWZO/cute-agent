package org.wwz.ai.domain.agent.ledger.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

import org.wwz.ai.domain.agent.runtime.llm.ContextUsagePayload;
import org.wwz.ai.domain.agent.conversation.TurnOriginMeta;

/**
 * Run summary used by history pages.
 *
 * <p>The query is a preview; the final answer is complete. Rich tool output,
 * artifacts and replay frames are loaded by the single-run replay endpoint.</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ConversationRunSummary {

    private String requestId;

    /** 用户可见轮次ID；旧数据可能为空。 */
    private String turnId;

    private String entryAgent;

    private Integer status;

    private String queryPreview;

    /** 运行来源语义：user / background_wake。 */
    private String runKind;

    /** 类型化轮次来源：userInput / backgroundResult。 */
    private String turnOrigin;

    /** 后台结果轮展示元数据；仅 backgroundResult 有值。 */
    private TurnOriginMeta originMeta;

    private String finalSummaryPreview;

    private String finalSummaryText;

    /** 本轮最后一次 LLM 调用的上下文占用快照，轻量历史页也会携带。 */
    private ContextUsagePayload contextUsage;

    private Integer llmCallCount;

    private Integer toolCallCount;

    private Integer artifactCount;

    /** 本 Run 的 Token 总量（run 表 {@code total_tokens_total} 列）。 */
    private Integer totalTokens;

    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;

    /** 由 run 表 {@code duration_ms} 列读取；与 startedAt/finishedAt 同源，不另行推导。 */
    private Long durationMs;

    /** 是否具备回放标识（当前按 requestId 非空派生），不代表回放数据一定完整。 */
    private Boolean hasReplay;
}
