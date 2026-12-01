package org.wwz.ai.domain.agent.memory;

import lombok.Builder;
import lombok.Value;

/**
 * 会话上下文压缩预算。
 *
 * <p>threshold 按模型窗口的固定百分比触发（默认 40%），计数对象是整包请求
 *（system + tools + messages），不再扣 max_tokens / buffer / output-reserve。</p>
 */
@Value
@Builder(toBuilder = true)
public class CompactionBudget {

    public static final double DEFAULT_THRESHOLD_PERCENT = 0.40d;
    public static final int DEFAULT_KEEP_MIN_TOKENS = 10_000;
    public static final int DEFAULT_KEEP_MIN_TEXT_MESSAGES = 5;
    public static final int DEFAULT_KEEP_MAX_TOKENS = 40_000;
    public static final int DEFAULT_MAX_CONSECUTIVE_FAILURES = 3;
    public static final int DEFAULT_CONTEXT_WINDOW = 100_000;
    public static final int DEFAULT_MICRO_KEEP_RECENT_TOOL_RESULTS = 5;
    public static final int DEFAULT_MICRO_TOOL_RESULT_MAX_CHARS = 8_000;
    public static final String CLEARED_TOOL_RESULT =
            "[Old tool result content cleared]";

    boolean enabled;
    boolean llmEnabled;
    boolean microEnabled;
    boolean sessionMemoryEnabled;
    int contextWindow;
    double thresholdPercent;
    int keepMinTokens;
    int keepMinTextMessages;
    int keepMaxTokens;
    int maxConsecutiveFailures;
    double temperature;
    int messageContentCharLimit;
    double summaryTargetRatio;
    int protectFirstN;
    int protectLastN;
    int contentMaxChars;
    int contentHeadChars;
    int contentTailChars;
    int summaryInputMaxChars;
    int summarizerTimeoutSeconds;
    int microKeepRecentToolResults;
    int microToolResultMaxChars;

    /** mid-run（流式中途）是否允许触发压缩；与 @Value 时代 SessionContextCompactionServiceImpl 的同名开关同义。 */
    @Builder.Default
    boolean midRunEnabled = true;

    /** 压缩结果是否回写 working memory 投影；false 只产出审计事件。 */
    @Builder.Default
    boolean persistProjection = true;

    /** 是否写 ai_agent_working_memory_compaction 审计表。 */
    @Builder.Default
    boolean auditEnabled = true;

    /** 审计事件是否携带压缩前后的完整消息 JSON。 */
    @Builder.Default
    boolean auditStoreMessages = true;

    public int threshold() {
        int window = Math.max(contextWindow, 0);
        if (window <= 0) {
            return 1;
        }
        double percent = thresholdPercent > 0 ? thresholdPercent : DEFAULT_THRESHOLD_PERCENT;
        // 所有模型使用同一比例；只有窗口为 0 或配置比例越界时才做安全收口。
        int value = (int) (window * percent);
        return Math.max(1, Math.min(value, window - 1));
    }

    public static CompactionBudget defaults() {
        return CompactionBudget.builder()
                .enabled(true)
                .llmEnabled(true)
                .microEnabled(true)
                .sessionMemoryEnabled(false)
                .contextWindow(DEFAULT_CONTEXT_WINDOW)
                .thresholdPercent(DEFAULT_THRESHOLD_PERCENT)
                .keepMinTokens(DEFAULT_KEEP_MIN_TOKENS)
                .keepMinTextMessages(DEFAULT_KEEP_MIN_TEXT_MESSAGES)
                .keepMaxTokens(DEFAULT_KEEP_MAX_TOKENS)
                .maxConsecutiveFailures(DEFAULT_MAX_CONSECUTIVE_FAILURES)
                .temperature(0.2d)
                .messageContentCharLimit(4000)
                .summaryTargetRatio(0.20d)
                .protectFirstN(3)
                .protectLastN(8)
                .contentMaxChars(6000)
                .contentHeadChars(4000)
                .contentTailChars(1500)
                .summaryInputMaxChars(160000)
                .summarizerTimeoutSeconds(120)
                .microKeepRecentToolResults(DEFAULT_MICRO_KEEP_RECENT_TOOL_RESULTS)
                .microToolResultMaxChars(DEFAULT_MICRO_TOOL_RESULT_MAX_CHARS)
                .midRunEnabled(true)
                .persistProjection(true)
                .auditEnabled(true)
                .auditStoreMessages(true)
                .build();
    }
}
