package org.wwz.ai.domain.agent.runtime.tool.common.mcp;

import lombok.extern.slf4j.Slf4j;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;
import org.wwz.ai.domain.agent.runtime.tool.deferred.DeferredToolCall;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 延迟本地/MCP 工具的 invoke 入口。生产主路径由 pipeline 解包；此处仅防漏解包。
 */
@Slf4j
public class ToolCallTool implements BaseTool {

    @Override
    public String getName() {
        return McpToolNames.TOOL_CALL;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.mutating(ToolSideEffectScope.SESSION, false, false, null);
    }

    @Override
    public String getDescription() {
        return "Invoke a deferred local or MCP tool by name with the given arguments. "
                + "Argument shape matches the tool's schema (see tool_describe). "
                + "Do not call deferred tool names as direct function calls.";
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> name = new LinkedHashMap<>();
        name.put("type", "string");
        name.put("description", "Exact tool name to invoke.");
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("type", "object");
        arguments.put("description", "Arguments for the tool, matching its schema.");
        // 自由对象：形状由被调工具的 schema 决定；显式 additionalProperties=true，
        // 避免部分 provider 把空 properties 解释为「不接受任何字段」而丢弃实参。
        arguments.put("properties", new LinkedHashMap<String, Object>());
        arguments.put("required", List.of());
        arguments.put("additionalProperties", true);
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("name", name);
        properties.put("arguments", arguments);
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of("name", "arguments"));
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        try {
            ToolCollection collection = context == null ? null : context.getToolCollection();
            DeferredToolCall.Result result = DeferredToolCall.resolve(collection, input);
            if (!result.ok()) {
                return result.errorPayload();
            }
            return collection.executeResolved(result.name(), result.arguments(), context);
        } catch (Exception e) {
            log.warn("ToolCall failed", e);
            String msg = "tool_call 失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            return ToolResultPayload.failureFrom(msg, null);
        }
    }
}
