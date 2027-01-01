package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.memory.ltm.BackgroundReviewService;
import org.wwz.ai.domain.agent.memory.ltm.LtmManager;
import org.wwz.ai.domain.agent.memory.ltm.LtmMemoryGuard;
import org.wwz.ai.domain.agent.memory.ltm.LtmOwner;
import org.wwz.ai.domain.agent.memory.ltm.LtmServices;
import org.wwz.ai.domain.agent.memory.ltm.LtmTurnSyncSupport;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentContextFactory;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentDefinition;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentToolFilter;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;

import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

public class SkipMemoryGuardTest {

    @Test
    public void memoryPathWriteDeniedWhenSkipMemory() {
        AgentContext ctx = AgentContext.builder()
                .sessionId("s1")
                .requestId("r1")
                .skipMemory(true)
                .ltmOwner(LtmOwner.user("u1"))
                .build();
        Assert.assertTrue(LtmMemoryGuard.isMemoryWriteDenied(ctx, "MEMORY.md"));
        Assert.assertTrue(LtmMemoryGuard.isMemoryWriteDenied(ctx, "memory/topics/prefs.md"));
        Assert.assertFalse(LtmMemoryGuard.isMemoryWriteDenied(ctx, "notes/todo.md"));
        Assert.assertTrue(LtmMemoryGuard.deniedMessage().contains("skip_memory"));
        Assert.assertTrue(LtmMemoryGuard.MEMORY_WRITE_TOOLS.contains("forget_confirm"));

        AgentContext normal = AgentContext.builder().skipMemory(false).build();
        Assert.assertFalse(LtmMemoryGuard.isMemoryWriteDenied(normal, "MEMORY.md"));
    }

    @Test
    public void subAgentContextIsolatedFromLongTermMemory() {
        LtmOwner owner = LtmOwner.user("u-parent");
        AgentContext parent = AgentContext.builder()
                .requestId("req")
                .sessionId("sess")
                .skipMemory(false)
                .ltmOwner(owner)
                .build();
        Assert.assertEquals(owner, parent.getLtmOwner());
        ToolCollection tools = new ToolCollection();
        AgentContext child = SubAgentContextFactory.create(
                parent, "do research", "inspect", tools, "agent1", "general-purpose");
        Assert.assertTrue(LtmMemoryGuard.isSkipMemory(child));
        Assert.assertNull(child.getLtmOwner());
        Assert.assertNull(child.getLtmMemoryContext());
    }

    @Test
    public void subAgentToolFilterStripsLongTermMemoryWriteTools() {
        ToolCollection parent = new ToolCollection();
        parent.addTool(new StubTool("forget_plan"));
        parent.addTool(new StubTool("forget_confirm"));
        parent.addTool(new StubTool("fact_store"));
        parent.addTool(new StubTool("viking_memory"));
        parent.addTool(new StubTool("memory_search"));
        parent.addTool(new StubTool("ledger_sql"));

        ToolCollection child = SubAgentToolFilter.filter(parent, defWithAllowAll());
        Assert.assertNull(child.getToolMap().get("forget_plan"));
        Assert.assertNull(child.getToolMap().get("forget_confirm"));
        Assert.assertNull(child.getToolMap().get("fact_store"));
        Assert.assertNull(child.getToolMap().get("viking_memory"));
        // 只读检索子 Agent 可用（ledger_sql 在服务层限 agent 子树）。
        Assert.assertNotNull(child.getToolMap().get("memory_search"));
        Assert.assertNotNull(child.getToolMap().get("ledger_sql"));
    }

    @Test
    public void inheritedViewKeepsWriteToolsForChild() {
        ToolCollection parent = new ToolCollection();
        parent.addTool(new StubTool("workspace_read"));
        parent.addTool(new StubTool("workspace_write"));
        parent.addTool(new StubTool("deep_search"));

        ToolCollection child = SubAgentToolFilter.filter(parent, defWithAllowAll());
        Assert.assertNotNull(child.getToolMap().get("workspace_write"));
        Assert.assertNotNull(child.getToolMap().get("deep_search"));
        Assert.assertNotNull(child.getToolMap().get("workspace_read"));
    }

    @Test
    public void turnSyncSkipsAllLongTermMemorySideEffectsWhenSkipped() {
        LtmManager manager = mock(LtmManager.class);
        BackgroundReviewService review = mock(BackgroundReviewService.class);
        AgentContext ctx = AgentContext.builder()
                .skipMemory(true)
                .query("durable project convention")
                .sessionId("s")
                .runtimeDependencies(CuteRuntimeDependencies.builder()
                        .ltmManager(manager)
                        .build())
                .build();
        LtmServices.bind(review, null);
        try {
            LtmTurnSyncSupport.syncSuccessfulTurn(ctx, null);
        } finally {
            LtmServices.bind(null, null);
        }
        verifyNoInteractions(manager, review);
    }

    private static SubAgentDefinition defWithAllowAll() {
        return SubAgentDefinition.builder()
                .agentType("general-purpose")
                .allowedTools(null)
                .build();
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
            return "ok";
        }
    }
}
