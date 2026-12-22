package org.wwz.ai.domain.agent.runtime.tool.common.mcp;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpResourceInfo;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpResourceTemplateInfo;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpToolInfo;
import org.wwz.ai.domain.agent.runtime.tool.mcp.port.McpToolExecutor;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class ListMcpResourceTemplatesToolTest {

    @Test
    public void listsGlobalTemplatesAndMapsModelFields() {
        StubExecutor executor = new StubExecutor();
        executor.templates = List.of(template("docs", "file:///{path}", "文档模板", "读取指定路径文档"));
        ListMcpResourceTemplatesTool tool = new ListMcpResourceTemplatesTool();

        ToolResultPayload payload = (ToolResultPayload) tool.execute(Map.of(), context(executor));

        Assert.assertEquals(Boolean.FALSE, payload.getFailed());
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals("list_mcp_resource_templates", data.get("tool"));
        Assert.assertEquals(1, data.get("count"));
        List<?> rows = (List<?>) data.get("resourceTemplates");
        Map<?, ?> row = (Map<?, ?>) rows.get(0);
        Assert.assertEquals("file:///{path}", row.get("uriTemplate"));
        Assert.assertEquals("docs-template", row.get("name"));
        Assert.assertEquals("文档模板", row.get("title"));
        Assert.assertEquals("读取指定路径文档", row.get("description"));
        Assert.assertEquals("text/markdown", row.get("mimeType"));
        Assert.assertEquals("docs", row.get("server"));
        Assert.assertEquals("mcp-docs", row.get("mcpId"));
        Assert.assertNull(executor.lastServer);
    }

    @Test
    public void filtersByServerAndTruncatesLargeLists() {
        StubExecutor executor = new StubExecutor();
        List<McpResourceTemplateInfo> many = new ArrayList<>();
        for (int i = 0; i < 105; i++) {
            many.add(template("docs", "docs://{id}", "模板" + i, null));
        }
        executor.templates = many;
        ListMcpResourceTemplatesTool tool = new ListMcpResourceTemplatesTool();

        ToolResultPayload payload = (ToolResultPayload) tool.execute(
                Map.of("server", "mcp-docs"), context(executor));

        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals("mcp-docs", executor.lastServer);
        Assert.assertEquals(100, data.get("count"));
        Assert.assertEquals(105, data.get("total"));
        Assert.assertEquals(Boolean.TRUE, data.get("truncated"));
        Assert.assertEquals(100, ((List<?>) data.get("resourceTemplates")).size());
    }

    @Test
    public void returnsEmptyListWhenNoTemplatesAreAvailable() {
        StubExecutor executor = new StubExecutor();
        ListMcpResourceTemplatesTool tool = new ListMcpResourceTemplatesTool();

        ToolResultPayload payload = (ToolResultPayload) tool.execute(Map.of(), context(executor));

        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals(0, data.get("count"));
        Assert.assertTrue(((List<?>) data.get("resourceTemplates")).isEmpty());
        Assert.assertFalse(data.containsKey("truncated"));
    }

    @Test
    public void failsCleanlyWhenExecutorIsMissingOrThrows() {
        ListMcpResourceTemplatesTool tool = new ListMcpResourceTemplatesTool();

        ToolResultPayload missing = (ToolResultPayload) tool.execute(Map.of(), AgentContext.builder().build());
        Assert.assertEquals(Boolean.TRUE, missing.getFailed());
        Assert.assertTrue(missing.getErrorMsg().contains("no executor"));

        StubExecutor throwing = new StubExecutor();
        throwing.failure = new IllegalStateException("http://internal-host:8080 token=secret");
        ToolResultPayload failed = (ToolResultPayload) tool.execute(Map.of(), context(throwing));
        Assert.assertEquals(Boolean.TRUE, failed.getFailed());
        Assert.assertFalse(failed.getErrorMsg().contains("internal-host"));
        Assert.assertFalse(failed.getErrorMsg().contains("secret"));
    }

    @Test
    public void declaresReadOnlyNetworkContractAndOptionalServerSchema() {
        ListMcpResourceTemplatesTool tool = new ListMcpResourceTemplatesTool();
        ToolContract contract = tool.contract(null);
        Map<String, Object> params = tool.toParams();

        Assert.assertEquals("list_mcp_resource_templates", tool.getName());
        Assert.assertTrue(contract.readOnly());
        Assert.assertEquals(ToolSideEffectScope.NETWORK, contract.sideEffectScope());
        Assert.assertEquals("object", params.get("type"));
        Assert.assertTrue(((List<?>) params.get("required")).isEmpty());
        Map<?, ?> properties = (Map<?, ?>) params.get("properties");
        Assert.assertTrue(properties.containsKey("server"));
    }

    private static AgentContext context(McpToolExecutor executor) {
        return AgentContext.builder()
                .runtimeDependencies(CuteRuntimeDependencies.builder()
                        .mcpToolExecutor(executor)
                        .build())
                .build();
    }

    private static McpResourceTemplateInfo template(String server, String uriTemplate,
                                                    String title, String description) {
        return McpResourceTemplateInfo.builder()
                .mcpId("mcp-" + server)
                .serverKey(server)
                .uriTemplate(uriTemplate)
                .name(server + "-template")
                .title(title)
                .description(description)
                .mimeType("text/markdown")
                .build();
    }

    private static final class StubExecutor implements McpToolExecutor {
        private List<McpResourceTemplateInfo> templates = List.of();
        private String lastServer;
        private RuntimeException failure;

        @Override
        public List<McpToolInfo> listGlobalEnabledTools() {
            return List.of();
        }

        @Override
        public List<McpToolInfo> listToolsByMcpIds(List<String> mcpIds) {
            return List.of();
        }

        @Override
        public List<McpResourceInfo> listGlobalEnabledResources() {
            return List.of();
        }

        @Override
        public List<McpResourceInfo> listResourcesByMcpIds(List<String> mcpIds) {
            return List.of();
        }

        @Override
        public List<McpResourceInfo> listResources(String serverOrMcpId) {
            return List.of();
        }

        @Override
        public List<McpResourceTemplateInfo> listGlobalEnabledResourceTemplates() {
            if (failure != null) {
                throw failure;
            }
            lastServer = null;
            return templates;
        }

        @Override
        public List<McpResourceTemplateInfo> listResourceTemplates(String serverOrMcpId) {
            if (failure != null) {
                throw failure;
            }
            lastServer = serverOrMcpId;
            return templates;
        }

        @Override
        public boolean hasAnyResources() {
            return false;
        }

        @Override
        public String readResource(String serverOrMcpId, String uri) {
            return "";
        }

        @Override
        public ToolResultPayload callTool(String mcpId, String toolName, Object args) {
            return ToolResultPayload.text("");
        }

        @Override
        public void reload() {
        }
    }
}
