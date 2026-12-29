package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.workspace.AbstractWorkspacePathTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;

import java.util.Map;

/** 阶段6：六工具只认 Home 模式，无 userId/显式物理根不再降级本地旧链。 */
public class AbstractWorkspacePathToolTest {

    private static ProbeTool probe() {
        WorkspaceService service = new WorkspaceService(
                WorkspaceRuntimeOptions.builder().enabled(true).build(),
                new WorkspacePathGuard(), null, null);
        return new ProbeTool(service);
    }

    @Test
    public void logicalHomeIdIsHomeMode() {
        AgentContext ctx = AgentContext.builder()
                .sessionId("s1").userId("user-1").workspaceRoot("home:user-1").build();
        Assert.assertTrue(probe().homeMode(ctx));
    }

    @Test
    public void missingUserIdIsNotHomeModeAndReportsLogin() {
        AgentContext ctx = AgentContext.builder()
                .sessionId("s1").workspaceRoot("home:user-1").build();
        ProbeTool tool = probe();
        Assert.assertFalse(tool.homeMode(ctx));
        ToolResultPayload payload = tool.unavailable(ctx);
        Assert.assertTrue(String.valueOf(payload.getLlmData()).contains("logged-in"));
    }

    @Test
    public void explicitPhysicalRootIsNotHomeMode() {
        AgentContext ctx = AgentContext.builder()
                .sessionId("s1").userId("user-1")
                .workspaceRoot("/tmp/some-session-workspace").build();
        Assert.assertFalse(probe().homeMode(ctx));
    }

    private static final class ProbeTool extends AbstractWorkspacePathTool {

        private ProbeTool(WorkspaceService service) {
            super(service, WorkspaceRuntimeOptions.builder().enabled(true).build());
        }

        boolean homeMode(AgentContext ctx) {
            return isHomeMode(ctx);
        }

        ToolResultPayload unavailable(AgentContext ctx) {
            return homeUnavailable(ctx, "workspace_read");
        }

        @Override
        public String getName() {
            return "probe";
        }

        @Override
        public String getDescription() {
            return "probe";
        }

        @Override
        public Map<String, Object> toParams() {
            return Map.of();
        }

        @Override
        public Object execute(Object input, AgentContext context) {
            return null;
        }
    }
}
