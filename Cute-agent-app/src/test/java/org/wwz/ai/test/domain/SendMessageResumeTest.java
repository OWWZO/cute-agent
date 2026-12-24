package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.cancel.ActiveAgentRunRegistry;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactSource;
import org.wwz.ai.domain.agent.runtime.cancel.RunCancellation;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRegistry;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentReadyGate;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentResult;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRunner;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTaskRegistry;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionAgentMailboxHub;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.AgentDispatchTool;
import org.wwz.ai.domain.agent.runtime.tool.common.planmode.SendMessageTool;
import org.wwz.ai.domain.agent.runtime.tool.common.planmode.TaskToolNames;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.wwz.ai.domain.agent.runtime.cancel.RunControl;
import org.wwz.ai.domain.agent.runtime.cancel.SessionControl;

/**
 * SendMessage：运行中只注入；已结束后台续跑。Agent(resume_agent_id) 失败。
 */
public class SendMessageResumeTest {

    @Test
    public void agentResumeAgentIdFailsWithoutStartingChild() {
        CapturingRunner runner = new CapturingRunner(true);
        AgentDispatchTool tool = new AgentDispatchTool();
        AgentContext dispatchContext = parentContext("sess-reject-resume",
                new RuntimeBackgroundTaskRegistry(), runner, null);

        Map<String, Object> input = new LinkedHashMap<>();
        input.put("description", "续跑");
        input.put("prompt", "continue");
        input.put("resume_agent_id", "agent-old");
        ToolResultPayload payload = (ToolResultPayload) tool.execute(input, dispatchContext);

        Assert.assertTrue(Boolean.TRUE.equals(payload.getFailed()));
        Assert.assertTrue(payload.getToolResult().contains("send_message"));
        Assert.assertEquals(0, runner.runCount.get());
    }

    @Test
    public void runningTargetInjectsWithoutNewTask() {
        String sessionId = "sess-inject-" + System.nanoTime();
        SessionAgentMailboxHub.clearAll();
        RuntimeBackgroundTaskRegistry registry = new RuntimeBackgroundTaskRegistry();
        RuntimeBackgroundTask task = registry.registerLocalAgent("live", "general-purpose", "work");
        registry.bindAgentId(task.getId(), "agent-live");
        SessionAgentMailboxHub.markActive(sessionId, "agent-live", true);
        SessionAgentMailboxHub.queue(sessionId, "agent-live");

        CapturingRunner runner = new CapturingRunner(true);
        SendMessageTool tool = new SendMessageTool();
        AgentContext injectContext = parentContext(sessionId, registry, runner, null);

        int runningBefore = registry.listRunning().size();
        ToolResultPayload payload = (ToolResultPayload) tool.execute(Map.of(
                "to", "agent-live",
                "summary", "继续检查",
                "message", "先列目录"), injectContext);
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) payload.getLlmData();

        Assert.assertEquals("success", data.get("status"));
        Assert.assertEquals("queued", data.get("delivery"));
        Assert.assertEquals("agent-live", data.get("agentId"));
        Assert.assertEquals("agent-live", data.get("taskId"));
        Assert.assertFalse(payload.getFailed());
        Assert.assertEquals(runningBefore, registry.listRunning().size());
        Assert.assertEquals(0, runner.runCount.get());
        SessionAgentMailboxHub.clearAll();
    }

    @Test
    public void completedTargetResumesWithNewTaskIdSameAgent() throws Exception {
        String sessionId = "sess-resume-" + System.nanoTime();
        RuntimeBackgroundTaskRegistry registry = new RuntimeBackgroundTaskRegistry();
        RuntimeBackgroundTask old = registry.registerLocalAgent("done", "general-purpose", "work");
        registry.bindAgentId(old.getId(), "agent-done");
        registry.complete(old.getId(), SubAgentResult.builder()
                .status(SubAgentResult.STATUS_COMPLETED)
                .agentId("agent-done")
                .content("ok")
                .build());

        CapturingRunner runner = new CapturingRunner(true);
        SendMessageTool tool = new SendMessageTool();
        AgentContext parent = parentContext(sessionId, registry, runner, null);
        parent.bindCurrentToolArtifactSource(ToolArtifactSource.builder()
                .sessionId(sessionId)
                .requestId("req-resume")
                .toolCallId("sm-1")
                .toolName(TaskToolNames.SEND_MESSAGE)
                .build());

        ToolResultPayload payload = (ToolResultPayload) tool.execute(Map.of(
                "to", "agent-done",
                "summary", "继续写报告",
                "message", "继续写报告"), parent);
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) payload.getLlmData();

        Assert.assertEquals("success", data.get("status"));
        Assert.assertEquals("resumed_background", data.get("delivery"));
        Assert.assertEquals("agent-done", data.get("agentId"));
        Assert.assertEquals("agent-done", data.get("taskId"));
        Assert.assertTrue(String.valueOf(data.get("message")).contains("resumed it in the background"));
        Assert.assertFalse(data.containsKey("ok"));
        Assert.assertFalse(data.containsKey("resumed"));
        Assert.assertFalse(data.containsKey("task_id"));
        Assert.assertTrue(runner.awaitCalled());
        Assert.assertEquals("agent-done", runner.capturedResumeAgentId);
        Assert.assertEquals("sm-1", runner.capturedParentToolUseId);
        Assert.assertEquals("继续写报告", runner.capturedPrompt);
        SessionAgentMailboxHub.evict(sessionId, "agent-done");
    }

    @Test
    public void missingMemoryDoesNotStartTask() {
        String sessionId = "sess-nomem-" + System.nanoTime();
        RuntimeBackgroundTaskRegistry registry = new RuntimeBackgroundTaskRegistry();
        RuntimeBackgroundTask old = registry.registerLocalAgent("done", "general-purpose", "work");
        registry.bindAgentId(old.getId(), "agent-empty");
        registry.complete(old.getId(), SubAgentResult.builder()
                .status(SubAgentResult.STATUS_COMPLETED)
                .agentId("agent-empty")
                .content("ok")
                .build());

        CapturingRunner runner = new CapturingRunner(false);
        SendMessageTool tool = new SendMessageTool();
        AgentContext injectContext = parentContext(sessionId, registry, runner, null);

        int runningBefore = registry.listRunning().size();
        ToolResultPayload payload = (ToolResultPayload) tool.execute(Map.of(
                "to", "agent-empty",
                "summary", "再来一次",
                "message", "再来一次"), injectContext);
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) payload.getLlmData();

        Assert.assertEquals("failed", data.get("status"));
        Assert.assertTrue(String.valueOf(data.get("error")).contains("工作记忆"));
        Assert.assertTrue(payload.getFailed());
        Assert.assertEquals(runningBefore, registry.listRunning().size());
        Assert.assertEquals(0, runner.runCount.get());
    }

    private static AgentContext parentContext(String sessionId, RuntimeBackgroundTaskRegistry registry) {
        return parentContext(sessionId, registry, null, null);
    }

    private static AgentContext parentContext(String sessionId,
                                              RuntimeBackgroundTaskRegistry registry,
                                              SubAgentRunner subAgentRunner,
                                              ActiveAgentRunRegistry activeAgentRunRegistry) {
        return AgentContext.builder()
                .requestId("req-" + sessionId)
                .sessionId(sessionId)
                .query("q")
                .sessionControl(new SessionControl().withBackgroundTasks(registry))
                .runtimeDependencies(CuteRuntimeDependencies.builder()
                        .subAgentRunner(subAgentRunner)
                        .activeAgentRunRegistry(activeAgentRunRegistry)
                        .build())
                .build();
    }

    private static final class CapturingRunner extends SubAgentRunner {
        private final boolean hasMemory;
        private final CountDownLatch called = new CountDownLatch(1);
        private final AtomicInteger runCount = new AtomicInteger();
        private volatile String capturedResumeAgentId;
        private volatile String capturedParentToolUseId;
        private volatile String capturedPrompt;

        private CapturingRunner(boolean hasMemory) {
            super(new SubAgentRegistry());
            this.hasMemory = hasMemory;
        }

        @Override
        public boolean hasPersistedMemory(String childSessionId) {
            return hasMemory;
        }

        @Override
        public SubAgentResult run(AgentContext parentContext,
                                  String description,
                                  String prompt,
                                  String subagentType,
                                  String resumeAgentId,
                                  RunCancellation cancellationOverride,
                                  String preferredAgentId,
                                  String explicitParentToolUseId,
                                  String logicalRunId,
                                  String childRequestIdOverride,
                                  SubAgentReadyGate readyGate) {
            runCount.incrementAndGet();
            capturedResumeAgentId = resumeAgentId;
            capturedParentToolUseId = explicitParentToolUseId;
            capturedPrompt = prompt;
            called.countDown();
            if (readyGate != null) {
                readyGate.markReady();
            }
            return SubAgentResult.builder()
                    .status(SubAgentResult.STATUS_COMPLETED)
                    .agentId(preferredAgentId)
                    .agentType(subagentType)
                    .description(description)
                    .prompt(prompt)
                    .content("ok")
                    .childSessionId("sub_" + preferredAgentId)
                    .childRequestId(childRequestIdOverride)
                    .build();
        }

        private boolean awaitCalled() throws InterruptedException {
            return called.await(3, TimeUnit.SECONDS);
        }
    }
}
