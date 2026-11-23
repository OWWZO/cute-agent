package org.wwz.ai.domain.agent.runtime.tool.mcp.model;

/**
 * 显式选择 Prompt 后的预览结果。正文保持 JSON 字符串，避免管理台耦合 SDK 类型。
 */
public record McpPromptResult(String mcpId, String promptName, String description, String messagesJson) {
}
