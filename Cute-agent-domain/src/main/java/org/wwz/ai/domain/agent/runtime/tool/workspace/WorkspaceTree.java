package org.wwz.ai.domain.agent.runtime.tool.workspace;

import java.util.List;

/**
 * 工作区文件树查询结果。
 */
public record WorkspaceTree(
        List<WorkspaceEntry> files,
        boolean truncated,
        int total
) {
}
