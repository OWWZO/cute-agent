package org.wwz.ai.domain.agent.runtime.tool.workspace;

/** 目标路径越出工作区根，或文件读取面拒绝访问。 */
public class WorkspaceFileAccessDeniedException extends RuntimeException {

    public WorkspaceFileAccessDeniedException(String message) {
        super(message);
    }
}
