package org.wwz.ai.domain.agent.runtime.tool.contract;

import lombok.Builder;
import lombok.Value;

/**
 * 工具结果预算，对齐 ZCode 的 {@code ToolResultBudget}。
 *
 * <p>当前实现沿用字符长度计量，字段名与 ZCode 保持一致；后续如需按 UTF-8 字节计量，
 * 只需改消费方，不改契约声明。</p>
 */
@Value
@Builder(toBuilder = true)
public class ToolResultBudgetPolicy {

    public static final int DEFAULT_MAX_BYTES = 30_000;
    public static final int DEFAULT_PREVIEW_CHARS = 2_000;

    public enum Strategy {
        INLINE,
        TRUNCATE,
        ARTIFACT
    }

    @Builder.Default
    int maxInlineBytes = DEFAULT_MAX_BYTES;

    @Builder.Default
    int maxModelBytes = DEFAULT_MAX_BYTES;

    @Builder.Default
    Strategy strategy = Strategy.ARTIFACT;

    @Builder.Default
    int previewChars = DEFAULT_PREVIEW_CHARS;

    @Builder.Default
    boolean artifactEnabled = true;

    /** 只指定模型可见上限时的快捷构造，其余字段取默认值。 */
    public static ToolResultBudgetPolicy ofModelCap(int maxModelBytes) {
        return builder()
                .maxInlineBytes(maxModelBytes)
                .maxModelBytes(maxModelBytes)
                .build();
    }
}
