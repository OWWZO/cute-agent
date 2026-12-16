package org.wwz.ai.domain.agent.runtime.tool.workspace;

/**
 * 统一文件变更类型。事件只是失效信号，调用方收到后必须重新读取。
 */
public enum WorkspaceChangeKind {
    CREATED,
    MODIFIED,
    DELETED,
    RENAMED,
    INVALIDATED,
    RESYNC
}
