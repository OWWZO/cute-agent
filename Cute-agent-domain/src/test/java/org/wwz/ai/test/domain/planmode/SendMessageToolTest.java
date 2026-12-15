package org.wwz.ai.test.domain.planmode;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.cancel.SessionControl;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTaskRegistry;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionAgentMailboxHub;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.planmode.SendMessageTool;

import java.util.Map;

/**
 * SendMessage 投递与子 Agent 收尾并发时，不能让消息静默丢失却返回成功。
 */
public class SendMessageToolTest {

    private final SendMessageTool tool = new SendMessageTool();

    @After
    public void tearDown() {
        SessionAgentMailboxHub.clearAll();
    }

    @Test
    public void closedMailboxFallsBackToResumeInsteadOfReportingDelivered() {
        AgentContext context = contextWithRunningTask("sess-1", "agent-1");
        // 已物化但未激活的邮箱：closed=false，offer 会“成功”入队，但没有人消费。
        SessionAgentMailboxHub.queue("sess-1", "agent-1");

        Object result = tool.execute(Map.of(
                "to", "agent-1", "summary", "改查登录模块", "message", "改查登录模块"), context);

        ToolResultPayload payload = (ToolResultPayload) result;
        Assert.assertTrue(payload.getFailed());
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals("failed", data.get("status"));
        Assert.assertTrue(String.valueOf(data.get("error")).contains("SubAgentRunner 未注入"));
        Assert.assertTrue("投递失败的消息必须撤回，避免下次唤醒重复投递",
                SessionAgentMailboxHub.queue("sess-1", "agent-1").isEmpty());
    }

    @Test
    public void activeMailboxStillReportsQueued() {
        AgentContext context = AgentContext.builder()
                .requestId("req-2")
                .sessionId("sess-2")
                .build();
        SessionAgentMailboxHub.markActive("sess-2", "agent-2", true);

        Object result = tool.execute(Map.of(
                "to", "agent-2", "summary", "继续", "message", "继续"), context);

        ToolResultPayload payload = (ToolResultPayload) result;
        Assert.assertFalse(payload.getFailed());
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals("success", data.get("status"));
        Assert.assertEquals("queued", data.get("delivery"));
        Assert.assertEquals("agent-2", data.get("agentId"));
        Assert.assertEquals("agent-2", data.get("taskId"));
        Assert.assertTrue(String.valueOf(data.get("messageId")).startsWith("msg_"));
        Assert.assertEquals("Message queued for delivery to agent-2 at its next tool round.",
                data.get("message"));
        Assert.assertFalse(data.containsKey("ok"));
        Assert.assertFalse(data.containsKey("queued"));
        Assert.assertEquals(1, SessionAgentMailboxHub.queue("sess-2", "agent-2").size());
    }

    @Test
    public void summaryIsRequiredByNewContract() {
        AgentContext context = AgentContext.builder()
                .requestId("req-3")
                .sessionId("sess-3")
                .build();

        Object result = tool.execute(Map.of("to", "agent-3", "message", "继续"), context);

        ToolResultPayload payload = (ToolResultPayload) result;
        Assert.assertTrue(payload.getFailed());
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals("failed", data.get("status"));
        Assert.assertTrue(String.valueOf(data.get("error")).contains("summary"));
    }

    private static AgentContext contextWithRunningTask(String sessionId, String agentId) {
        RuntimeBackgroundTaskRegistry registry = new RuntimeBackgroundTaskRegistry(sessionId, null);
        RuntimeBackgroundTask task = registry.registerLocalAgent("inspect", "general-purpose", "prompt");
        registry.bindAgentId(task.getId(), agentId);
        return AgentContext.builder()
                .requestId("req-1")
                .sessionId(sessionId)
                .sessionControl(new SessionControl().withBackgroundTasks(registry))
                .build();
    }
}
