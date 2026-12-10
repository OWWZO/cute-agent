package org.wwz.ai.domain.agent.runtime.tool.workspace;

/** 工作区文件或目录不存在（含根目录尚未落盘）。 */
public class WorkspaceFileMissingException extends RuntimeException {

    public WorkspaceFileMissingException(String message) {
        super(message);
    }
}
