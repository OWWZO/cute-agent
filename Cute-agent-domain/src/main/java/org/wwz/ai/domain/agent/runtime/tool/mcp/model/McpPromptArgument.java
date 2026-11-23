package org.wwz.ai.domain.agent.runtime.tool.mcp.model;

/**
 * MCP Prompt 的参数元数据。
 */
public record McpPromptArgument(String name, String description, Boolean required) {

    public boolean isRequired() {
        return Boolean.TRUE.equals(required);
    }
}
