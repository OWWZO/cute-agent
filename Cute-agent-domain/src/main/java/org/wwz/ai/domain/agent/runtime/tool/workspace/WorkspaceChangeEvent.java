package org.wwz.ai.domain.agent.runtime.tool.workspace;

/**
 * 工作区统一变更事件。
 *
 * <p>{@code changedPath} 为 null 表示只能给出目录级失效（轮询实现或目录被删除）；
 * {@code sequence} 由 Provider 单调递增，调用方发现回退或断档时按 RESYNC 处理。</p>
 */
public record WorkspaceChangeEvent(
        String providerId,
        String watchId,
        String rootSessionId,
        String sessionId,
        String dirPath,
        String changedPath,
        WorkspaceChangeKind kind,
        long sequence,
        long occurredAt,
        boolean invalidated
) {
}
