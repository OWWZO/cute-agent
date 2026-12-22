package org.wwz.ai.domain.agent.runtime.tool.common.mcp;

import org.wwz.ai.domain.agent.runtime.tool.contract.ToolNameAliases;

import java.util.Set;

/**
 * MCP 元工具名称。
 */
public final class McpToolNames {

    public static final String TOOL_SEARCH = "tool_search";
    public static final String TOOL_DESCRIBE = "tool_describe";
    public static final String TOOL_CALL = "tool_call";
    public static final String LIST_MCP_RESOURCES = "list_mcp_resources";
    public static final String LIST_MCP_RESOURCE_TEMPLATES = "list_mcp_resource_templates";
    public static final String READ_MCP_RESOURCE = "read_mcp_resource";

    public static final Set<String> BRIDGE_NAMES = Set.of(TOOL_SEARCH, TOOL_DESCRIBE, TOOL_CALL);

    private McpToolNames() {
    }

    public static boolean isBridge(String name) {
        return name != null && BRIDGE_NAMES.contains(ToolNameAliases.canonicalize(name));
    }
}
