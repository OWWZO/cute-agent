package org.wwz.ai.infrastructure.mcp.client;

import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpClientScope;
import org.wwz.ai.infrastructure.mcp.model.McpServerDescriptor;

/**
 * 判断一次调用是否需要创建临时 MCP 客户端。
 */
@Component
public class McpClientScopeResolver {

    public boolean requiresTransientRuntime(McpServerDescriptor descriptor) {
        if (descriptor == null) {
            return false;
        }
        McpClientScope scope = descriptor.getClientScope();
        return scope == McpClientScope.PER_REQUEST || scope == McpClientScope.CUSTOM;
    }
}
