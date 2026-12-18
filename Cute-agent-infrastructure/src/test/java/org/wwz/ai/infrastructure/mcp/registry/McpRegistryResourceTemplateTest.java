package org.wwz.ai.infrastructure.mcp.registry;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.model.valobj.AiClientToolMcpVO;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpResourceTemplateInfo;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpToolInfo;
import org.wwz.ai.infrastructure.adapter.repository.AgentRepository;
import org.wwz.ai.infrastructure.mcp.client.McpClientFactory;
import org.wwz.ai.infrastructure.mcp.client.McpClientRuntime;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

public class McpRegistryResourceTemplateTest {

    @Test
    public void preloadDiscoversAndCachesTemplatesAcrossPages() throws Exception {
        Harness harness = new Harness();
        harness.capabilities = resourcesCapabilities();
        Mockito.when(harness.syncClient.listResourceTemplates())
                .thenReturn(new McpSchema.ListResourceTemplatesResult(
                        List.of(template("file:///{path}", "Files")), "page-2"));
        Mockito.when(harness.syncClient.listResourceTemplates("page-2"))
                .thenReturn(new McpSchema.ListResourceTemplatesResult(
                        List.of(template("db:///{table}/rows", "Tables")), null));

        harness.registry.reload();

        List<McpResourceTemplateInfo> templates = harness.registry.listGlobalEnabledResourceTemplates();
        Assert.assertEquals(2, templates.size());
        Assert.assertEquals("file:///{path}", templates.get(0).getUriTemplate());
        Assert.assertEquals("target", templates.get(0).getServerKey());
        Assert.assertEquals("mcp-target", templates.get(0).getMcpId());
        Assert.assertEquals("db:///{table}/rows", templates.get(1).getUriTemplate());
        Assert.assertEquals(2, harness.registry.listResourceTemplates("target").size());
        Mockito.verify(harness.syncClient).listResourceTemplates();
        Mockito.verify(harness.syncClient).listResourceTemplates("page-2");
    }

    @Test
    public void skipsTemplatesWhenResourcesCapabilityIsMissing() throws Exception {
        Harness harness = new Harness();
        harness.capabilities = McpSchema.ServerCapabilities.builder().tools(false).build();

        harness.registry.reload();

        Assert.assertTrue(harness.registry.listGlobalEnabledResourceTemplates().isEmpty());
        Assert.assertEquals("ACTIVE", harness.registry.runtimeStatus("target").state());
        Mockito.verify(harness.syncClient, Mockito.never()).listResourceTemplates();
        Mockito.verify(harness.syncClient, Mockito.never()).listResourceTemplates(Mockito.anyString());
    }

    @Test
    public void templateFailureDegradesToEmptyWithoutBreakingTools() throws Exception {
        Harness harness = new Harness();
        harness.capabilities = resourcesCapabilities();
        Mockito.when(harness.syncClient.listTools())
                .thenReturn(new McpSchema.ListToolsResult(List.of(
                        McpSchema.Tool.builder()
                                .name("ping")
                                .description("Ping")
                                .inputSchema(Map.of("type", "object"))
                                .build()), null));
        Mockito.when(harness.syncClient.listResourceTemplates())
                .thenThrow(new IllegalStateException("Method not found"));

        harness.registry.reload();

        List<McpToolInfo> tools = harness.registry.listGlobalEnabledTools();
        Assert.assertEquals(1, tools.size());
        Assert.assertEquals("mcp__target__ping", tools.get(0).getName());
        Assert.assertTrue(harness.registry.listGlobalEnabledResourceTemplates().isEmpty());
        Assert.assertEquals("ACTIVE", harness.registry.runtimeStatus("target").state());
    }

    @Test
    public void repeatedCursorStopsPaginationAndDeduplicatesTemplates() throws Exception {
        Harness harness = new Harness();
        harness.capabilities = resourcesCapabilities();
        McpSchema.ResourceTemplate repeated = template("file:///{path}", "Files");
        Mockito.when(harness.syncClient.listResourceTemplates())
                .thenReturn(new McpSchema.ListResourceTemplatesResult(List.of(repeated), "same-cursor"));
        Mockito.when(harness.syncClient.listResourceTemplates("same-cursor"))
                .thenReturn(new McpSchema.ListResourceTemplatesResult(List.of(repeated), "same-cursor"));

        harness.registry.reload();

        List<McpResourceTemplateInfo> templates = harness.registry.listGlobalEnabledResourceTemplates();
        Assert.assertEquals(1, templates.size());
        Mockito.verify(harness.syncClient, Mockito.times(1)).listResourceTemplates();
        Mockito.verify(harness.syncClient, Mockito.times(1)).listResourceTemplates("same-cursor");
    }

    @Test
    public void refreshReplacesTemplateCacheAndDisableRemovesIt() throws Exception {
        Harness harness = new Harness();
        harness.capabilities = resourcesCapabilities();
        Mockito.when(harness.syncClient.listResourceTemplates())
                .thenReturn(new McpSchema.ListResourceTemplatesResult(
                        List.of(template("file:///{path}", "Old")), null));

        harness.registry.reload();
        Assert.assertEquals("file:///{path}",
                harness.registry.listGlobalEnabledResourceTemplates().get(0).getUriTemplate());

        Mockito.reset(harness.syncClient);
        Mockito.when(harness.syncClient.getServerCapabilities()).thenReturn(resourcesCapabilities());
        Mockito.when(harness.syncClient.listTools())
                .thenReturn(new McpSchema.ListToolsResult(List.of(), null));
        Mockito.when(harness.syncClient.listResources())
                .thenReturn(new McpSchema.ListResourcesResult(List.of(), null));
        Mockito.when(harness.syncClient.listResourceTemplates())
                .thenReturn(new McpSchema.ListResourceTemplatesResult(
                        List.of(template("docs://{id}", "New")), null));

        harness.registry.refreshService("mcp-target");
        List<McpResourceTemplateInfo> refreshed = harness.registry.listGlobalEnabledResourceTemplates();
        Assert.assertEquals(1, refreshed.size());
        Assert.assertEquals("docs://{id}", refreshed.get(0).getUriTemplate());

        Mockito.when(harness.repository.queryEnabledAiClientToolMcpVOList()).thenReturn(List.of());
        harness.registry.reload();

        Assert.assertTrue(harness.registry.listGlobalEnabledResourceTemplates().isEmpty());
        Assert.assertFalse(templateCache(harness.registry).containsKey("mcp-target"));
    }

    private static McpSchema.ServerCapabilities resourcesCapabilities() {
        return McpSchema.ServerCapabilities.builder()
                .tools(false)
                .resources(false, false)
                .build();
    }

    private static McpSchema.ResourceTemplate template(String uriTemplate, String name) {
        return McpSchema.ResourceTemplate.builder()
                .uriTemplate(uriTemplate)
                .name(name)
                .title(name + " title")
                .description(name + " description")
                .mimeType("text/plain")
                .build();
    }

    private static final class Harness {
        private final McpRegistry registry = new McpRegistry();
        private final AgentRepository repository = Mockito.mock(AgentRepository.class);
        private final McpClientFactory factory = Mockito.mock(McpClientFactory.class);
        private final McpSyncClient syncClient = Mockito.mock(McpSyncClient.class);
        private McpSchema.ServerCapabilities capabilities = resourcesCapabilities();

        private Harness() throws Exception {
            AiClientToolMcpVO target = AiClientToolMcpVO.builder()
                    .mcpId("mcp-target")
                    .mcpName("target")
                    .transportType("sse")
                    .clientScope("SHARED")
                    .cooldownSeconds(60)
                    .build();
            Mockito.when(repository.queryEnabledAiClientToolMcpVOList()).thenReturn(List.of(target));
            Mockito.when(factory.createRuntime(Mockito.any()))
                    .thenAnswer(invocation -> McpClientRuntime.builder()
                            .descriptor(invocation.getArgument(0))
                            .syncClient(syncClient)
                            .build());
            Mockito.when(syncClient.getServerCapabilities()).thenAnswer(invocation -> capabilities);
            Mockito.when(syncClient.listTools())
                    .thenReturn(new McpSchema.ListToolsResult(List.of(), null));
            Mockito.when(syncClient.listResources())
                    .thenReturn(new McpSchema.ListResourcesResult(List.of(), null));
            Mockito.when(syncClient.listResourceTemplates())
                    .thenReturn(new McpSchema.ListResourceTemplatesResult(List.of(), null));
            setField(registry, "repository", repository);
            setField(registry, "runtimeFactory", factory);
            setField(registry, "cooldownManager", new McpCooldownManager());
        }
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, List<McpResourceTemplateInfo>> templateCache(McpRegistry registry) throws Exception {
        Field field = McpRegistry.class.getDeclaredField("resourceTemplateCache");
        field.setAccessible(true);
        return (Map<String, List<McpResourceTemplateInfo>>) field.get(registry);
    }
}
