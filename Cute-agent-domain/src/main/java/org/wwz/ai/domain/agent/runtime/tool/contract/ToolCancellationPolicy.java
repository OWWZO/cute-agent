package org.wwz.ai.domain.agent.runtime.tool.contract;

import lombok.Builder;
import lombok.Value;

/**
 * 工具取消策略，对齐 ZCode 的 {@code ToolCancellationPolicy}。
 */
@Value
@Builder(toBuilder = true)
public class ToolCancellationPolicy {

    public enum Cleanup {
        NONE,
        BEST_EFFORT,
        REQUIRED
    }

    boolean supported;

    @Builder.Default
    Cleanup cleanup = Cleanup.NONE;

    String userVisibleMessage;

    public static ToolCancellationPolicy unsupported() {
        return builder().supported(false).cleanup(Cleanup.NONE).build();
    }

    public static ToolCancellationPolicy supported(Cleanup cleanup, String userVisibleMessage) {
        return builder()
                .supported(true)
                .cleanup(cleanup == null ? Cleanup.BEST_EFFORT : cleanup)
                .userVisibleMessage(userVisibleMessage == null ? "" : userVisibleMessage)
                .build();
    }
}
