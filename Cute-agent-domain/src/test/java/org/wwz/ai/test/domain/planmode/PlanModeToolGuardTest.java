package org.wwz.ai.test.domain.planmode;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.planmode.PlanApprovalRequiredException;
import org.wwz.ai.domain.agent.runtime.planmode.PlanArtifactStore;
import org.wwz.ai.domain.agent.runtime.planmode.PlanModeState;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.planmode.EnterPlanModeTool;
import org.wwz.ai.domain.agent.runtime.tool.common.planmode.ExitPlanModeTool;
import org.wwz.ai.domain.agent.runtime.tool.common.planmode.RequestDesktopControlTool;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 子 Agent 守卫必须读 AgentContext.isSubAgent()，而不是嗅探 requestId 字符串。
 */
public class PlanModeToolGuardTest {

    @Test
    public void enterPlanModeRejectsSubAgentContext() {
        AgentContext context = AgentContext.builder()
                .requestId("child-request")
                .subAgentId("agent-1")
                .build();

        ToolResultPayload payload = (ToolResultPayload) new EnterPlanModeTool().execute(Map.of(), context);

        Assert.assertTrue(payload.getFailed());
        Assert.assertTrue(payload.getToolResult().contains("子 Agent"));
    }

    @Test
    public void enterPlanModeDoesNotSniffRequestId() {
        AgentContext context = AgentContext.builder()
                .requestId("sub:agent:deadbeef")
                .build();

        ToolResultPayload payload = (ToolResultPayload) new EnterPlanModeTool().execute(Map.of(), context);

        Assert.assertFalse(payload.getFailed());
    }

    @Test
    public void desktopControlRejectsSubAgentContext() {
        AgentContext context = AgentContext.builder()
                .requestId("child-request")
                .subAgentId("agent-1")
                .build();

        ToolResultPayload payload = (ToolResultPayload) new RequestDesktopControlTool()
                .execute(Map.of("reason", "need help"), context);

        Assert.assertTrue(payload.getFailed());
        Assert.assertTrue(payload.getToolResult().contains("子 Agent"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void exitPlanModeSchemaDoesNotAdvertiseIgnoredPath() {
        Map<String, Object> params = new ExitPlanModeTool().toParams();
        Map<String, Object> properties = (Map<String, Object>) params.get("properties");

        Assert.assertTrue(properties.containsKey("plan"));
        Assert.assertFalse(properties.containsKey("planFilePath"));
        Assert.assertEquals(List.of("plan"), params.get("required"));
        Assert.assertEquals("必填，完整计划 Markdown 正文",
                ((Map<?, ?>) properties.get("plan")).get("description"));
    }

    @Test
    public void exitPlanModeRequiresPlanArgumentEvenWhenStateHasPlan() {
        PlanModeState state = PlanModeState.builder().build();
        state.enterPlanMode();
        state.setPlan("## State Plan\n1. do", ".cute/plan.md");
        AgentContext context = AgentContext.builder()
                .requestId("req-plan-empty")
                .sessionId("sess-plan-empty")
                .planModeState(state)
                .build();

        ToolResultPayload payload = (ToolResultPayload) new ExitPlanModeTool()
                .execute(Map.of(), context);

        Assert.assertTrue(payload.getFailed());
        Assert.assertTrue(payload.getToolResult().contains("plan 不能为空"));
        Assert.assertFalse(state.isExitPendingApproval());
    }

    @Test
    public void exitPlanModeWritesProvidedPlanAndRequestsApproval() {
        PlanModeState state = PlanModeState.builder().build();
        state.enterPlanMode();
        PlanArtifactStore store = Mockito.mock(PlanArtifactStore.class);
        Mockito.when(store.writePlan("sess-plan-ok", "## Plan\n1. do"))
                .thenReturn(Optional.of("D:/workspace/.cute/plan.md"));
        AgentContext context = AgentContext.builder()
                .requestId("req-plan-ok")
                .sessionId("sess-plan-ok")
                .planModeState(state)
                .runtimeDependencies(CuteRuntimeDependencies.builder()
                        .planArtifactStore(store)
                        .build())
                .build();

        try {
            new ExitPlanModeTool().execute(Map.of("plan", "## Plan\n1. do"), context);
            Assert.fail("ExitPlanMode must yield for approval");
        } catch (PlanApprovalRequiredException expected) {
            Assert.assertEquals("## Plan\n1. do", expected.getPlanContent());
            Assert.assertEquals("D:/workspace/.cute/plan.md", expected.getPlanFilePath());
        }

        Mockito.verify(store).writePlan("sess-plan-ok", "## Plan\n1. do");
        Mockito.verify(store, Mockito.never()).readPlan(Mockito.anyString());
        Assert.assertTrue(state.isExitPendingApproval());
        Assert.assertEquals("## Plan\n1. do", state.getPendingPlanContent());
    }
}
