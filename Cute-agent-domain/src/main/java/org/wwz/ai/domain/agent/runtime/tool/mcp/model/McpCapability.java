package org.wwz.ai.domain.agent.runtime.tool.mcp.model;

import org.apache.commons.lang3.StringUtils;

/**
 * MCP 服务可声明和校验的能力。
 */
public enum McpCapability {

    TOOLS,
    RESOURCES,
    PROMPTS,
    COMPLETIONS;

    public static McpCapability fromValue(String value) {
        if (StringUtils.isBlank(value)) {
            throw new IllegalArgumentException("MCP 能力不能为空");
        }
        for (McpCapability capability : values()) {
            if (capability.name().equalsIgnoreCase(value.trim())) {
                return capability;
            }
        }
        throw new IllegalArgumentException("不支持的 MCP 能力: " + value);
    }
}
