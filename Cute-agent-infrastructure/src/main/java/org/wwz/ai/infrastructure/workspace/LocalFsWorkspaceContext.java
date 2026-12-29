package org.wwz.ai.infrastructure.workspace;

import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContext;

/**
 * 本地工作区上下文：只声明 Provider 身份，不向应用层暴露 Path。
 * 会话到 Home 的解析在 {@link LocalFsWorkspaceProvider} 内按 owner 完成。
 */
@Component
public class LocalFsWorkspaceContext implements WorkspaceContext {

    @Override
    public String providerId() {
        return LocalFsWorkspaceProvider.PROVIDER_ID;
    }
}
