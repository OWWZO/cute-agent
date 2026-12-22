package org.wwz.ai.test.domain.tool;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;

import java.util.List;
import java.util.Map;

/**
 * 未知工具仍是失败结果，但要给模型保守、可执行的候选提示。
 */
public class ToolCollectionUnknownToolHintTest {

    @Test
    public void camelCaseNameIsNotGuessedAndReturnsSuggestion() {
        ToolCollection tools = new ToolCollection();
        tools.addTool(echoTool("bash"));

        ToolResultPayload payload = executeUnknown(tools, "Bash");

        Assert.assertEquals(List.of("bash"), detail(payload).get("candidates"));
    }

    @Test
    public void questionMarkSuffixExecutesRegisteredTool() {
        ToolCollection tools = new ToolCollection();
        tools.addTool(echoTool("workspace_read"));

        Assert.assertEquals("executed", tools.executeResolved("workspace_read?", Map.of(), context()));
    }

    @Test
    public void whitespaceAroundNameExecutesRegisteredTool() {
        ToolCollection tools = new ToolCollection();
        tools.addTool(echoTool("workspace_read"));

        Assert.assertEquals("executed", tools.executeResolved("  workspace_read  ", Map.of(), context()));
    }

    @Test
    public void canonicalToolAcceptsQuestionMarkWhitespaceAndLegacyAlias() {
        ToolCollection tools = new ToolCollection();
        tools.addTool(echoTool("agent"));

        Assert.assertEquals("executed", tools.executeResolved("agent", Map.of(), context()));
        Assert.assertEquals("executed", tools.executeResolved("agent?", Map.of(), context()));
        Assert.assertEquals("executed", tools.executeResolved(" agent ", Map.of(), context()));
        Assert.assertEquals("executed", tools.executeResolved("Agent", Map.of(), context()));
    }

    @Test
    public void exactNameWinsWhenOnlyCaseDiffers() {
        ToolCollection tools = new ToolCollection();
        tools.addTool(echoTool("Bash", "upper"));
        tools.addTool(echoTool("bash", "lower"));

        Assert.assertEquals("upper", tools.executeResolved("Bash", Map.of(), context()));
        Assert.assertEquals("lower", tools.executeResolved("bash", Map.of(), context()));
        Assert.assertTrue(executeUnknown(tools, "BASH") instanceof ToolResultPayload);
    }

    @Test
    public void explicitLegacyAliasExecutesButUnknownCamelCaseIsNotGuessed() {
        ToolCollection tools = new ToolCollection();
        tools.addTool(echoTool("skill_view"));
        tools.addTool(echoTool("web_search"));

        Assert.assertEquals("executed", tools.executeResolved("WebSearch", Map.of(), context()));
        ToolResultPayload payload = executeUnknown(tools, "SkillView");
        Assert.assertEquals(List.of("skill_view"), detail(payload).get("candidates"));
    }

    @Test
    public void ambiguousCamelCaseNameIsNotGuessed() {
        ToolCollection tools = new ToolCollection();
        tools.addTool(echoTool("foobar"));
        tools.addTool(echoTool("foo_bar"));

        ToolResultPayload payload = executeUnknown(tools, "FooBar");

        Assert.assertEquals(List.of("foo_bar", "foobar"), detail(payload).get("candidates"));
    }

    @Test
    public void unrelatedNameHasNoCandidates() {
        ToolCollection tools = new ToolCollection();
        tools.addTool(echoTool("bash"));

        ToolResultPayload payload = executeUnknown(tools, "multi_tool_use.parallel");

        Assert.assertNull(detail(payload).get("candidates"));
        Assert.assertFalse(payload.getErrorMsg().contains("Did you mean"));
    }

    private static ToolResultPayload executeUnknown(ToolCollection tools, String name) {
        Object result = tools.executeResolved(name, Map.of(), context());
        Assert.assertTrue(result instanceof ToolResultPayload);
        ToolResultPayload payload = (ToolResultPayload) result;
        Assert.assertTrue(Boolean.TRUE.equals(payload.getFailed()));
        return payload;
    }

    private static AgentContext context() {
        return AgentContext.builder().requestId("unknown-tool-hint").build();
    }

    private static Map<?, ?> detail(ToolResultPayload payload) {
        Assert.assertTrue(payload.getLlmData() instanceof Map<?, ?>);
        return (Map<?, ?>) payload.getLlmData();
    }

    private static BaseTool echoTool(String name) {
        return echoTool(name, "executed");
    }

    private static BaseTool echoTool(String name, String result) {
        return new BaseTool() {
            @Override
            public String getName() {
                return name;
            }

            @Override
            public String getDescription() {
                return name;
            }

            @Override
            public Map<String, Object> toParams() {
                return Map.of();
            }

            @Override
            public Object execute(Object input, AgentContext context) {
                return result;
            }
        };
    }
}
