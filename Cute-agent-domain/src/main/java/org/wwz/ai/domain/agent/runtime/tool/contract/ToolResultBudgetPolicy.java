package org.wwz.ai.domain.agent.runtime.tool.contract;

import lombok.Builder;
import lombok.Value;

/**
 * 工具结果预算，对齐 ZCode 的 {@code ToolResultBudget}。
 *
 * <p>{@code maxInlineBytes} / {@code maxModelBytes} 的计量单位是 **UTF-8 字节**，
 * 不是 Java {@code String#length()} 的字符数：中文文本一个字符占 3 字节，
 * 按字符截断会让实际入模量达到名义上限的 3 倍。</p>
 */
@Value
@Builder(toBuilder = true)
public class ToolResultBudgetPolicy {

    public static final int DEFAULT_MAX_BYTES = 30_000;
    public static final int DEFAULT_PREVIEW_CHARS = 2_000;

    /** 单次工具结果允许进入模型的媒体总量（base64 解码后的字节）。 */
    public static final int DEFAULT_MAX_MEDIA_BYTES = 40 * 1024 * 1024;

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

    /** 单次工具结果里所有媒体块累计允许的字节数；超出部分转文本占位。 */
    @Builder.Default
    int maxMediaBytes = DEFAULT_MAX_MEDIA_BYTES;

    /** 只指定模型可见上限时的快捷构造，其余字段取默认值。 */
    public static ToolResultBudgetPolicy ofModelCap(int maxModelBytes) {
        return builder()
                .maxInlineBytes(maxModelBytes)
                .maxModelBytes(maxModelBytes)
                .build();
    }
}
