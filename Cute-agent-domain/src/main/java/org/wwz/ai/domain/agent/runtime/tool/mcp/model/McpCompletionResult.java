package org.wwz.ai.domain.agent.runtime.tool.mcp.model;

import java.util.List;

/**
 * MCP Completion 结果。
 */
public record McpCompletionResult(List<String> values, Integer total, Boolean hasMore) {

    public McpCompletionResult {
        values = values == null ? List.of() : List.copyOf(values);
    }
}
