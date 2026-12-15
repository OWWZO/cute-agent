package org.wwz.ai.test.domain.agent;

import org.junit.Assert;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.CuteLlmDependencies;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.agent.ReactImplAgent;
import org.wwz.ai.domain.agent.runtime.cancel.RunCancellation;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.enums.AgentState;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;
import org.wwz.ai.domain.agent.runtime.llm.LLM;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.llm.LlmCompletionPort;
import org.wwz.ai.domain.agent.runtime.llm.StreamResponseHandler;
import org.wwz.ai.domain.agent.runtime.printer.Printer;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 空 LLM 响应不能被当成“模型主动结束”，否则用户会看到空终答。
 */
public class ReactEmptyCompletionTest {

    @Test
    public void emptyCompletionIsRetriedBeforeFinishing() {
        ReactImplAgent agent = new ReactImplAgent(newContext("empty-retry"));
        LLM llm = mock(LLM.class);
        agent.setLlm(llm);
        when(llm.askTool(any(), anyList(), any(), any(), any(), any(),
                anyBoolean(), anyBoolean(), anyInt(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(emptyResponse()))
                .thenReturn(CompletableFuture.completedFuture(answer("最终答案")));

        Assert.assertTrue(agent.think());
        Assert.assertEquals("最终答案", agent.act());
        Assert.assertEquals(AgentState.FINISHED, agent.getState());
        verify(llm, times(2)).askTool(
                any(), anyList(), any(), any(), any(), any(),
                anyBoolean(), anyBoolean(), anyInt(), anyString());
    }

    @Test
    public void repeatedEmptyCompletionFailsExplicitly() {
        ReactImplAgent agent = new ReactImplAgent(newContext("empty-exhausted"));
        LLM llm = mock(LLM.class);
        agent.setLlm(llm);
        when(llm.askTool(any(), anyList(), any(), any(), any(), any(),
                anyBoolean(), anyBoolean(), anyInt(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(emptyResponse()));

        Assert.assertFalse(agent.think());
        Assert.assertEquals(AgentState.ERROR, agent.getState());
        Assert.assertFalse(
                org.apache.commons.lang3.StringUtils.isBlank(agent.getThinkFailureReason()));
        Message last = agent.getMemory().getLastMessage();
        Assert.assertNotNull(last);
        Assert.assertEquals(RoleType.ASSISTANT, last.getRole());
        Assert.assertFalse(
                org.apache.commons.lang3.StringUtils.isBlank(last.getContent()));
        verify(llm, times(3)).askTool(
                any(), anyList(), any(), any(), any(), any(),
                anyBoolean(), anyBoolean(), anyInt(), anyString());
    }

    @Test
    public void actCannotFinishWithAnEmptyAssistantMessage() {
        ReactImplAgent agent = new ReactImplAgent(newContext("empty-act"));

        String result = agent.act();

        Assert.assertEquals(AgentState.ERROR, agent.getState());
        Assert.assertFalse(
                org.apache.commons.lang3.StringUtils.isBlank(result));
        Assert.assertFalse(
                org.apache.commons.lang3.StringUtils.isBlank(agent.getThinkFailureReason()));
        Message last = agent.getMemory().getLastMessage();
        Assert.assertNotNull(last);
        Assert.assertEquals(RoleType.ASSISTANT, last.getRole());
        Assert.assertFalse(
                org.apache.commons.lang3.StringUtils.isBlank(last.getContent()));
    }

    @Test
    public void cancelledRunDoesNotRetryEmptyCompletion() {
        AgentContext context = newContext("empty-cancelled");
        RunCancellation cancellation = new RunCancellation();
        context.control().withCancellation(cancellation);
        ReactImplAgent agent = new ReactImplAgent(context);
        LLM llm = mock(LLM.class);
        agent.setLlm(llm);
        when(llm.askTool(any(), anyList(), any(), any(), any(), any(),
                anyBoolean(), anyBoolean(), anyInt(), anyString()))
                .thenAnswer(invocation -> {
                    cancellation.cancel(RunCancellation.REASON_USER_STOP);
                    return CompletableFuture.completedFuture(emptyResponse());
                });

        Assert.assertFalse(agent.think());
        Assert.assertNotEquals(AgentState.ERROR, agent.getState());
        verify(llm, times(1)).askTool(
                any(), anyList(), any(), any(), any(), any(),
                anyBoolean(), anyBoolean(), anyInt(), anyString());
    }

    @Test
    public void emptyRecoveryAnswerIsRetried() {
        ReactImplAgent agent = new ReactImplAgent(newContext("empty-recovery"));
        LLM llm = mock(LLM.class);
        agent.setLlm(llm);
        when(llm.ask(any(), anyList(), anyList(), anyBoolean(), anyBoolean(), anyDouble(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(""))
                .thenReturn(CompletableFuture.completedFuture("恢复后的终答"));

        String recovered = agent.recoverEmptyFinalAnswer();

        Assert.assertEquals("恢复后的终答", recovered);
        Assert.assertEquals(AgentState.FINISHED, agent.getState());
        verify(llm, times(2)).ask(
                any(), anyList(), anyList(), anyBoolean(), anyBoolean(), anyDouble(), anyString());
    }

    @Test
    public void emptyRecoveryAnswerFailsExplicitly() {
        ReactImplAgent agent = new ReactImplAgent(newContext("empty-recovery-exhausted"));
        LLM llm = mock(LLM.class);
        agent.setLlm(llm);
        when(llm.ask(any(), anyList(), anyList(), anyBoolean(), anyBoolean(), anyDouble(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(""));

        String recovered = agent.recoverEmptyFinalAnswer();

        Assert.assertFalse(org.apache.commons.lang3.StringUtils.isBlank(recovered));
        Assert.assertEquals(AgentState.ERROR, agent.getState());
        Assert.assertFalse(
                org.apache.commons.lang3.StringUtils.isBlank(agent.getThinkFailureReason()));
        verify(llm, times(3)).ask(
                any(), anyList(), anyList(), anyBoolean(), anyBoolean(), anyDouble(), anyString());
    }

    private static LLM.ToolCallResponse emptyResponse() {
        return LLM.ToolCallResponse.builder().build();
    }

    private static LLM.ToolCallResponse answer(String content) {
        return LLM.ToolCallResponse.builder()
                .content(content)
                .finishReason("STOP")
                .build();
    }

    private static AgentContext newContext(String sessionId) {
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
        CuteRuntimeDependencies dependencies = CuteRuntimeDependencies.builder()
                .cuteConfig(config)
                .llmDependencies(CuteLlmDependencies.builder()
                        .completionPort(mock(LlmCompletionPort.class))
                        .streamResponseHandler(new StreamResponseHandler())
                        .build())
                .build();

        return AgentContext.builder()
                .requestId("req-empty-" + sessionId)
                .sessionId(sessionId)
                .query("q")
                .isStream(false)
                .toolCollection(new ToolCollection())
                .runtimeDependencies(dependencies)
                .printer(mock(Printer.class))
                .build();
    }
}
