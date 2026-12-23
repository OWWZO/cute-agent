package org.wwz.ai.test.spring.ai;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.agent.BaseAgent;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpToolInfo;
import org.wwz.ai.domain.agent.runtime.llm.LlmToolCallbackProvider;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentDefinition;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentToolFilter;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.mcp.McpToolNames;
import org.wwz.ai.domain.agent.runtime.tool.common.mcp.ToolCallTool;
import org.wwz.ai.domain.agent.runtime.tool.common.mcp.ToolDescribeTool;
import org.wwz.ai.domain.agent.runtime.tool.common.mcp.ToolSearchTool;
import org.wwz.ai.domain.agent.runtime.tool.deferred.DeferredToolCatalog;
import org.wwz.ai.domain.agent.runtime.tool.deferred.DeferredToolEntry;
import org.wwz.ai.domain.agent.runtime.tool.deferred.DeferredToolCall;
import org.wwz.ai.domain.agent.runtime.tool.mcp.port.McpToolExecutor;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ToolSearch / ToolDescribe / ToolCall 三件套契约。
 */
public class ToolSearchBridgeTest {

    @Test
    public void searchDoesNotChangeToolSignatureOrAttachMcp() {
        Fixture fx = fixture();
        String before = LlmToolCallbackProvider.buildToolSignature(fx.collection);
        Map<String, Object> data = executeSearch(fx, "select:mcp__demo__remote_tool");
        Assert.assertEquals(before, LlmToolCallbackProvider.buildToolSignature(fx.collection));
        Assert.assertFalse(fx.collection.getMcpToolMap().containsKey("mcp__demo__remote_tool"));
        List<?> matches = (List<?>) data.get("matches");
        Assert.assertEquals(1, matches.size());
        Map<?, ?> row = (Map<?, ?>) matches.get(0);
        Assert.assertEquals("mcp__demo__remote_tool", row.get("name"));
        Assert.assertEquals("mcp", row.get("source"));
        Assert.assertFalse(row.containsKey("parameters"));
        Assert.assertFalse(data.containsKey("available_sources"));
    }

    @Test
    public void describeReturnsParameters() {
        Fixture fx = fixture();
        ToolDescribeTool describe = new ToolDescribeTool();
        Object result = describe.execute(Map.of("name", "mcp__demo__remote_tool"), fx.context);
        Map<String, Object> data = llmData(result);
        Assert.assertEquals("mcp__demo__remote_tool", data.get("name"));
        Assert.assertTrue(data.get("parameters") instanceof Map);
        Map<?, ?> parameters = (Map<?, ?>) data.get("parameters");
        Assert.assertTrue(parameters.containsKey("properties") || parameters.containsKey("type"));
    }

    @Test
    public void toolCallResolveDispatchesToExecutor() {
        Fixture fx = fixture();
        Mockito.when(fx.executor.callTool(
                        Mockito.any(McpToolInfo.class),
                        Mockito.any(),
                        Mockito.nullable(String.class),
                        Mockito.nullable(String.class),
                        Mockito.any(),
                        Mockito.any()))
                .thenReturn(ToolResultPayload.text("ok-remote"));
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("name", "mcp__demo__remote_tool");
        args.put("arguments", Map.of("q", "hello"));
        DeferredToolCall.Result resolved = DeferredToolCall.resolve(fx.collection, args);
        Assert.assertTrue(resolved.ok());
        Object output = fx.collection.executeResolved(resolved.name(), resolved.arguments(), null);
        Assert.assertEquals("ok-remote", ((ToolResultPayload) output).getModelContent().text());
        Mockito.verify(fx.executor).callTool(
                Mockito.<McpToolInfo>argThat(info -> info != null
                        && "remote_tool".equals(info.getOriginalName())),
                Mockito.eq(Map.of("q", "hello")),
                Mockito.nullable(String.class),
                Mockito.nullable(String.class),
                Mockito.any(),
                Mockito.eq(fx.context));
    }

    @Test
    public void missingRequiredDoesNotDispatch() {
        Fixture fx = fixture();
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("name", "mcp__demo__remote_tool");
        args.put("arguments", Map.of());
        DeferredToolCall.Result resolved = DeferredToolCall.resolve(fx.collection, args);
        Assert.assertFalse(resolved.ok());
        String text = String.valueOf(resolved.errorPayload());
        Assert.assertTrue(text.contains("parameters") || String.valueOf(
                ((ToolResultPayload) resolved.errorPayload()).getLlmData()).contains("parameters"));
        Mockito.verifyNoInteractions(fx.executor);
    }

    @Test
    public void directDeferredExecuteFails() {
        Fixture fx = fixture();
        Object result = fx.collection.execute("mcp__demo__remote_tool", Map.of("q", "x"), fx.context);
        Assert.assertTrue(String.valueOf(result).contains(McpToolNames.TOOL_CALL));
        Mockito.verifyNoInteractions(fx.executor);
    }

    @Test
    public void toolSearchDescriptionIsStableAndContainsListing() {
        Fixture fx = fixture();
        ToolSearchTool search = new ToolSearchTool();
        String first = search.getDescription(fx.context);
        String second = search.getDescription(fx.context);
        Assert.assertEquals(first, second);
        Assert.assertTrue(first.contains("mcp__demo__remote_tool"));
        Assert.assertTrue(first.contains("tool_describe"));
        Assert.assertTrue(first.contains("tool_call"));
        Assert.assertFalse(first.contains("<available-deferred-tools>"));
    }

    @Test
    public void systemPromptDoesNotContainDeferredListing() {
        Fixture fx = fixture();
        ProbeAgent agent = new ProbeAgent();
        agent.setContext(fx.context);
        agent.setAvailableTools(fx.collection);
        agent.setName("probe");
        String system = agent.exposeSystem("You are a helper.");
        Assert.assertFalse(system.contains("<available-deferred-tools>"));
    }

    @Test
    public void allowAllChildKeepsFilteredCatalogAndTrio() {
        Fixture fx = fixture();
        fx.collection.addTool(searchTool(fx.context));
        fx.collection.addTool(describeTool(fx.context));
        fx.collection.addTool(callTool(fx.context));
        ToolCollection child = SubAgentToolFilter.filter(fx.collection, SubAgentDefinition.builder()
                .agentType("general-purpose")
                .allowedTools(Set.of("*"))
                .build());
        Assert.assertTrue(child.getToolMap().containsKey(McpToolNames.TOOL_SEARCH));
        Assert.assertTrue(child.getToolMap().containsKey(McpToolNames.TOOL_DESCRIBE));
        Assert.assertTrue(child.getToolMap().containsKey(McpToolNames.TOOL_CALL));
         Assert.assertEquals(1, child.getDeferredToolCatalog().size());
        Assert.assertFalse(child.getMcpToolMap().containsKey("mcp__demo__remote_tool"));
    }

    @Test
    public void explicitChildWithoutToolCallCannotReachDeferred() {
        Fixture fx = fixture();
        fx.collection.addTool(searchTool(fx.context));
        fx.collection.addTool(describeTool(fx.context));
        fx.collection.addTool(callTool(fx.context));
        ToolCollection child = SubAgentToolFilter.filter(fx.collection, SubAgentDefinition.builder()
                .agentType("reader")
                .allowedTools(Set.of("workspace_read"))
                .build());
         Assert.assertTrue(child.getDeferredToolCatalog() == null || child.getDeferredToolCatalog().size() == 0);
        Assert.assertFalse(child.getToolMap().containsKey(McpToolNames.TOOL_CALL));
    }


    @Test
    public void shellSynonymsPointToAlreadyLoadedExecCommand() {
        Fixture fx = fixture();
        addEagerShellTools(fx);
        for (String query : List.of("shell", "bash", "terminal", "run a shell command")) {
            Map<String, Object> data = executeSearch(fx, query);
            Assert.assertEquals(query, List.of(), data.get("matches"));
            List<?> alreadyLoaded = (List<?>) data.get("already_loaded_matches");
            Assert.assertNotNull(query, alreadyLoaded);
            Assert.assertFalse(query, alreadyLoaded.isEmpty());
            Map<?, ?> row = (Map<?, ?>) alreadyLoaded.get(0);
            Assert.assertEquals(query, "exec_command", row.get("name"));
            Assert.assertEquals(query, "eager_local", row.get("source"));
            String hint = String.valueOf(data.get("hint"));
            Assert.assertTrue(query, hint.contains("already loaded"));
            Assert.assertTrue(query, hint.contains("Call it directly"));
            Assert.assertFalse(query, data.containsKey("available_sources"));
        }
    }

    @Test
    public void pythonSynonymPointsToAlreadyLoadedCodeExecution() {
        Fixture fx = fixture();
        addEagerShellTools(fx);
        Map<String, Object> data = executeSearch(fx, "python");
        Assert.assertEquals(List.of(), data.get("matches"));
        List<?> alreadyLoaded = (List<?>) data.get("already_loaded_matches");
        Assert.assertNotNull(alreadyLoaded);
        Assert.assertEquals("code_execution", ((Map<?, ?>) alreadyLoaded.get(0)).get("name"));
        Assert.assertTrue(String.valueOf(data.get("hint")).contains("code_execution"));
    }

    @Test
    public void selectEagerNamePointsToAlreadyLoaded() {
        Fixture fx = fixture();
        addEagerShellTools(fx);
        Map<String, Object> data = executeSearch(fx, "select:exec_command");
        Assert.assertEquals(List.of(), data.get("matches"));
        List<?> alreadyLoaded = (List<?>) data.get("already_loaded_matches");
        Assert.assertNotNull(alreadyLoaded);
        Assert.assertEquals(1, alreadyLoaded.size());
        Assert.assertEquals("exec_command", ((Map<?, ?>) alreadyLoaded.get(0)).get("name"));
    }

    @Test
    public void deferredMatchDoesNotAddAlreadyLoaded() {
        Fixture fx = fixture();
        addEagerShellTools(fx);
        Map<String, Object> data = executeSearch(fx, "select:mcp__demo__remote_tool");
        Assert.assertEquals(1, ((List<?>) data.get("matches")).size());
        Assert.assertFalse(data.containsKey("already_loaded_matches"));
    }

    @Test
    public void unknownQueryHintExplainsEagerToolsAreNotInCatalog() {
        Fixture fx = fixture();
        addEagerShellTools(fx);
        Map<String, Object> data = executeSearch(fx, "zzzzqqqq");
        Assert.assertEquals(List.of(), data.get("matches"));
        Assert.assertFalse(data.containsKey("already_loaded_matches"));
        String hint = String.valueOf(data.get("hint"));
        Assert.assertTrue(hint.contains("exec_command"));
        Assert.assertTrue(hint.contains("not in this catalog"));
    }

    @Test
    public void emptyCatalogStillPointsToAlreadyLoadedEagerTool() {
        Fixture fx = fixture();
        fx.collection.setDeferredToolCatalog(DeferredToolCatalog.empty());
        addEagerShellTools(fx);
        Map<String, Object> data = executeSearch(fx, "shell");
        Assert.assertEquals(0, data.get("total_available"));
        List<?> alreadyLoaded = (List<?>) data.get("already_loaded_matches");
        Assert.assertNotNull(alreadyLoaded);
        Assert.assertEquals("exec_command", ((Map<?, ?>) alreadyLoaded.get(0)).get("name"));
    }

    @Test
    public void descriptionExplainsEagerToolsAreNotSearchableHere() {
        Fixture fx = fixture();
        String description = new ToolSearchTool().getDescription(fx.context);
        Assert.assertTrue(description.contains("exec_command"));
        Assert.assertTrue(description.contains("code_execution"));
        Assert.assertTrue(description.contains("NOT in this deferred catalog"));
        Assert.assertTrue(description.contains("called directly by name"));
    }

    private static void addEagerShellTools(Fixture fx) {
        fx.collection.addTool(eagerTool("exec_command", "在远端沙箱启动 shell 会话"));
        fx.collection.addTool(eagerTool("code_execution", "直接在受控 Python 沙箱执行源码"));
    }

    private static BaseTool eagerTool(String name, String description) {
        return new BaseTool() {
            @Override
            public String getName() {
                return name;
            }

            @Override
            public String getDescription() {
                return description;
            }

            @Override
            public Map<String, Object> toParams() {
                return Map.of("type", "object", "properties", Map.of());
            }

            @Override
            public Object execute(Object input, AgentContext context) {
                return "ok";
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> executeSearch(Fixture fx, String query) {
        ToolSearchTool search = new ToolSearchTool();
        Object result = search.execute(Map.of("query", query), fx.context);
        return llmData(result);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> llmData(Object result) {
        Assert.assertTrue(result instanceof ToolResultPayload);
        Object data = ((ToolResultPayload) result).getLlmData();
        Assert.assertTrue(data instanceof Map);
        return (Map<String, Object>) data;
    }

    private static ToolSearchTool searchTool(AgentContext context) {
        return new ToolSearchTool();
    }

    private static ToolDescribeTool describeTool(AgentContext context) {
        return new ToolDescribeTool();
    }

    private static ToolCallTool callTool(AgentContext context) {
        return new ToolCallTool();
    }

    private static Fixture fixture() {
        McpToolInfo tool = McpToolInfo.builder()
                .name("mcp__demo__remote_tool")
                .originalName("remote_tool")
                .desc("远程工具")
                .parameters("{\"type\":\"object\",\"properties\":{\"q\":{\"type\":\"string\"}},\"required\":[\"q\"]}")
                .serverKey("demo")
                .mcpId("mcp-1")
                .build();
         DeferredToolCatalog catalog = new DeferredToolCatalog(List.of(DeferredToolEntry.mcp(
                 tool,
                 "demo",
                 Map.of("type", "object", "properties", Map.of("q", Map.of("type", "string")),
                         "required", List.of("q")),
                 "")));
        McpToolExecutor executor = Mockito.mock(McpToolExecutor.class);
        ToolCollection collection = new ToolCollection();
         collection.setDeferredToolCatalog(catalog);
        collection.setMcpToolExecutor(executor);
        AgentContext context = AgentContext.builder()
                .requestId("r1")
                .sessionId("s1")
                .toolCollection(collection)
                .build();
        collection.setAgentContext(context);
        return new Fixture(collection, context, executor);
    }

    private record Fixture(ToolCollection collection, AgentContext context, McpToolExecutor executor) {
    }

    private static final class ProbeAgent extends BaseAgent {
        @Override
        public String step() {
            return "ok";
        }

        String exposeSystem(String template) {
            return buildStableSystemPrompt(template);
        }
    }
}
