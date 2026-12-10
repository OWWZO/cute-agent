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
    public void camelCaseNameSuggestsRegisteredLowerCaseTool() {
        ToolCollection tools = new ToolCollection();
        tools.addTool(echoTool("bash"));

        ToolResultPayload payload = executeUnknown(tools, "Bash");

        Assert.assertEquals("UNKNOWN_TOOL", detail(payload).get("errorCode"));
        Assert.assertTrue(payload.getErrorMsg().contains("Did you mean: bash?"));
        Assert.assertEquals(List.of("bash"), detail(payload).get("candidates"));
    }

    @Test
    public void nameWithoutSeparatorsSuggestsRegisteredSnakeCaseTool() {
        ToolCollection tools = new ToolCollection();
        tools.addTool(echoTool("skill_view"));

        ToolResultPayload payload = executeUnknown(tools, "SkillView");

        Assert.assertEquals(List.of("skill_view"), detail(payload).get("candidates"));
        Assert.assertTrue(payload.getErrorMsg().contains("Did you mean: skill_view?"));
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
        AgentContext context = AgentContext.builder().requestId("unknown-tool-hint").build();
        Object result = tools.executeResolved(name, Map.of(), context);
        Assert.assertTrue(result instanceof ToolResultPayload);
        ToolResultPayload payload = (ToolResultPayload) result;
        Assert.assertTrue(Boolean.TRUE.equals(payload.getFailed()));
        return payload;
    }

    private static Map<?, ?> detail(ToolResultPayload payload) {
        Assert.assertTrue(payload.getLlmData() instanceof Map<?, ?>);
        return (Map<?, ?>) payload.getLlmData();
    }

    private static BaseTool echoTool(String name) {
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
                return "executed";
            }
        };
    }
}
