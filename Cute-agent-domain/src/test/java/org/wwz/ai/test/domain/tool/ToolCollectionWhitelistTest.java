package org.wwz.ai.test.domain.tool;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;

import java.util.Map;
import java.util.Set;

/**
 * 工具派发白名单必须按「本次调用的有效上下文」判定。
 * <p>回归攻击路径：实例字段 agentContext 为空、调用方传入受限子上下文时，
 * 旧实现会直接跳过白名单。</p>
 */
public class ToolCollectionWhitelistTest {

    @Test
    public void explicitRestrictedContextIsEnforcedWithoutInstanceContext() {
        ToolCollection tools = new ToolCollection();
        tools.addTool(echoTool("workspace_read"));

        AgentContext child = AgentContext.builder()
                .requestId("child")
                .toolDispatchWhitelist(Set.of("bash"))
                .build();

        Object result = tools.executeResolved("workspace_read", Map.of(), child);

        Assert.assertTrue("受限子上下文必须拦截非白名单工具，实际返回: " + result,
                String.valueOf(result).contains("denied non-whitelisted tool"));
    }

    @Test
    public void whitelistedToolStillRunsForExplicitContext() {
        ToolCollection tools = new ToolCollection();
        tools.addTool(echoTool("workspace_read"));

        AgentContext child = AgentContext.builder()
                .requestId("child")
                .toolDispatchWhitelist(Set.of("workspace_read"))
                .build();

        Assert.assertEquals("executed", tools.executeResolved("workspace_read", Map.of(), child));
    }

    @Test
    public void normalizedNameCannotBypassWhitelist() {
        ToolCollection tools = new ToolCollection();
        tools.addTool(echoTool("workspace_read"));

        AgentContext child = AgentContext.builder()
                .requestId("child")
                .toolDispatchWhitelist(Set.of("bash"))
                .build();

        Object result = tools.executeResolved("Workspace_read?", Map.of(), child);

        Assert.assertTrue("归一化不能绕过白名单，实际返回: " + result,
                String.valueOf(result).contains("denied non-whitelisted tool"));
    }

    @Test
    public void unknownToolReturnsStructuredFailureInsteadOfNull() {
        ToolCollection tools = new ToolCollection();
        AgentContext context = AgentContext.builder().requestId("unknown-tool").build();

        Object result = tools.executeResolved("multi_tool_use.parallel", Map.of(), context);

        Assert.assertTrue(result instanceof ToolResultPayload);
        ToolResultPayload payload = (ToolResultPayload) result;
        Assert.assertTrue(Boolean.TRUE.equals(payload.getFailed()));
        Assert.assertTrue(payload.getErrorMsg().contains("Unknown tool: multi_tool_use.parallel"));
        Assert.assertTrue(payload.getLlmData() instanceof Map<?, ?>);
        Map<?, ?> detail = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals("UNKNOWN_TOOL", detail.get("errorCode"));
        Assert.assertEquals("multi_tool_use.parallel", detail.get("tool"));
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
