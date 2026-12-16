package org.wwz.ai.domain.agent.runtime.agent;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.domain.agent.ledger.AgentExecutionRecorder;
import org.wwz.ai.domain.agent.ledger.model.AgentRunState;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationFinishRecord;
import org.wwz.ai.domain.agent.runtime.cancel.SessionControl;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall;
import org.wwz.ai.domain.agent.runtime.printer.Printer;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentResult;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTaskRegistry;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.AgentDispatchTool;
import org.wwz.ai.domain.agent.runtime.tool.common.AgentOutputFormatter;
import org.wwz.ai.domain.agent.runtime.tool.common.planmode.TaskToolNames;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 账本新语义（对齐 ZCode）：后台 ACK 返回 async_launched 即代表本次工具调用完成，
 * 后台任务终态由 task / Inbox / subagent_end 独立承载，不再回写父工具调用行。
 */
public class BackgroundAgentLedgerStatusTest {

    private static final String TOOL_CALL_ID = "call-bg-1";
    private static final long TOOL_INVOCATION_ID = 555L;

    private AgentExecutionRecorder recorder;
    private AgentContext context;
    private ToolExecutionPipeline pipeline;

    @Test
    public void backgroundAckCompletesToolInvocationImmediately() {
        RuntimeBackgroundTaskRegistry registry = new RuntimeBackgroundTaskRegistry();
        Map<String, Object> ack = AgentOutputFormatter.backgroundData(
                "agent-x", "general-purpose", "探索前端", "scan ui", "sub-x");
        setUpHarness(registry, AgentDispatchTool.NAME, () -> ToolResultPayload.builder()
                .llmData(ack)
                .childSessionId("sub-x")
                .childRequestId("child-req-x")
                .failed(Boolean.FALSE)
                .build());

        ToolExecutionOutcome outcome = pipeline.executeOne(newToolCall(AgentDispatchTool.NAME));
        Assert.assertTrue(outcome.isSuccess());

        ToolInvocationFinishRecord record = captureSingleFinish();
        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_SUCCESS), record.getStatus());
        Assert.assertNotNull("ACK 即工具调用完成，必须写 finished_at", record.getFinishedAt());
        Assert.assertTrue(record.getToolResult().contains("\"status\":\"async_launched\""));
        Assert.assertTrue(record.getToolResult().contains("\"isAsync\":true"));
        Assert.assertTrue(record.getToolResult().contains("\"backgroundTaskId\":\"agent-x\""));
        Assert.assertFalse(record.getToolResult().contains("\"outputFile\""));
        Assert.assertFalse(record.getToolResult().contains("\"canReadOutputFile\""));
        Assert.assertFalse(record.getToolResult().contains("\"ok\""));

        String observation = record.resolveModelContentText();
        Assert.assertTrue(observation.startsWith("Async agent launched successfully."));
        Assert.assertTrue(observation.contains("agentId: agent-x"));
        Assert.assertTrue(observation.contains("The agent is working in the background."));
        Assert.assertTrue(observation.contains("Briefly tell the user what you launched"));
        Assert.assertFalse(observation.contains("output_file"));
        Assert.assertFalse(observation.contains("Do NOT Read or tail"));
    }

    @Test
    public void backgroundTerminalStateDoesNotOverwriteParentToolInvocation() {
        RuntimeBackgroundTaskRegistry registry = new RuntimeBackgroundTaskRegistry();
        RuntimeBackgroundTask task = registry.registerLocalAgent("探索前端", "general-purpose", "scan ui");
        Map<String, Object> ack = AgentOutputFormatter.backgroundData(
                task.getId(), "general-purpose", "探索前端", "scan ui", "sub-" + task.getId());
        setUpHarness(registry, AgentDispatchTool.NAME, () -> ToolResultPayload.builder()
                .llmData(ack)
                .childSessionId("sub-" + task.getId())
                .failed(Boolean.FALSE)
                .build());

        pipeline.executeOne(newToolCall(AgentDispatchTool.NAME));
        registry.complete(task.getId(), SubAgentResult.builder()
                .status(SubAgentResult.STATUS_COMPLETED)
                .agentId(task.getId())
                .agentType("general-purpose")
                .description("探索前端")
                .content("子 Agent 已完成扫描")
                .totalToolUseCount(3)
                .totalDurationMs(1234L)
                .totalTokens(240)
                .build());

        ArgumentCaptor<ToolInvocationFinishRecord> captor =
                ArgumentCaptor.forClass(ToolInvocationFinishRecord.class);
        verify(recorder, times(1)).finishToolInvocation(captor.capture());
        ToolInvocationFinishRecord ackRow = captor.getValue();
        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_SUCCESS), ackRow.getStatus());
        Assert.assertTrue(ackRow.getToolResult().contains("\"status\":\"async_launched\""));
        Assert.assertTrue(ackRow.resolveModelContentText().startsWith("Async agent launched successfully."));
        Assert.assertFalse("终态结果只进入任务表和通知，不回写父工具行",
                ackRow.resolveModelContentText().contains("子 Agent 已完成扫描"));

        RuntimeBackgroundTask settled = registry.get(task.getId()).orElseThrow();
        Assert.assertEquals(RuntimeBackgroundTask.STATUS_COMPLETED, settled.getStatus());
        Assert.assertEquals(Integer.valueOf(240), settled.getTotalTokens());
    }

    @Test
    public void synchronousAgentDispatchStillWritesCompletedUsage() {
        RuntimeBackgroundTaskRegistry registry = new RuntimeBackgroundTaskRegistry();
        Map<String, Object> done = AgentOutputFormatter.completedData(
                SubAgentResult.builder()
                        .status(SubAgentResult.STATUS_COMPLETED)
                        .agentId("agent-sync")
                        .agentType("general-purpose")
                        .description("同步任务")
                        .prompt("do it")
                        .content("同步完成")
                        .totalToolUseCount(2)
                        .totalDurationMs(120L)
                        .totalTokens(88)
                        .build());
        setUpHarness(registry, AgentDispatchTool.NAME, () -> ToolResultPayload.builder()
                .llmData(done)
                .childSessionId("sub_agent-sync")
                .failed(Boolean.FALSE)
                .build());

        pipeline.executeOne(newToolCall(AgentDispatchTool.NAME));

        ToolInvocationFinishRecord record = captureSingleFinish();
        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_SUCCESS), record.getStatus());
        Assert.assertNotNull(record.getFinishedAt());
        Assert.assertTrue(record.resolveModelContentText().contains("同步完成"));
        Assert.assertTrue(record.resolveModelContentText().contains("subagent_tokens: 88"));
        Assert.assertTrue(record.resolveModelContentText().contains("tool_uses: 2"));
        Assert.assertTrue(record.resolveModelContentText().contains("duration_ms: 120"));
        Assert.assertFalse(record.getToolResult().contains("\"ok\""));
    }

    @Test
    public void sendMessageSuccessIsFormattedFromNewDeliveryContract() {
        RuntimeBackgroundTaskRegistry registry = new RuntimeBackgroundTaskRegistry();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "success");
        result.put("messageId", "msg_1");
        result.put("agentId", "agent-x");
        result.put("delivery", "resumed_background");
        result.put("message", "Agent \"agent-x\" was stopped (completed); resumed it in the background "
                + "with your message. You'll be notified when it finishes.");
        result.put("taskId", "agent-x");
        setUpHarness(registry, TaskToolNames.SEND_MESSAGE, () -> ToolResultPayload.builder()
                .llmData(result)
                .failed(Boolean.FALSE)
                .build());

        pipeline.executeOne(newToolCall(TaskToolNames.SEND_MESSAGE));

        ToolInvocationFinishRecord record = captureSingleFinish();
        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_SUCCESS), record.getStatus());
        Assert.assertEquals(TaskToolNames.SEND_MESSAGE, record.getToolName());
        Assert.assertEquals("Agent \"agent-x\" was stopped (completed); resumed it in the background "
                        + "with your message. You'll be notified when it finishes.",
                record.resolveModelContentText());
        Assert.assertFalse(record.resolveModelContentText().contains("\"status\""));
    }

    private ToolInvocationFinishRecord captureSingleFinish() {
        ArgumentCaptor<ToolInvocationFinishRecord> captor =
                ArgumentCaptor.forClass(ToolInvocationFinishRecord.class);
        verify(recorder, times(1)).finishToolInvocation(captor.capture());
        return captor.getValue();
    }

    private void setUpHarness(RuntimeBackgroundTaskRegistry registry,
                              String toolName,
                              Supplier<ToolResultPayload> payloadSupplier) {
        recorder = mock(AgentExecutionRecorder.class);
        AgentRunState runState = AgentRunState.builder().runId(42L).build();
        runState.bindToolInvocationIds(Map.of(TOOL_CALL_ID, TOOL_INVOCATION_ID));
        context = AgentContext.builder()
                .requestId("req-bg-ledger")
                .sessionId("session-bg-ledger")
                .executionRecorder(recorder)
                .agentRunState(runState)
                .sessionControl(new SessionControl().withBackgroundTasks(registry))
                .build();
        ToolCollection tools = new ToolCollection();
        tools.setAgentContext(context);
        tools.addTool(new StubTool(toolName, payloadSupplier));

        BaseAgent agent = mock(BaseAgent.class);
        when(agent.getContext()).thenReturn(context);
        when(agent.getPrinter()).thenReturn(new NoopPrinter());
        when(agent.getAvailableTools()).thenReturn(tools);
        when(agent.getName()).thenReturn("react");
        when(agent.getCurrentStep()).thenReturn(1);
        when(agent.buildFinalLlmObservation(any(), any()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        pipeline = new ToolExecutionPipeline(agent);
    }

    private static ToolCall newToolCall(String toolName) {
        return ToolCall.builder()
                .id(TOOL_CALL_ID)
                .type("function")
                .function(ToolCall.Function.builder()
                        .name(toolName)
                        .arguments("{\"description\":\"探索前端\",\"prompt\":\"scan ui\"}")
                        .build())
                .build();
    }

    private static final class StubTool implements BaseTool {
        private final String name;
        private final Supplier<ToolResultPayload> payloadSupplier;

        private StubTool(String name, Supplier<ToolResultPayload> payloadSupplier) {
            this.name = name;
            this.payloadSupplier = payloadSupplier;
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
            return Map.of();
        }

        @Override
        public Object execute(Object input, AgentContext context) {
            return payloadSupplier.get();
        }
    }

    private static final class NoopPrinter implements Printer {
        @Override
        public void send(String messageId, String messageType, Object message, String digitalEmployee, Boolean isFinal) {
        }

        @Override
        public void send(String messageId, String messageType, Object message, Map<String, Object> extraResultMap, String digitalEmployee, Boolean isFinal) {
        }

        @Override
        public void send(String messageType, Object message) {
        }

        @Override
        public void send(String messageType, Object message, String digitalEmployee) {
        }

        @Override
        public void send(String messageId, String messageType, Object message, Boolean isFinal) {
        }

        @Override
        public void sendWithResultMap(String messageId, String messageType, Object message, Map<String, Object> extraResultMap, Boolean isFinal) {
        }

        @Override
        public void sendWithResultMap(String messageType, Object message, Map<String, Object> extraResultMap) {
        }

        @Override
        public void close() {
        }

        @Override
        public void updateAgentType(org.wwz.ai.domain.agent.runtime.enums.AgentType agentType) {
        }
    }
}
