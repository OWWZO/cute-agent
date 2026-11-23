package org.wwz.ai.application.catalog.mcp;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpCapability;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpCompletionResult;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpPromptInfo;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpPromptResult;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpRuntimeStatus;
import org.wwz.ai.domain.agent.runtime.tool.mcp.port.McpPromptCatalog;

import java.util.List;
import java.util.Map;

public class McpPromptApplicationServiceTest {

    @Test
    public void exposesPromptCompletionAndRuntimeOnlyWhenExplicitlyRequested() {
        McpPromptCatalog catalog = Mockito.mock(McpPromptCatalog.class);
        McpPromptInfo prompt = new McpPromptInfo(
                "filesystem", "filesystem", "summarize", "Summarize", "Summarize content", List.of());
        McpPromptResult detail = new McpPromptResult(
                "filesystem", "summarize", "Summarize content", "[{\"role\":\"user\"}]");
        McpCompletionResult completion = new McpCompletionResult(List.of("brief", "detailed"), 2, false);
        McpRuntimeStatus status = new McpRuntimeStatus(
                "filesystem", "ACTIVE", "2025-11-25",
                List.of(McpCapability.PROMPTS), List.of(), null, null, null);

        Mockito.when(catalog.listPrompts("filesystem")).thenReturn(List.of(prompt));
        Mockito.when(catalog.getPrompt("filesystem", "summarize", Map.of("style", "brief")))
                .thenReturn(detail);
        Mockito.when(catalog.complete("filesystem", "summarize", "style", "br"))
                .thenReturn(completion);
        Mockito.when(catalog.runtimeStatus("filesystem")).thenReturn(status);

        McpPromptApplicationService service = new McpPromptApplicationService();
        setField(service, "promptCatalog", catalog);

        Assert.assertEquals(List.of(prompt), service.listPrompts("filesystem").data());
        Assert.assertEquals(detail, service.getPrompt(
                "filesystem", "summarize", Map.of("style", "brief")).data());
        Assert.assertEquals(completion, service.complete(
                "filesystem", "summarize", "style", "br").data());
        Assert.assertEquals(status, service.runtimeStatus("filesystem").data());
    }

    @Test
    public void failsClosedWhenPromptCatalogIsNotWired() {
        McpPromptApplicationService service = new McpPromptApplicationService();

        Assert.assertNull(service.listPrompts("filesystem").data());
        Assert.assertNotNull(service.listPrompts("filesystem").info());
    }

    private static void setField(Object target, String name, Object value) {
        try {
            var field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
