package org.wwz.ai.application.catalog.mcp;

/**
 * MCP 配置管理写命令。
 */
public record McpConfigCommand(
        Long id,
        String mcpId,
        String mcpName,
        String transportType,
        String transportConfig,
        String clientScope,
        java.util.List<String> requiredCapabilities,
        Integer cooldownSeconds,
        Integer requestTimeout,
        Integer status) {

    /** 兼容旧调用方的构造器；MCP 新字段缺省为 SHARED / 无必需能力 / 60 秒。 */
    public McpConfigCommand(Long id,
                            String mcpId,
                            String mcpName,
                            String transportType,
                            String transportConfig,
                            Integer requestTimeout,
                            Integer status) {
        this(id, mcpId, mcpName, transportType, transportConfig, null, null, null, requestTimeout, status);
    }
}
