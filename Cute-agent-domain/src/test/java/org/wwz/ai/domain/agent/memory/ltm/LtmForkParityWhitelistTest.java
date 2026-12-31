package org.wwz.ai.domain.agent.memory.ltm;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpToolInfo;

import java.util.Map;

/**
 * 策展白名单必须与「父会话实际工具」的判定口径一致：MCP 工具也算父工具。
 */
public class LtmForkParityWhitelistTest {

    @Test
    public void memoryWriteGuardUsesCanonicalToolName() {
        Assert.assertTrue(LtmMemoryGuard.MEMORY_WRITE_TOOLS.contains("forget_confirm"));
        Assert.assertFalse(LtmMemoryGuard.MEMORY_WRITE_TOOLS.contains("memory"));
    }

    @Test
    public void skipMemoryStillRejectsMemoryFileWrites() {
        AgentContext context = AgentContext.builder().skipMemory(true).build();
        Assert.assertTrue(LtmMemoryGuard.isSkipMemory(context));
        Assert.assertTrue(LtmMemoryGuard.isMemoryWriteDenied(context, "MEMORY.md"));
        Assert.assertTrue(LtmMemoryGuard.isMemoryWriteDenied(context, "memory/topics/x.md"));
        Assert.assertFalse(LtmMemoryGuard.isMemoryWriteDenied(context, "workspace/notes.md"));
        Assert.assertTrue(LtmMemoryGuard.deniedMessage().contains("skip_memory"));
    }

    @Test
    public void mcpExposedCuratorToolIsIncludedInWhitelist() {
        ToolCollection parent = new ToolCollection();
        parent.addMcpTool(McpToolInfo.builder().name("exec_command").build());
        parent.addMcpTool(McpToolInfo.builder().name("unrelated_tool").build());

        Assert.assertTrue(LtmForkParity.forReview("sys", parent, java.util.List.of()).hasParentTools());
        Assert.assertTrue(LtmForkParity.resolveCuratorWhitelist(parent).contains("exec_command"));
    }

    @Test
    public void localToolsStillResolveAsBefore() {
        ToolCollection parent = new ToolCollection();
        parent.addTool(new StubTool("workspace_read"));

        Assert.assertTrue(LtmForkParity.resolveCuratorWhitelist(parent).contains("workspace_read"));
    }

    private static final class StubTool implements org.wwz.ai.domain.agent.runtime.tool.BaseTool {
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
        public java.util.Map<String, Object> toParams() {
            return java.util.Map.of();
        }

        @Override
        public Object execute(Object input, org.wwz.ai.domain.agent.runtime.agent.AgentContext context) {
            return null;
        }
    }
}
