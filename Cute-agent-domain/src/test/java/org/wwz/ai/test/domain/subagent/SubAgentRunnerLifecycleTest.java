package org.wwz.ai.test.domain.subagent;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.domain.agent.adapter.port.SubAgentSessionStreamPort;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.ledger.AgentExecutionRecorder;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.memory.SessionWorkingMemoryService;
import org.wwz.ai.domain.agent.runtime.CuteLlmDependencies;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.cancel.RunCancellation;
import org.wwz.ai.domain.agent.runtime.enums.AgentType;
import org.wwz.ai.domain.agent.runtime.llm.LlmCompletionPort;
import org.wwz.ai.domain.agent.runtime.llm.LlmStreamEvent;
import org.wwz.ai.domain.agent.runtime.llm.StreamResponseHandler;
import org.wwz.ai.domain.agent.runtime.printer.Printer;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRegistry;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentResult;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRunner;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionAgentMailboxHub;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;

import java.util.Map;
import java.util.function.Consumer;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 子 Agent run 生命周期：resume 早退也要结算账本；取消后不能返回 COMPLETED。
 */
public class SubAgentRunnerLifecycleTest {

    private static final String PARENT_SESSION = "sess-parent";
    private static final String AGENT_ID = "agentlifecycle01";

    @Test
    public void resumeRejectedWhileRunningStillFinishesChildRunAndKeepsMailbox() {
        AgentExecutionRecorder recorder = mock(AgentExecutionRecorder.class);
        when(recorder.createRun(any())).thenReturn(7L);
        AgentContext parent = parentContext(recorder, null);
        SubAgentRunner runner = new SubAgentRunner(new SubAgentRegistry());
        runner.setSessionWorkingMemoryService(mock(SessionWorkingMemoryService.class));
        SessionAgentMailboxHub.markActive(PARENT_SESSION, AGENT_ID, true);
        try {
            SubAgentResult result = runner.run(parent, "desc", "prompt",
                    SubAgentRegistry.TYPE_GENERAL_PURPOSE, AGENT_ID);

            Assert.assertEquals(SubAgentResult.STATUS_WAITING, result.getStatus());
            Assert.assertTrue(result.getErrorMsg().contains("正在启动或收尾"));
            ArgumentCaptor<DialogueRunFinishRecord> captor =
                    ArgumentCaptor.forClass(DialogueRunFinishRecord.class);
            verify(recorder).finishRun(captor.capture());
            Assert.assertEquals(Long.valueOf(7L), captor.getValue().getRunId());
            Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_SUCCESS),
                    captor.getValue().getStatus());
            Assert.assertTrue("resume 早退不能清掉另一个运行实例的邮箱",
                    SessionAgentMailboxHub.isActive(PARENT_SESSION, AGENT_ID));
        } finally {
            SessionAgentMailboxHub.markActive(PARENT_SESSION, AGENT_ID, false);
        }
    }

    @Test
    public void cancelledRunReturnsFailedInsteadOfCompleted() {
        AgentExecutionRecorder recorder = mock(AgentExecutionRecorder.class);
        when(recorder.createRun(any())).thenReturn(8L);
        RunCancellation userStop = new RunCancellation();
        AgentContext parent = parentContext(recorder, userStop);
        userStop.cancel("user_stop");
        SubAgentRunner runner = new SubAgentRunner(new SubAgentRegistry());

        SubAgentResult result = runner.run(parent, "desc", "prompt",
                SubAgentRegistry.TYPE_GENERAL_PURPOSE);

        Assert.assertEquals(SubAgentResult.STATUS_FAILED, result.getStatus());
        Assert.assertTrue(result.getErrorMsg().contains("停止"));
        verify(recorder, never()).finishRun(any());
    }

    @Test
    public void cancelledRunUsesCanonicalStopSummaryAndReturnsStopped() {
        AgentExecutionRecorder recorder = mock(AgentExecutionRecorder.class);
        when(recorder.createRun(any())).thenReturn(9L);
        RunCancellation userStop = new RunCancellation();
        RecordingPrinter childPrinter = new RecordingPrinter();
        LlmCompletionPort completionPort = mock(LlmCompletionPort.class);
        when(completionPort.stream(any())).thenAnswer(invocation -> new LlmCompletionPort.StreamCall() {
            @Override
            public void subscribe(Consumer<LlmStreamEvent> onEvent,
                                  Consumer<Throwable> onError,
                                  Runnable onComplete) {
                onEvent.accept(LlmStreamEvent.builder().content("模型返回的部分内容").build());
                userStop.cancel(RunCancellation.REASON_USER_STOP);
                onComplete.run();
            }

            @Override
            public void cancel() {
            }
        });
        AgentContext parent = parentContext(
                recorder,
                userStop,
                completionPort,
                new RecordingStreamPort(childPrinter)
        );
        SubAgentRunner runner = new SubAgentRunner(new SubAgentRegistry());
        runner.setSessionWorkingMemoryService(mock(SessionWorkingMemoryService.class));

        SubAgentResult result = runner.run(
                parent,
                "desc",
                "prompt",
                SubAgentRegistry.TYPE_GENERAL_PURPOSE,
                null,
                null,
                "agentlifecycle02",
                "parent-tool-1"
        );

        Assert.assertEquals(SubAgentResult.STATUS_STOPPED, result.getStatus());
        Assert.assertEquals(ExecutionLedgerConstants.STOPPED_USER_FACING_SUMMARY, result.getContent());
        Assert.assertEquals("PARENT_CANCELLED", result.getErrorCode());
        Assert.assertFalse(result.getContent().contains("SendMessage"));
        Assert.assertFalse(result.getContent().contains("Terminated:"));

        Map<String, Object> resultPayload = childPrinter.lastResultPayload();
        Assert.assertNotNull("停止时仍必须给子会话发一条结果事件", resultPayload);
        Assert.assertEquals(ExecutionLedgerConstants.STOPPED_USER_FACING_SUMMARY,
                resultPayload.get("taskSummary"));

        ArgumentCaptor<DialogueRunFinishRecord> captor =
                ArgumentCaptor.forClass(DialogueRunFinishRecord.class);
        verify(recorder).finishRun(captor.capture());
        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_STOPPED),
                captor.getValue().getStatus());
        Assert.assertEquals(ExecutionLedgerConstants.STOPPED_USER_FACING_SUMMARY,
                captor.getValue().getFinalSummaryText());
        Assert.assertEquals("PARENT_CANCELLED", captor.getValue().getErrorCode());
    }

    private static AgentContext parentContext(AgentExecutionRecorder recorder, RunCancellation token) {
        return parentContext(recorder, token, mock(LlmCompletionPort.class), null);
    }

    private static AgentContext parentContext(AgentExecutionRecorder recorder,
                                              RunCancellation token,
                                              LlmCompletionPort completionPort,
                                              SubAgentSessionStreamPort streamPort) {
        CuteConfig config = new CuteConfig();
        ReflectionTestUtils.setField(config, "reactMaxSteps", 5);
        ReflectionTestUtils.setField(config, "maxObserve", "0");
        if (streamPort != null) {
            ReflectionTestUtils.setField(config, "subagentIsolatedSession", true);
        }
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("llm.default.base_url", "https://test.local");
        CuteLlmDependencies llmDependencies = CuteLlmDependencies.builder()
                .completionPort(completionPort)
                .streamResponseHandler(new StreamResponseHandler())
                .build();
        CuteRuntimeDependencies dependencies = CuteRuntimeDependencies.builder()
                .cuteConfig(config)
                .environment(environment)
                .llmDependencies(llmDependencies)
                .subAgentSessionStreamPort(streamPort)
                .build();
        AgentContext context = AgentContext.builder()
                .requestId("req-parent")
                .sessionId(PARENT_SESSION)
                .query("parent query")
                .model("test-model")
                .executionRecorder(recorder)
                .toolCollection(new ToolCollection())
                .runtimeDependencies(dependencies)
                .build();
        if (token != null) {
            context.control().bindCancellation(token);
        }
        return context;
    }

    private static final class RecordingStreamPort implements SubAgentSessionStreamPort {
        private final RecordingPrinter childPrinter;

        private RecordingStreamPort(RecordingPrinter childPrinter) {
            this.childPrinter = childPrinter;
        }

        @Override
        public Printer openChildSessionStream(String childSessionId,
                                              String userId,
                                              String requestId,
                                              String queryText,
                                              Integer agentType) {
            return childPrinter;
        }

        @Override
        public void closeChildSessionStream(String childSessionId, Printer printer) {
        }
    }

    private static final class RecordingPrinter implements Printer {
        private Map<String, Object> lastResultPayload;

        private void record(String messageType, Object message) {
            if ("result".equals(messageType) && message instanceof Map<?, ?> map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> payload = (Map<String, Object>) map;
                lastResultPayload = payload;
            }
        }

        private Map<String, Object> lastResultPayload() {
            return lastResultPayload;
        }

        @Override
        public void send(String messageId, String messageType, Object message,
                         String digitalEmployee, Boolean isFinal) {
            record(messageType, message);
        }

        @Override
        public void send(String messageId, String messageType, Object message,
                         Map<String, Object> extraResultMap, String digitalEmployee, Boolean isFinal) {
            record(messageType, message);
        }

        @Override
        public void close() {
        }

        @Override
        public void updateAgentType(AgentType agentType) {
        }
    }
}
