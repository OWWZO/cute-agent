package org.wwz.ai.domain.agent.runtime.tool.workspace;

/**
 * Provider 能力声明：调用方据此决定监听粒度和内容下发方式。
 */
public record WorkspaceCapabilities(
        boolean recursiveWatch,
        boolean preciseFileEvents,
        boolean needsPolling,
        boolean supportsRedirectContent
) {
}
