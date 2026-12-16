package org.wwz.ai.domain.agent.runtime.tool.contract;

import java.util.Map;

/**
 * 工具契约声明的轻量快捷入口，避免每个工具重复拼 Builder。
 */
public final class ToolContracts {

    /** 工作区工具的旧路径参数名；模型常按别的工具习惯写成 file_path / filePath。 */
    public static final Map<String, String> PATH_ALIASES = Map.of(
            "file_path", "path",
            "filePath", "path"
    );

    private ToolContracts() {
    }

    public static ToolContract readOnly(ToolSideEffectScope scope,
                                        boolean concurrentSafe,
                                        Boolean allowedInPlanMode) {
        return ToolContract.builder()
                .metadata(ToolMetadata.builder()
                        .readOnly(true)
                        .destructive(false)
                        .concurrentSafe(concurrentSafe)
                        .allowedInPlanMode(allowedInPlanMode)
                        .build())
                .permission(ToolPermissionPolicy.builder()
                        .sideEffectScope(scope)
                        .riskLevel(ToolRiskLevel.LOW)
                        .build())
                .build();
    }

    public static ToolContract mutating(ToolSideEffectScope scope,
                                        boolean destructive,
                                        boolean concurrentSafe,
                                        Boolean allowedInPlanMode) {
        return ToolContract.builder()
                .metadata(ToolMetadata.builder()
                        .readOnly(false)
                        .destructive(destructive)
                        .concurrentSafe(concurrentSafe)
                        .allowedInPlanMode(allowedInPlanMode)
                        .build())
                .permission(ToolPermissionPolicy.builder()
                        .sideEffectScope(scope)
                        .riskLevel(destructive ? ToolRiskLevel.HIGH : ToolRiskLevel.MEDIUM)
                        .build())
                .build();
    }
}
