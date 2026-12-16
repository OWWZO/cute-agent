package org.wwz.ai.domain.agent.runtime.tool.workspace;

/**
 * 工作区文件树条目。relativePath 始终是工作区相对路径，不暴露宿主机绝对路径。
 */
public record WorkspaceEntry(
        String relativePath,
        String name,
        boolean directory,
        long size,
        long modifiedAt,
        String version,
        String contentType
) {
}
