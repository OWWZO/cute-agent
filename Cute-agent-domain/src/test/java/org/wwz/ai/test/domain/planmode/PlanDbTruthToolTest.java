package org.wwz.ai.test.domain.planmode;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.adapter.port.SessionStatePort;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.planmode.PlanArtifactStore;
import org.wwz.ai.domain.agent.runtime.planmode.PlanModeState;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceEditTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceWriteTool;

import java.util.HashMap;
import java.util.Map;

/**
 * 阶段3阻断9：计划正文双真相收敛以 DB（agent_restart_checkpoints plan）为准。
 * 模型 write/read/edit .cute/plan.md 只走 DB，不落 Home 文件；
 * readPlan 有生产调用（workspace_read 计划路径）。
 */
public class PlanDbTruthToolTest {

    static final class MemState implements SessionStatePort {
        final Map<String, String> map = new HashMap<>();
        public Map<String, String> loadAll(String sessionId) { return Map.of(); }
        public String load(String sessionId, String kind) { return map.get(sessionId + ":" + kind); }
        public void upsert(String sessionId, String kind, String payloadJson) {
            map.put(sessionId + ":" + kind, payloadJson);
        }
        public void delete(String sessionId, String kind) { map.remove(sessionId + ":" + kind); }
    }

    private AgentContext context(PlanArtifactStore store) {
        PlanModeState state = PlanModeState.builder().build();
        state.enterPlanMode();
        return AgentContext.builder()
                .requestId("req-plan").sessionId("sess-plan").userId("user1")
                .planModeState(state)
                .runtimeDependencies(CuteRuntimeDependencies.builder()
                        .planArtifactStore(store).build())
                .build();
    }

    @Test
    public void writeReadEditPlanPathAllGoToDb() {
        PlanArtifactStore store = new PlanArtifactStore(new MemState());
        AgentContext ctx = context(store);

        ToolResultPayload write = (ToolResultPayload) new WorkspaceWriteTool(null, null)
                .execute(Map.of("file_path", ".cute/plan.md", "content", "# 计划\n- 第一步"), ctx);
        Assert.assertFalse(String.valueOf(write.getToolResult()), write.getFailed());
        Assert.assertEquals("# 计划\n- 第一步", store.readPlan("sess-plan").orElse(null));

        ToolResultPayload read = (ToolResultPayload) new WorkspaceReadTool(null, null)
                .execute(Map.of("file_path", ".cute/plan.md"), ctx);
        Assert.assertFalse(String.valueOf(read.getToolResult()), read.getFailed());
        Assert.assertTrue(String.valueOf(read.getLlmData()).contains("第一步"));

        ToolResultPayload edit = (ToolResultPayload) new WorkspaceEditTool(null, null)
                .execute(Map.of("file_path", ".cute/plan.md",
                        "old_string", "第一步", "new_string", "第二步"), ctx);
        Assert.assertFalse(String.valueOf(edit.getToolResult()), edit.getFailed());
        Assert.assertEquals("# 计划\n- 第二步", store.readPlan("sess-plan").orElse(null));
    }

    @Test
    public void readMissingPlanReportsNotFound() {
        PlanArtifactStore store = new PlanArtifactStore(new MemState());
        ToolResultPayload read = (ToolResultPayload) new WorkspaceReadTool(null, null)
                .execute(Map.of("file_path", ".cute/plan.md"), context(store));
        Assert.assertTrue(read.getFailed());
    }
}
