package org.wwz.ai.domain.agent.runtime.tool.common.mcp;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolArgs;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpResourceTemplateInfo;
import org.wwz.ai.domain.agent.runtime.tool.mcp.port.McpToolExecutor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 列出 MCP resource URI 模板。
 */
@Slf4j
public class ListMcpResourceTemplatesTool implements BaseTool {

    /** 单个 MCP server 可能暴露上百条模板，全量回传会挤爆上下文窗口。 */
    private static final int MAX_RETURNED_TEMPLATES = 100;

    @Override
    public String getName() {
        return McpToolNames.LIST_MCP_RESOURCE_TEMPLATES;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.readOnly(ToolSideEffectScope.NETWORK, true, true);
    }

    @Override
    public String getDescription() {
        return "列出已连接 MCP 服务器上的 resource URI 模板。"
                + " 可选 server 过滤（mcpId 或 serverKey）。"
                + " 模板本身没有内容；请按 uriTemplate 填入参数生成具体 URI，"
                + "再使用 read_mcp_resource 读取对应资源。";
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> properties = new LinkedHashMap<>();
        Map<String, Object> server = new LinkedHashMap<>();
        server.put("type", "string");
        server.put("description", "可选：mcpId 或 serverKey，过滤单个 MCP 服务器");
        properties.put("server", server);

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", Collections.emptyList());
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        try {
            McpToolExecutor executor = resolveExecutor(context);
            if (executor == null) {
                return ToolResultPayload.failure("list_mcp_resource_templates 失败：McpToolExecutor 不可用",
                        "list_mcp_resource_templates 失败：McpToolExecutor 不可用", null, "no executor");
            }
            Map<String, Object> args = ToolArgs.map(input);
            String server = stringArg(args, "server");
            List<McpResourceTemplateInfo> templates = StringUtils.isBlank(server)
                    ? executor.listGlobalEnabledResourceTemplates()
                    : executor.listResourceTemplates(server);

            int returned = Math.min(templates.size(), MAX_RETURNED_TEMPLATES);
            List<Map<String, Object>> rows = new ArrayList<>(returned);
            for (int i = 0; i < returned; i++) {
                McpResourceTemplateInfo template = templates.get(i);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("uriTemplate", template.getUriTemplate());
                row.put("name", template.getName());
                row.put("title", template.getTitle());
                row.put("description", template.getDescription());
                row.put("mimeType", template.getMimeType());
                row.put("server", template.getServerKey());
                row.put("mcpId", template.getMcpId());
                rows.add(row);
            }
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("resourceTemplates", rows);
            fields.put("count", rows.size());
            if (templates.size() > returned) {
                fields.put("total", templates.size());
                fields.put("truncated", Boolean.TRUE);
            }
            return ToolResultPayload.okData(McpToolNames.LIST_MCP_RESOURCE_TEMPLATES, fields);
        } catch (Exception e) {
            log.warn("list_mcp_resource_templates failed", e);
            // MCP 连接异常的 message 常含内部地址 / 端口 / token，对外只给通用文案，细节留在日志。
            return ToolResultPayload.failureFrom("list_mcp_resource_templates 失败：MCP 资源模板列表读取异常", null);
        }
    }

    private McpToolExecutor resolveExecutor(AgentContext context) {
        if (context == null || context.getRuntimeDependencies() == null) {
            return null;
        }
        return context.getRuntimeDependencies().getOptionalMcpToolExecutor();
    }

    private static String stringArg(Map<String, Object> args, String key) {
        Object value = args.get(key);
        return value == null ? null : String.valueOf(value).trim();
    }

}
