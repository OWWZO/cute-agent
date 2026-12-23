package org.wwz.ai.test.spring.ai;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.llm.LlmToolCallbackProvider;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.mcp.ToolCallTool;
import org.wwz.ai.domain.agent.runtime.tool.common.mcp.ToolDescribeTool;
import org.wwz.ai.domain.agent.runtime.tool.common.mcp.ToolSearchTool;
import org.wwz.ai.domain.agent.runtime.tool.deferred.DeferredToolCatalog;
import org.wwz.ai.domain.agent.runtime.tool.deferred.DeferredToolEntry;
import org.wwz.ai.domain.agent.runtime.tool.deferred.DeferredToolCall;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class DeferredLocalToolCallTest {

    @Test
    public void localDeferredToolUsesSearchDescribeAndCall() {
        LocalTool local = new LocalTool();
        ToolCollection collection = new ToolCollection();
        collection.setDeferredToolCatalog(new DeferredToolCatalog(List.of(localEntry(local))));
        AgentContext context = AgentContext.builder().toolCollection(collection).build();
        collection.setAgentContext(context);

        ToolSearchTool search = new ToolSearchTool();
        Map<?, ?> searchData = (Map<?, ?>) ((ToolResultPayload) search.execute(
                Map.of("query", "generate document"), context)).getLlmData();
        Map<?, ?> row = (Map<?, ?>) ((List<?>) searchData.get("matches")).get(0);
        Assert.assertEquals("local_document_tool", row.get("name"));
        Assert.assertEquals("local", row.get("source"));
        Assert.assertEquals("cute", row.get("source_name"));
        Assert.assertFalse(row.containsKey("parameters"));

        ToolDescribeTool describe = new ToolDescribeTool();
        Map<?, ?> described = (Map<?, ?>) ((ToolResultPayload) describe.execute(
                Map.of("name", "local_document_tool"), context)).getLlmData();
        Assert.assertTrue(((Map<?, ?>) described.get("parameters")).containsKey("required"));

        Assert.assertTrue(String.valueOf(collection.execute(
                "local_document_tool", Map.of("title", "x"), null)).contains("tool_call"));

        Map<String, Object> call = new LinkedHashMap<>();
        call.put("name", "local_document_tool");
        call.put("arguments", Map.of("title", "x"));
        DeferredToolCall.Result resolved = DeferredToolCall.resolve(collection, call);
        Assert.assertTrue(resolved.ok());
        Assert.assertEquals("generated:x", collection.executeResolved(resolved.name(), resolved.arguments(), null));
        Assert.assertEquals(1, local.invocations);

        ToolCallTool bridge = new ToolCallTool();
        Assert.assertEquals("generated:x", bridge.execute(call, context));
        Assert.assertEquals(2, local.invocations);
        Assert.assertFalse(LlmToolCallbackProvider.buildToolSignature(collection)
                .contains("local_document_tool"));
    }

    @Test
    public void requiredArgumentsAreCheckedBeforeLocalExecution() {
        LocalTool local = new LocalTool();
        ToolCollection collection = new ToolCollection();
        collection.setDeferredToolCatalog(new DeferredToolCatalog(List.of(localEntry(local))));

        DeferredToolCall.Result result = DeferredToolCall.resolve(collection, Map.of(
                "name", "local_document_tool",
                "arguments", Map.of()));
        Assert.assertFalse(result.ok());
        Assert.assertEquals(0, local.invocations);
    }

    @Test
    public void directToolIsForwardedUnderItsRealName() {
        LocalTool direct = new LocalTool();
        ToolCollection collection = new ToolCollection();
        collection.addTool(direct);

        DeferredToolCall.Result result = DeferredToolCall.resolve(collection, Map.of(
                "name", "local_document_tool",
                "arguments", Map.of("title", "y")));

        Assert.assertTrue(result.ok());
        Assert.assertEquals("local_document_tool", result.name());
        Assert.assertEquals("generated:y", collection.executeResolved(result.name(), result.arguments(), null));
        Assert.assertEquals(1, direct.invocations);
    }

    @Test
    public void bridgeToolsAndUnknownToolsStayRejected() {
        ToolCollection collection = new ToolCollection();

        Assert.assertFalse(DeferredToolCall.resolve(collection, Map.of("name", "ToolDescribe")).ok());
        Assert.assertFalse(DeferredToolCall.resolve(collection, Map.of("name", "not_a_tool")).ok());
    }

    private static DeferredToolEntry localEntry(LocalTool local) {
        return DeferredToolEntry.local(local, "cute", local.toParams(), "");
    }

    private static final class LocalTool implements BaseTool {
        private int invocations;

        @Override
        public String getName() {
            return "local_document_tool";
        }

        @Override
        public String getDescription() {
            return "generate document";
        }

        @Override
        public Map<String, Object> toParams() {
            return Map.of(
                    "type", "object",
                    "properties", Map.of("title", Map.of("type", "string")),
                    "required", List.of("title"));
        }

        @Override
        public Object execute(Object input, AgentContext context) {
            invocations++;
            return "generated:" + ((Map<?, ?>) input).get("title");
        }
    }
}
