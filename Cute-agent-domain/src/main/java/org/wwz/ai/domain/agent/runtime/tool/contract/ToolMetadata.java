package org.wwz.ai.domain.agent.runtime.tool.contract;

import lombok.Builder;
import lombok.Value;

/**
 * 工具元数据：调度、Plan Mode 与展示共同读取的静态事实。
 */
@Value
@Builder(toBuilder = true)
public class ToolMetadata {

    String name;

    String description;

    boolean readOnly;

    boolean destructive;

    /** 多个工具调用并行执行时是否安全。 */
    boolean concurrentSafe;

    /**
     * Plan Mode 下是否放行。
     * {@code null} 表示条件放行（如仅允许写计划文件）或尚未声明，由既有策略兜底。
     */
    Boolean allowedInPlanMode;
}
