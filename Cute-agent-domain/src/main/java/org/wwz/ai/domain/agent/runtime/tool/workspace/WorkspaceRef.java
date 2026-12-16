package org.wwz.ai.domain.agent.runtime.tool.workspace;

/**
 * 会话工作区的稳定身份。
 *
 * <p>{@code sessionId} 是发起访问的会话（子会话或用户选中的会话），
 * {@code rootSessionId} 是共享同一份工作区的会话树根。Provider 实现只认这个身份，
 * 不直接接收宿主机路径。</p>
 */
public record WorkspaceRef(
        String providerId,
        String sessionId,
        String rootSessionId
) {
}
