package org.wwz.ai.domain.agent.runtime.tool.contract;

import lombok.Builder;
import lombok.Value;

/**
 * 工具链路追踪策略，对齐 ZCode 的 {@code ToolTracePolicy}。
 */
@Value
@Builder(toBuilder = true)
public class ToolTracePolicy {

    public enum RecordLevel {
        SUMMARY,
        FULL,
        NONE
    }

    @Builder.Default
    boolean required = true;

    @Builder.Default
    boolean propagateToAdapters = true;

    @Builder.Default
    RecordLevel recordInput = RecordLevel.SUMMARY;

    @Builder.Default
    RecordLevel recordOutput = RecordLevel.SUMMARY;

    public static ToolTracePolicy defaults() {
        return builder().build();
    }
}
