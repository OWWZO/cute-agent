package org.wwz.ai.domain.agent.runtime.tool.workspace;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 会话工作区运行时配置。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WorkspaceRuntimeOptions {

    /**
     * 是否启用工作区文件工具。
     */
    @Builder.Default
    private boolean enabled = false;

    /**
     * 工作区根目录模板，支持 {sessionId} 占位。
     */
    @Builder.Default
    private String rootTemplate = "{repoRoot}/cute-tool/skilloutput/{sessionId}";

    @Builder.Default
    private int maxListEntries = 200;
}
