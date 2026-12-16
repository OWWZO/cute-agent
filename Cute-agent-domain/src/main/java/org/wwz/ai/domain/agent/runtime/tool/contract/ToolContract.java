package org.wwz.ai.domain.agent.runtime.tool.contract;

import lombok.Builder;
import lombok.Value;

import java.util.Map;

/**
 * 工具完整契约，对齐 ZCode 的 {@code ToolContractDeclaration}。
 *
 * <p>工具在 {@code BaseTool#contract(AgentContext)} 中只声明自己关心的字段，
 * 缺省字段由 {@link ToolContractRegistry} 补齐。消费方应始终使用注册表解析后的实例。</p>
 */
@Value
@Builder(toBuilder = true)
public class ToolContract {

    ToolMetadata metadata;

    Map<String, Object> inputSchema;

    Map<String, Object> outputSchema;

    /** 旧参数名 → 当前参数名；执行前由 {@code ToolArgumentNormalizer} 归一。 */
    Map<String, String> aliases;

    /** 工具级语义校验；null 表示只用 {@link #inputSchema} 做结构校验。 */
    ToolInputValidator inputValidator;

    boolean strict;

    ToolPermissionPolicy permission;

    ToolResultBudgetPolicy resultBudget;

    ToolTimeoutPolicy timeout;

    ToolCancellationPolicy cancellation;

    ToolTracePolicy trace;

    public String name() {
        return metadata == null ? null : metadata.getName();
    }

    public String getName() {
        return name();
    }

    public boolean readOnly() {
        return metadata != null && metadata.isReadOnly();
    }

    public boolean destructive() {
        return metadata != null && metadata.isDestructive();
    }

    public boolean concurrentSafe() {
        return metadata != null && metadata.isConcurrentSafe();
    }

    public Boolean allowedInPlanMode() {
        return metadata == null ? null : metadata.getAllowedInPlanMode();
    }

    public ToolSideEffectScope sideEffectScope() {
        return permission == null ? null : permission.getSideEffectScope();
    }
}
