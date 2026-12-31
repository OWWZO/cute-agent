package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.memory.ltm.LtmAgentForkSupport;
import org.wwz.ai.domain.agent.memory.ltm.LtmForkParity;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** spec 034 第 4 批：fork 工具池改 workspace 文件工具，不再有专用 memory 工具。 */
public class LtmForkParityTest {

    @Test
    public void flushParityIsWorkspaceFileToolsOnly() {
        ToolCollection tools = new ToolCollection();
        tools.addTool(new StubTool("memory_search"));
        tools.addTool(new StubTool("exec_command"));
        tools.addTool(new StubTool("workspace_write"));
        LtmForkParity parity = LtmForkParity.forFlush(
                "frozen-system",
                tools,
                List.of(Message.builder().role(RoleType.USER).content("hi").build()));
        Assert.assertEquals("frozen-system", parity.getFrozenSystemPrompt());
        Assert.assertEquals(
                Set.of("workspace_read", "workspace_write", "workspace_edit"),
                parity.getDispatchWhitelist());
    }

    @Test
    public void reviewWhitelistIntersectsParentTools() {
        ToolCollection tools = new ToolCollection();
        tools.addTool(new StubTool("memory_search"));
        tools.addTool(new StubTool("exec_command"));
        tools.addTool(new StubTool("workspace_write"));
        tools.addTool(new StubTool("WebSearch"));
        tools.addTool(new StubTool("skill_view"));
        Set<String> wl = LtmForkParity.resolveCuratorWhitelist(tools);
        Assert.assertTrue(wl.contains("memory_search"));
        Assert.assertTrue(wl.contains("exec_command"));
        Assert.assertTrue(wl.contains("workspace_write"));
        Assert.assertTrue(wl.contains("workspace_read"));
        Assert.assertTrue(wl.contains("skill_view"));
        Assert.assertFalse(wl.contains("WebSearch"));

        LtmForkParity review = LtmForkParity.forReview("sys", tools, List.of());
        Assert.assertEquals(wl, review.getDispatchWhitelist());
    }

    @Test
    public void reviewWhitelistKeepsWorkspaceFileToolsWhenParentHasNoTools() {
        Set<String> wl = LtmForkParity.resolveCuratorWhitelist(null);
        Assert.assertEquals(
                Set.of("workspace_read", "workspace_write", "workspace_edit"), wl);
    }

    @Test
    public void toolWhitelistDeniesNonCuratorAtRuntime() {
        ToolCollection tools = new ToolCollection();
        tools.addTool(new StubTool("workspace_write"));
        tools.addTool(new StubTool("WebSearch"));
        tools.addTool(new StubTool("exec_command"));
        AgentContext ctx = AgentContext.builder()
                .requestId("t1")
                .toolDispatchWhitelist(LtmForkParity.resolveCuratorWhitelist(tools))
                .toolCollection(tools)
                .build();
        tools.setAgentContext(ctx);

        Object denied = tools.execute("WebSearch", Map.of(), ctx);
        Assert.assertTrue(String.valueOf(denied).contains("denied non-whitelisted tool"));

        Object bashOk = tools.execute("exec_command", Map.of("command", "echo hi"), ctx);
        Assert.assertFalse(String.valueOf(bashOk).contains("denied non-whitelisted tool"));

        Object writeResult = tools.execute("workspace_write", Map.of(
                "path", "MEMORY.md",
                "content", "- prefers concise"), ctx);
        Assert.assertFalse(String.valueOf(writeResult).contains("denied non-whitelisted tool"));
    }

    @Test
    public void copyParentToolsPreservesNames() {
        ToolCollection parent = new ToolCollection();
        parent.addTool(new StubTool("workspace_read"));
        parent.addTool(new StubTool("workspace_write"));
        parent.addTool(new StubTool("WebSearch"));
        AgentContext child = AgentContext.builder().requestId("fork-1").build();
        ToolCollection copy = LtmAgentForkSupport.copyParentToolsForFork(parent, child);
        Assert.assertNotNull(copy.getTool("workspace_read"));
        Assert.assertNotNull(copy.getTool("workspace_write"));
        Assert.assertNotNull(copy.getTool("WebSearch"));
        Assert.assertNull(copy.getTool("memory"));
    }

    private static final class StubTool implements BaseTool {
        private final String name;

        private StubTool(String name) {
            this.name = name;
        }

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
            return Map.of("type", "object", "properties", Map.of());
        }

        @Override
        public Object execute(Object input, AgentContext context) {
            return "ok:" + name;
        }
    }
}
