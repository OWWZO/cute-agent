package org.wwz.ai.trigger.http.admin;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.catalog.mcp.McpPromptApplicationService;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpCompletionResult;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpPromptResult;
import org.wwz.ai.domain.agent.runtime.tool.mcp.port.McpPromptCatalog;

import java.util.List;
import java.util.Map;

/**
 * 管理接口的缺失参数必须报错，不能变成字面量 "null" 传给 MCP 服务。
 */
public class McpPromptAdminControllerTest {

    @Test
    public void missingPromptNameIsRejected() {
        RecordingCatalog catalog = new RecordingCatalog();
        McpPromptAdminController controller = controller(catalog);

        Response<McpPromptResult> response = controller.getPrompt("target", Map.of());

        Assert.assertEquals("0002", response.getCode());
        Assert.assertEquals(0, catalog.getPromptCalls);
    }

    @Test
    public void missingCompletionFieldsAreRejected() {
        RecordingCatalog catalog = new RecordingCatalog();
        McpPromptAdminController controller = controller(catalog);

        Response<McpCompletionResult> response = controller.complete(
                "target", Map.of("promptName", "greet"));

        Assert.assertEquals("0002", response.getCode());
        Assert.assertEquals(0, catalog.completeCalls);
    }

    @Test
    public void presentFieldsReachTheCatalogUnchanged() {
        RecordingCatalog catalog = new RecordingCatalog();
        McpPromptAdminController controller = controller(catalog);

        controller.getPrompt("target", Map.of("name", "greet", "arguments", Map.of("who", "wwz")));
        controller.complete("target", Map.of(
                "promptName", "greet", "argumentName", "who", "value", "w"));

        Assert.assertEquals("greet", catalog.promptName);
        Assert.assertEquals(Map.of("who", "wwz"), catalog.arguments);
        Assert.assertEquals("who", catalog.argumentName);
        Assert.assertEquals("w", catalog.value);
    }

    private static McpPromptAdminController controller(RecordingCatalog catalog) {
        McpPromptApplicationService service = new McpPromptApplicationService();
        try {
            var field = McpPromptApplicationService.class.getDeclaredField("promptCatalog");
            field.setAccessible(true);
            field.set(service, catalog);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
        return new McpPromptAdminController(service);
    }

    private static final class RecordingCatalog implements McpPromptCatalog {
        private int getPromptCalls;
        private int completeCalls;
        private String promptName;
        private Map<String, Object> arguments;
        private String argumentName;
        private String value;

        @Override public List<org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpPromptInfo> listPrompts(String mcpId) {
            return List.of();
        }

        @Override public McpPromptResult getPrompt(String mcpId, String name, Map<String, Object> args) {
            getPromptCalls++;
            promptName = name;
            arguments = args;
            return null;
        }

        @Override public McpCompletionResult complete(String mcpId, String promptName,
                                                      String argumentName, String value) {
            completeCalls++;
            this.argumentName = argumentName;
            this.value = value;
            return null;
        }

        @Override public org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpRuntimeStatus runtimeStatus(String mcpId) {
            return null;
        }
    }
}
