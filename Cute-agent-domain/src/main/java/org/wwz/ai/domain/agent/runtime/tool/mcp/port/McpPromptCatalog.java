package org.wwz.ai.domain.agent.runtime.tool.mcp.port;

import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpCompletionResult;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpPromptInfo;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpPromptResult;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpRuntimeStatus;

import java.util.List;
import java.util.Map;

/**
 * 管理台显式使用的 MCP Prompt/Completion/Runtime 查询端口。
 */
public interface McpPromptCatalog {

    List<McpPromptInfo> listPrompts(String serverOrMcpId);

    McpPromptResult getPrompt(String serverOrMcpId, String name, Map<String, Object> arguments);

    McpCompletionResult complete(String serverOrMcpId,
                                 String promptName,
                                 String argumentName,
                                 String value);

    McpRuntimeStatus runtimeStatus(String serverOrMcpId);
}
