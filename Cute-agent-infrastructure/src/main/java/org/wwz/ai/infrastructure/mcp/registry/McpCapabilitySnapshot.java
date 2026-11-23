package org.wwz.ai.infrastructure.mcp.registry;

import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpCapability;

import java.util.Set;

/**
 * 单次 MCP 初始化后的不可变能力快照。
 */
public record McpCapabilitySnapshot(String mcpId,
                                    String negotiatedProtocol,
                                    Set<McpCapability> declared,
                                    Set<McpCapability> missingRequired) {

    public McpCapabilitySnapshot {
        declared = declared == null ? Set.of() : Set.copyOf(declared);
        missingRequired = missingRequired == null ? Set.of() : Set.copyOf(missingRequired);
    }

    public boolean active() {
        return missingRequired.isEmpty();
    }
}
