package org.wwz.ai.test.domain.tasklist;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.cancel.SessionControl;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTaskRegistry;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.planmode.TaskStopTool;

import java.util.Map;
import java.util.Optional;

/**
 * TaskStop 不能把「没停到」谎报成成功。
 */
public class TaskStopGuardTest {

    @Test
    public void stopFailureIsNotReportedAsSuccess() {
        RuntimeBackgroundTaskRegistry registry = new RuntimeBackgroundTaskRegistry() {
            @Override
            public Optional<RuntimeBackgroundTask> stopIfRunning(String taskId) {
                return Optional.empty();
            }
        };
        RuntimeBackgroundTask task = registry.registerLocalAgent("stop", "general-purpose", "p");
        registry.bindAgentId(task.getId(), "agent-stop-gone");

        ToolResultPayload payload = (ToolResultPayload) new TaskStopTool().execute(
                Map.of("agent_id", "agent-stop-gone"),
                context(registry));

        Assert.assertTrue("没停到任何任务时必须失败", Boolean.TRUE.equals(payload.getFailed()));
        Assert.assertTrue(payload.getToolResult().contains("已不存在"));
    }

    private static AgentContext context(RuntimeBackgroundTaskRegistry registry) {
        return AgentContext.builder()
                .requestId("req-task-guard")
                .sessionId("sess-task-guard")
                .sessionControl(new SessionControl().withBackgroundTasks(registry))
                .build();
    }
}
