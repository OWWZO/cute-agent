package org.wwz.ai.application.catalog.mcp;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.catalog.ApplicationResult;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpCompletionResult;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpPromptInfo;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpPromptResult;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpRuntimeStatus;
import org.wwz.ai.domain.agent.runtime.tool.mcp.port.McpPromptCatalog;
import org.wwz.ai.types.enums.ResponseCode;

import java.util.List;
import java.util.Map;

/**
 * MCP Prompt/Completion 管理用例。Prompt 只能被显式读取，不自动拼入系统提示词。
 */
@Service
@RequiredArgsConstructor
public class McpPromptApplicationService {

    @Autowired(required = false)
    private McpPromptCatalog promptCatalog;

    public ApplicationResult<List<McpPromptInfo>> listPrompts(String mcpId) {
        if (promptCatalog == null) {
            return ApplicationResult.failure(ResponseCode.UN_ERROR, "MCP Prompt 目录未装配", null);
        }
        return ApplicationResult.success(promptCatalog.listPrompts(mcpId));
    }

    public ApplicationResult<McpPromptResult> getPrompt(String mcpId,
                                                        String name,
                                                        Map<String, Object> arguments) {
        if (promptCatalog == null) {
            return ApplicationResult.failure(ResponseCode.UN_ERROR, "MCP Prompt 目录未装配", null);
        }
        return ApplicationResult.success(promptCatalog.getPrompt(mcpId, name, arguments));
    }

    public ApplicationResult<McpCompletionResult> complete(String mcpId,
                                                           String promptName,
                                                           String argumentName,
                                                           String value) {
        if (promptCatalog == null) {
            return ApplicationResult.failure(ResponseCode.UN_ERROR, "MCP Completion 目录未装配", null);
        }
        return ApplicationResult.success(promptCatalog.complete(mcpId, promptName, argumentName, value));
    }

    public ApplicationResult<McpRuntimeStatus> runtimeStatus(String mcpId) {
        if (promptCatalog == null) {
            return ApplicationResult.failure(ResponseCode.UN_ERROR, "MCP 运行时目录未装配", null);
        }
        return ApplicationResult.success(promptCatalog.runtimeStatus(mcpId));
    }
}
