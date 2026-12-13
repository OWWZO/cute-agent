package org.wwz.ai.domain.agent.runtime.llm;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * 上下文占用分段（驱动输入框 ContextRing）。
 * 单位 token；max 为模型窗口；used 为 prompt_tokens + completion_tokens（有实测时）。
 */
@Data
@Builder
public class ContextUsagePayload {

    private int sys;
    private int tools;
    private int history;
    /**
     * 文件/附件占用的 token。当前估算器没有文件级拆分，附件内容计入 {@link #history}，
     * 因此本字段恒为 0（不是「未统计」）。
     */
    private int files;
    private int max;
    /** 当前请求实际占用；无实测值时回退为 estimatedTotal */
    private int used;
    /** 分段字段的估算合计，可能与 used 不同 */
    private int estimatedTotal;
    private Integer promptTokens;
    private Integer completionTokens;
    /** estimate | measured */
    private String source;
    /** 按来源拆分的展示估算；老数据可为空。 */
    private List<ContextUsageBreakdownItem> breakdown;
    /** estimated | measured */
    private String method;
    private String confidence;
    private String tokenizer;

    public static int measuredUsed(Integer promptTokens, Integer completionTokens) {
        int prompt = promptTokens == null ? 0 : Math.max(0, promptTokens);
        int completion = completionTokens == null ? 0 : Math.max(0, completionTokens);
        return prompt + completion;
    }

    public static ContextUsagePayload fromEstimate(TokenCounter.PromptEstimate est, int max) {
        return fromEstimate(est, max, null);
    }

    public static ContextUsagePayload fromEstimate(TokenCounter.PromptEstimate est,
                                                   int max,
                                                   List<ContextUsageBreakdownItem> breakdown) {
        if (est == null) {
            return ContextUsagePayload.builder()
                    .max(Math.max(max, 1))
                    .source("estimate")
                    .breakdown(breakdown)
                    .method(ContextUsageEstimator.TOKEN_METHOD)
                    .confidence("low")
                    .tokenizer(ContextUsageEstimator.TOKENIZER)
                    .build();
        }
        int used = est.getEstimatedTotalTokens();
        return ContextUsagePayload.builder()
                .sys(est.getSystemTokens())
                .tools(est.getToolTokens())
                .history(est.getMessageTokens())
                .files(0)
                .max(Math.max(max, 1))
                .used(used)
                .estimatedTotal(used)
                .source("estimate")
                .breakdown(breakdown)
                .method(ContextUsageEstimator.TOKEN_METHOD)
                .confidence("low")
                .tokenizer(ContextUsageEstimator.TOKENIZER)
                .build();
    }
}
