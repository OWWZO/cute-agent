package org.wwz.ai.domain.agent.runtime.tool.contract;

import lombok.Builder;
import lombok.Value;

/**
 * 工具权限策略，对齐 ZCode 的 {@code ToolPermissionSpec}。
 */
@Value
@Builder(toBuilder = true)
public class ToolPermissionPolicy {

    /** 权限能力标识；默认 {@code tool:<name>}。 */
    String permission;

    String reason;

    ToolRiskLevel riskLevel;

    ToolSideEffectScope sideEffectScope;

    boolean needsApproval;

    /** 是否在所有权限模式下都必须显式询问用户。 */
    boolean alwaysAsk;
}
