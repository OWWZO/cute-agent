package org.wwz.ai.domain.agent.runtime.tool.contract;

import lombok.Builder;
import lombok.Value;

/**
 * 工具超时策略，对齐 ZCode 的 {@code ToolTimeoutPolicy}。
 */
@Value
@Builder(toBuilder = true)
public class ToolTimeoutPolicy {

    public enum Kind {
        NONE,
        TIMED
    }

    @Builder.Default
    Kind kind = Kind.NONE;

    long defaultMs;

    long maxMs;

    boolean allowCallOverride;

    /** 超时后留给取消与适配器清理的额外墙钟预算。 */
    long cleanupGraceMs;

    public static ToolTimeoutPolicy none() {
        return builder().kind(Kind.NONE).build();
    }

    public static ToolTimeoutPolicy timed(long defaultMs, long maxMs, boolean allowCallOverride) {
        return builder()
                .kind(Kind.TIMED)
                .defaultMs(defaultMs)
                .maxMs(maxMs)
                .allowCallOverride(allowCallOverride)
                .build();
    }

    public boolean isTimed() {
        return kind == Kind.TIMED;
    }
}
