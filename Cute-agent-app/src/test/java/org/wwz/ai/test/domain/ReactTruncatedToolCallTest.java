package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.agent.ReactImplAgent;
import org.wwz.ai.domain.agent.runtime.agent.ToolExecutionOutcome;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall;
import org.wwz.ai.domain.agent.runtime.enums.AgentState;
import org.wwz.ai.domain.agent.runtime.enums.AgentType;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;
import org.wwz.ai.domain.agent.runtime.llm.LLM;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.printer.Printer;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.test.domain.support.CuteRuntimeTestSupport;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 输出被截断时必须表现为一次普通的工具失败，而不是「模型主动结束」。
 */
public class ReactTruncatedToolCallTest {

    @Test
    public void truncatedToolCallBecomesToolErrorObservation() {
        RecordingAgent agent = new RecordingAgent(newContext("trunc-tool"));

        ReflectionTestUtils.invokeMethod(agent, "applyOutputTruncation", truncatedResponse());
        String actResult = agent.act();

        Assert.assertNotEquals("截断不能直接 FINISHED", AgentState.FINISHED, agent.getState());
        Assert.assertTrue("返回值要带截断说明", actResult.contains("截断"));
        Assert.assertTrue("被截断的工具不能被真正执行", agent.executedIds.isEmpty());

        Message last = agent.getMemory().getLastMessage();
        Assert.assertEquals(RoleType.TOOL, last.getRole());
        Assert.assertTrue(last.getContent().contains("截断"));
    }

    @Test
    public void truncatedAssistantTextDoesNotFinishRun() {
        RecordingAgent agent = new RecordingAgent(newContext("trunc-text"));
        LLM.ToolCallResponse response = LLM.ToolCallResponse.builder()
                .content("我将把数据下载、回测引擎")
                .finishReason("LENGTH")
                .truncated(true)
                .build();

        ReflectionTestUtils.invokeMethod(agent, "applyOutputTruncation", response);
        String actResult = agent.act();

        Assert.assertEquals(AgentState.ERROR, agent.getState());
        Assert.assertTrue(actResult.startsWith("Terminated:"));
        Message last = agent.getMemory().getLastMessage();
        Assert.assertTrue("半截正文必须被可读说明替换", last.getContent().contains("被截断"));
        Assert.assertFalse(last.getContent().contains("回测引擎"));
    }

    @Test
    public void repeatedTruncationStopsInsteadOfLoopingForever() {
        RecordingAgent agent = new RecordingAgent(newContext("trunc-repeat"));

        for (int i = 0; i < 2; i++) {
            ReflectionTestUtils.invokeMethod(agent, "applyOutputTruncation", truncatedResponse());
            agent.act();
            Assert.assertNotEquals("前两次应继续交给模型重试", AgentState.ERROR, agent.getState());
        }

        ReflectionTestUtils.invokeMethod(agent, "applyOutputTruncation", truncatedResponse());
        String third = agent.act();

        Assert.assertEquals(AgentState.ERROR, agent.getState());
        Assert.assertTrue(third.contains("truncated"));
    }

    @Test
    public void pureTextLengthResponseRecoversUntilCompleteAnswer() {
        RecordingAgent agent = new RecordingAgent(newContext("trunc-recovery-success"));
        LLM llm = mock(LLM.class);
        agent.setLlm(llm);
        when(llm.askTool(any(), anyList(), any(), any(), any(), any(),
                anyBoolean(), anyBoolean(), anyInt(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(textLengthResponse("半截一")))
                .thenReturn(CompletableFuture.completedFuture(textLengthResponse("半截二")))
                .thenReturn(CompletableFuture.completedFuture(LLM.ToolCallResponse.builder()
                        .content("完整答案")
                        .finishReason("STOP")
                        .build()));

        Assert.assertTrue(agent.think());
        Assert.assertEquals("完整答案", agent.act());
        verify(llm, times(1)).askTool(any(), anyList(), any(), any(), any(), any(),
                anyBoolean(), anyBoolean(), anyInt(),
                eq(ExecutionLedgerConstants.CALL_KIND_ASK_TOOL));
        verify(llm, times(2)).askTool(any(), anyList(), any(), any(), any(), any(),
                anyBoolean(), anyBoolean(), anyInt(),
                eq(ExecutionLedgerConstants.CALL_KIND_INTERNAL_ASK_TOOL_RECOVERY));
    }

    @Test
    public void pureTextLengthResponseStopsAfterFourRecoveryCalls() {
        RecordingAgent agent = new RecordingAgent(newContext("trunc-recovery-limit"));
        LLM llm = mock(LLM.class);
        agent.setLlm(llm);
        when(llm.askTool(any(), anyList(), any(), any(), any(), any(),
                anyBoolean(), anyBoolean(), anyInt(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(textLengthResponse("仍然截断")));

        Assert.assertTrue(agent.think());
        String actResult = agent.act();
        Assert.assertTrue(actResult.startsWith("Terminated:"));
        Assert.assertEquals(AgentState.ERROR, agent.getState());
        verify(llm, times(1)).askTool(any(), anyList(), any(), any(), any(), any(),
                anyBoolean(), anyBoolean(), anyInt(),
                eq(ExecutionLedgerConstants.CALL_KIND_ASK_TOOL));
        verify(llm, times(4)).askTool(any(), anyList(), any(), any(), any(), any(),
                anyBoolean(), anyBoolean(), anyInt(),
                eq(ExecutionLedgerConstants.CALL_KIND_INTERNAL_ASK_TOOL_RECOVERY));
    }

    private static LLM.ToolCallResponse textLengthResponse(String content) {
        return LLM.ToolCallResponse.builder()
                .content(content)
                .finishReason("LENGTH")
                .build();
    }

    private static LLM.ToolCallResponse truncatedResponse() {
        return LLM.ToolCallResponse.builder()
                .content("我将把数据下载、回测引擎、敏感性网格、图表和 HTML 报告整合为一个可复跑脚本")
                .finishReason("LENGTH")
                .truncated(true)
                .droppedToolNames(List.of("workspace_write"))
                .droppedToolCallId("call_x")
                .droppedArgsLength(25214)
                .build();
    }

    private AgentContext newContext(String sessionId) {
        CuteConfig config = new CuteConfig();
        ReflectionTestUtils.setField(config, "reactMaxSteps", 5);
        ReflectionTestUtils.setField(config, "reactModelName", "mock-model");
        ReflectionTestUtils.setField(config, "llmSettingsMap", Map.of(
                "mock-model",
                LLMSettings.builder()
                        .model("mock-model")
                        .maxTokens(1024)
                        .temperature(0)
                        .baseUrl("http://127.0.0.1")
                        .interfaceUrl("/v1/chat/completions")
                        .functionCallType("function_call")
                        .apiKey("test-key")
                        .maxInputTokens(4096)
                        .build()
        ));

        return AgentContext.builder()
                .requestId("req-trunc")
                .sessionId(sessionId)
                .query("q")
                .isStream(Boolean.FALSE)
                .toolCollection(new ToolCollection())
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config))
                .printer(new NoopPrinter())
                .build();
    }

    /** 记录哪些工具真正被执行过；截断的合成调用不应该出现在这里。 */
    private static final class RecordingAgent extends ReactImplAgent {
        private final List<String> executedIds = new ArrayList<>();

        private RecordingAgent(AgentContext context) {
            super(context);
        }

        @Override
        protected Map<String, ToolExecutionOutcome> executeToolOutcomes(List<ToolCall> commands) {
            commands.forEach(command -> executedIds.add(command.getId()));
            return Map.of();
        }
    }

    private static final class NoopPrinter implements Printer {
        @Override
        public void send(String messageId, String messageType, Object message, String digitalEmployee, Boolean isFinal) {
        }

        @Override
        public void send(String messageId, String messageType, Object message, Map<String, Object> extraResultMap,
                         String digitalEmployee, Boolean isFinal) {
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
        public void sendWithResultMap(String messageId, String messageType, Object message,
                                      Map<String, Object> extraResultMap, Boolean isFinal) {
        }

        @Override
        public void sendWithResultMap(String messageType, Object message, Map<String, Object> extraResultMap) {
        }

        @Override
        public void close() {
        }

        @Override
        public void updateAgentType(AgentType agentType) {
        }
    }
}
