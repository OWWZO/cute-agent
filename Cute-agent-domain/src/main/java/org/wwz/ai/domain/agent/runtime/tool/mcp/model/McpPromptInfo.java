package org.wwz.ai.domain.agent.runtime.tool.mcp.model;

import java.util.List;

/**
 * MCP Prompt 的供应商无关元数据。
 */
public record McpPromptInfo(String mcpId,
                            String serverKey,
                            String name,
                            String title,
                            String description,
                            List<McpPromptArgument> arguments) {

    public McpPromptInfo {
        arguments = arguments == null ? List.of() : List.copyOf(arguments);
    }
}
