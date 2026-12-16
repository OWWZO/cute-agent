package org.wwz.ai.domain.agent.runtime.tool.workspace;

/**
 * 会话到 WorkspaceRef 的解析端口。
 *
 * <p>应用层只问“这个会话属于哪个 Provider、根会话是谁”，不接触本地路径。</p>
 */
public interface WorkspaceContext {

    String providerId();

    String resolveRootSessionId(String sessionId);

    default WorkspaceRef ref(String sessionId) {
        return new WorkspaceRef(providerId(), sessionId, resolveRootSessionId(sessionId));
    }
}
