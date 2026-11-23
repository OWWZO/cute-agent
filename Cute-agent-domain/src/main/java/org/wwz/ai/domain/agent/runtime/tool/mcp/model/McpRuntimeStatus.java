package org.wwz.ai.domain.agent.runtime.tool.mcp.model;

import java.time.Instant;
import java.util.List;

/**
 * MCP 管理台运行时状态。
 */
public record McpRuntimeStatus(String mcpId,
                               String state,
                               String negotiatedProtocol,
                               List<McpCapability> capabilities,
                               List<McpCapability> missingRequiredCapabilities,
                               String reasonCode,
                               String reason,
                               Instant cooldownRetryAt) {

    public McpRuntimeStatus {
        capabilities = capabilities == null ? List.of() : List.copyOf(capabilities);
        missingRequiredCapabilities = missingRequiredCapabilities == null
                ? List.of()
                : List.copyOf(missingRequiredCapabilities);
    }
}
