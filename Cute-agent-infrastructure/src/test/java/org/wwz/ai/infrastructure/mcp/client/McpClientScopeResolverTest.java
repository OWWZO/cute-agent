package org.wwz.ai.infrastructure.mcp.client;

import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpClientScope;
import org.wwz.ai.infrastructure.mcp.model.McpServerDescriptor;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class McpClientScopeResolverTest {

    private final McpClientScopeResolver resolver = new McpClientScopeResolver();

    @Test
    public void sharedAndDefaultScopesReuseRuntime() {
        assertFalse(resolver.requiresTransientRuntime(descriptor(McpClientScope.SHARED)));
        assertFalse(resolver.requiresTransientRuntime(descriptor(null)));
        assertFalse(resolver.requiresTransientRuntime(null));
    }

    @Test
    public void perRequestAndCustomScopesUseTransientRuntime() {
        assertTrue(resolver.requiresTransientRuntime(descriptor(McpClientScope.PER_REQUEST)));
        assertTrue(resolver.requiresTransientRuntime(descriptor(McpClientScope.CUSTOM)));
    }

    private McpServerDescriptor descriptor(McpClientScope scope) {
        return McpServerDescriptor.builder().clientScope(scope).build();
    }
}
