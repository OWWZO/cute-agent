package org.wwz.ai.infrastructure.workspace;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContext;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;

/**
 * 本地工作区上下文：会话树根解析仍由 {@link WorkspaceService} 负责，但不向应用层暴露 Path。
 */
@Component
@RequiredArgsConstructor
public class LocalFsWorkspaceContext implements WorkspaceContext {

    private final WorkspaceService workspaceService;

    @Override
    public String providerId() {
        return LocalFsWorkspaceProvider.PROVIDER_ID;
    }

    @Override
    public String resolveRootSessionId(String sessionId) {
        return workspaceService.resolveSessionRootSessionId(sessionId);
    }
}
