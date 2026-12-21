package org.wwz.ai.domain.agent.runtime.tool.mcp.port;

import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpResourceInfo;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpResourceTemplateInfo;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpToolInfo;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.askuser.McpInput;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;

import java.util.List;
import java.util.Map;

/**
 * MCP 外部能力端口。
 *
 * <p>该端口只暴露领域侧需要的发现、调用、资源和刷新语义，不泄漏 MCP SDK、
 * Spring AI callback、WebClient 或客户端生命周期对象。</p>
 */
public interface McpToolExecutor {

    List<McpToolInfo> listGlobalEnabledTools();

    List<McpToolInfo> listToolsByMcpIds(List<String> mcpIds);

    List<McpResourceInfo> listGlobalEnabledResources();

    List<McpResourceInfo> listResourcesByMcpIds(List<String> mcpIds);

    List<McpResourceInfo> listResources(String serverOrMcpId);

    List<McpResourceTemplateInfo> listGlobalEnabledResourceTemplates();

    List<McpResourceTemplateInfo> listResourceTemplates(String serverOrMcpId);

    boolean hasAnyResources();

    String readResource(String serverOrMcpId, String uri);

    ToolResultPayload callTool(String mcpId, String toolName, Object args);

    /**
     * 带进度回调的 MCP 调用。默认实现保持旧执行器兼容。
     */
    default ToolResultPayload callTool(String mcpId,
                                       String toolName,
                                       Object args,
                                       McpProgressListener progressListener) {
        return callTool(mcpId, toolName, args);
    }

    /**
     * 带 toolCallId 的调用入口，供 MCP InputRequired 生成可续跑凭据。
     */
    default ToolResultPayload callTool(String mcpId,
                                       String toolName,
                                       Object args,
                                       String toolCallId,
                                       McpProgressListener progressListener) {
        return callTool(mcpId, toolName, args, progressListener);
    }

    /**
     * 带 run 取消上下文的调用入口；异步传输实现应把在途请求挂到 run abort 上。
     */
    default ToolResultPayload callTool(String mcpId,
                                       String toolName,
                                       Object args,
                                       String toolCallId,
                                       McpProgressListener progressListener,
                                       AgentContext context) {
        return callTool(mcpId, toolName, args, toolCallId, progressListener);
    }

    /** 带 Responses itemId 的调用入口，保证 MCP progress 与同一张工具卡归并。 */
    default ToolResultPayload callTool(String mcpId,
                                       String toolName,
                                       Object args,
                                       String toolCallId,
                                       String toolItemId,
                                       McpProgressListener progressListener,
                                       AgentContext context) {
        return callTool(mcpId, toolName, args, toolCallId, progressListener, context);
    }

    void reload();

    /** 当前全局启用 MCP 工具发现的兼容别名。 */
    default List<McpToolInfo> discoverConfiguredTools() {
        return listGlobalEnabledTools();
    }

    /** 指定 MCP 工具发现的兼容别名。 */
    default List<McpToolInfo> discoverTools(List<String> mcpIds) {
        return listToolsByMcpIds(mcpIds);
    }

    /** 全局 resources 的兼容别名。 */
    default List<McpResourceInfo> listGlobalResources() {
        return listGlobalEnabledResources();
    }

    /** 以领域工具描述调用 MCP 工具的兼容入口。 */
    default ToolResultPayload callTool(McpToolInfo toolInfo, Object args) {
        return callTool(toolInfo, args, McpProgressListener.NOOP);
    }

    /** 以领域工具描述调用 MCP 工具，并接收执行进度。 */
    default ToolResultPayload callTool(McpToolInfo toolInfo, Object args, McpProgressListener progressListener) {
        if (toolInfo == null || toolInfo.getName() == null || toolInfo.getName().isBlank()) {
            return failure("ToolUnknown Error.");
        }
        String mcpId = toolInfo.getMcpId() == null || toolInfo.getMcpId().isBlank()
                ? toolInfo.getServerKey()
                : toolInfo.getMcpId();
        return callTool(mcpId, toolInfo.resolveWireName(), args,
                progressListener == null ? McpProgressListener.NOOP : progressListener);
    }

    /** 带 toolCallId 的领域工具调用入口。 */
    default ToolResultPayload callTool(McpToolInfo toolInfo,
                                       Object args,
                                       String toolCallId,
                                       McpProgressListener progressListener) {
        return callTool(toolInfo, args, toolCallId, progressListener, null);
    }

    default ToolResultPayload callTool(McpToolInfo toolInfo,
                                       Object args,
                                       String toolCallId,
                                       McpProgressListener progressListener,
                                       AgentContext context) {
        if (toolInfo == null || toolInfo.getName() == null || toolInfo.getName().isBlank()) {
            return failure("ToolUnknown Error.");
        }
        String mcpId = toolInfo.getMcpId() == null || toolInfo.getMcpId().isBlank()
                ? toolInfo.getServerKey()
                : toolInfo.getMcpId();
        return callTool(mcpId, toolInfo.resolveWireName(), args, toolCallId,
                progressListener == null ? McpProgressListener.NOOP : progressListener, context);
    }

    default ToolResultPayload callTool(McpToolInfo toolInfo,
                                       Object args,
                                       String toolCallId,
                                       String toolItemId,
                                       McpProgressListener progressListener,
                                       AgentContext context) {
        if (toolInfo == null || toolInfo.getName() == null || toolInfo.getName().isBlank()) {
            return failure("ToolUnknown Error.");
        }
        String mcpId = toolInfo.getMcpId() == null || toolInfo.getMcpId().isBlank()
                ? toolInfo.getServerKey()
                : toolInfo.getMcpId();
        return callTool(mcpId, toolInfo.resolveWireName(), args, toolCallId, toolItemId,
                progressListener == null ? McpProgressListener.NOOP : progressListener, context);
    }

    /** 历史调用方使用的执行命名兼容入口。 */
    default ToolResultPayload executeTool(McpToolInfo toolInfo, Object args) {
        return callTool(toolInfo, args);
    }

    /** 带进度的历史命名兼容入口。 */
    default ToolResultPayload executeTool(McpToolInfo toolInfo, Object args, McpProgressListener progressListener) {
        return callTool(toolInfo, args, progressListener);
    }

    /** 恢复一个等待用户输入的 MCP 调用。 */
    default ToolResultPayload resumeTool(String mcpId,
                                         String toolName,
                                         Object args,
                                         String requestState,
                                         Map<String, Object> inputResponses,
                                         McpProgressListener progressListener) {
        return failure("Tool" + (toolName == null ? "Unknown" : toolName)
                + " Error. MCP InputRequired resume is not supported by this executor.");
    }

    /**
     * 使用完整隐藏快照恢复；生产实现必须校验参数、工具身份和 fingerprint 后才能调用。
     */
    default ToolResultPayload resumeTool(McpInput mcpInput,
                                         Map<String, Object> inputResponses,
                                         McpProgressListener progressListener) {
        if (mcpInput == null) {
            throw new IllegalStateException("MCP InputRequired resume context is missing");
        }
        return resumeTool(mcpInput.getMcpId(), mcpInput.getToolName(),
                mcpInput.getArgumentsJson(), mcpInput.getRequestState(),
                inputResponses, progressListener);
    }

    private static ToolResultPayload failure(String message) {
        return ToolResultPayload.failure(message, message, null, message);
    }
}
