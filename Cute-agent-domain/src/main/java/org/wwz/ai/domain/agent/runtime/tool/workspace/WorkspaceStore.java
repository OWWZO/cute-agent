package org.wwz.ai.domain.agent.runtime.tool.workspace;

import org.springframework.core.io.Resource;

import java.util.List;

/**
 * 工作区文件存储端口：列表、stat、打开内容。
 *
 * <p>上层只认 sessionId + 相对路径，不关心文件在本机磁盘、远端沙箱还是对象存储。
 * 本地实现见 {@code LocalFsWorkspaceStore}；接远端时替换实现即可，预览接口和前端
 * 的 URL 形状不变。</p>
 */
public interface WorkspaceStore {

    WorkspaceTree list(String sessionId, String path, Integer limit, Integer maxDepth);

    WorkspaceEntry stat(String sessionId, String path);

    WorkspaceContent open(String sessionId, String path);

    record WorkspaceTree(List<WorkspaceEntry> files, boolean truncated, int total) {
    }

    record WorkspaceEntry(
            String relativePath,
            String name,
            boolean directory,
            long size,
            long modifiedAt,
            String version,
            String contentType
    ) {
    }

    record WorkspaceContent(
            String fileName,
            long size,
            String contentType,
            String version,
            Resource resource
    ) {
    }
}
