package org.wwz.ai.domain.agent.runtime.tool.mcp.model;

import org.apache.commons.lang3.StringUtils;

/**
 * MCP 客户端生命周期作用域。
 */
public enum McpClientScope {

    SHARED,
    PER_REQUEST,
    CUSTOM;

    public static McpClientScope fromValue(String value) {
        if (StringUtils.isBlank(value)) {
            return SHARED;
        }
        for (McpClientScope scope : values()) {
            if (scope.name().equalsIgnoreCase(value.trim())) {
                return scope;
            }
        }
        throw new IllegalArgumentException("不支持的 MCP 客户端作用域: " + value);
    }
}
