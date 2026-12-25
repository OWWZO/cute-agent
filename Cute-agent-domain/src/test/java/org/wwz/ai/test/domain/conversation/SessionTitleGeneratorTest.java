package org.wwz.ai.test.domain.conversation;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.conversation.SessionTitleGenerator;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.llm.LlmCompletionPort;
import org.wwz.ai.domain.agent.runtime.llm.LlmModelCatalog;
import org.wwz.ai.domain.agent.runtime.llm.LlmRequest;
import org.wwz.ai.domain.agent.runtime.llm.LlmStreamEvent;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 标题生成器：模型解析顺序、标题预算与失败静默。
 */
public class SessionTitleGeneratorTest {

    private final LlmCompletionPort completionPort = Mockito.mock(LlmCompletionPort.class);
    private final LlmModelCatalog modelCatalog = Mockito.mock(LlmModelCatalog.class);
    private final SessionTitleGenerator generator =
            new SessionTitleGenerator(completionPort, modelCatalog);

    private static LlmCompletionPort.StreamCall streamCall(String... chunks) {
        return new LlmCompletionPort.StreamCall() {
            @Override
            public void subscribe(Consumer<LlmStreamEvent> onEvent,
                                  Consumer<Throwable> onError,
                                  Runnable onComplete) {
                for (String chunk : chunks) {
                    onEvent.accept(LlmStreamEvent.builder().content(chunk).build());
                }
                onComplete.run();
            }

            @Override
            public void cancel() {
            }
        };
    }

    @Test
    public void usesReasoningSafeBudgetAndZeroTemperature() {
        Mockito.when(modelCatalog.resolve("default")).thenReturn(Optional.of(settings("title-model")));
        Mockito.when(completionPort.stream(Mockito.any()))
                .thenReturn(streamCall("{\"title\":", "\"订单接口超时排查\"}"));

        Optional<String> title = generator.generate(
                "帮我分析一下这个订单接口为什么超时", null, "", 1200, 40, 2000);

        Assert.assertEquals(Optional.of("订单接口超时排查"), title);
        ArgumentCaptor<LlmRequest> captor = ArgumentCaptor.forClass(LlmRequest.class);
        Mockito.verify(completionPort).stream(captor.capture());
        Mockito.verify(completionPort, Mockito.never()).complete(Mockito.any());
        LlmRequest request = captor.getValue();
        Assert.assertEquals("title-model", request.getModel());
        Assert.assertEquals(8192, request.getSettings().getMaxTokens());
        Assert.assertNull(request.getSettings().getReasoningEffort());
        Assert.assertEquals(Double.valueOf(0.0), request.getTemperature());
        Assert.assertTrue(request.getTools() == null || request.getTools().isEmpty());
    }

    @Test
    public void fallsBackFromPreferredToSessionModel() {
        Mockito.when(modelCatalog.resolve("missing")).thenReturn(Optional.empty());
        Mockito.when(modelCatalog.resolve("session-model"))
                .thenReturn(Optional.of(settings("resolved-session-model")));
        Mockito.when(completionPort.stream(Mockito.any()))
                .thenReturn(streamCall("{\"title\":\"订单接口排查\"}"));

        Optional<String> title = generator.generate(
                "帮我分析一下这个订单接口为什么超时", "session-model", "missing", 1200, 40, 2000);

        Assert.assertEquals(Optional.of("订单接口排查"), title);
        Mockito.verify(modelCatalog).resolve("missing");
        Mockito.verify(modelCatalog).resolve("session-model");
    }

    @Test
    public void returnsEmptyInsteadOfThrowingOnModelFailure() {
        Mockito.when(modelCatalog.resolve(Mockito.anyString()))
                .thenReturn(Optional.of(settings("title-model")));
        Mockito.when(completionPort.stream(Mockito.any()))
                .thenReturn(new LlmCompletionPort.StreamCall() {
                    @Override
                    public void subscribe(Consumer<LlmStreamEvent> onEvent,
                                          Consumer<Throwable> onError,
                                          Runnable onComplete) {
                        onError.accept(new IllegalStateException("provider down"));
                    }

                    @Override
                    public void cancel() {
                    }
                });

        Assert.assertTrue(generator.generate(
                "帮我分析一下这个订单接口为什么超时", null, "", 1200, 40, 2000).isEmpty());
    }

    @Test
    public void returnsEmptyOnBlankResponse() {
        Mockito.when(modelCatalog.resolve("default")).thenReturn(Optional.of(settings("title-model")));
        Mockito.when(completionPort.stream(Mockito.any())).thenReturn(streamCall(" "));

        Assert.assertTrue(generator.generate(
                "帮我分析一下这个订单接口为什么超时", null, "", 1200, 40, 2000).isEmpty());
    }

    @Test
    public void respectsSmallerModelOutputLimit() {
        Mockito.when(modelCatalog.resolve("default")).thenReturn(
                Optional.of(settings("title-model").toBuilder().maxTokens(2048).build()));
        Mockito.when(completionPort.stream(Mockito.any()))
                .thenReturn(streamCall("{\"title\":\"订单接口排查\"}"));

        generator.generate("帮我分析一下这个订单接口为什么超时", null, "", 1200, 40, 2000);

        ArgumentCaptor<LlmRequest> captor = ArgumentCaptor.forClass(LlmRequest.class);
        Mockito.verify(completionPort).stream(captor.capture());
        Mockito.verify(completionPort, Mockito.never()).complete(Mockito.any());
        Assert.assertEquals(2048, captor.getValue().getSettings().getMaxTokens());
    }

    @Test
    public void cancelsStreamWhenTimedOut() {
        Mockito.when(modelCatalog.resolve("default")).thenReturn(Optional.of(settings("title-model")));
        AtomicBoolean cancelled = new AtomicBoolean();
        Mockito.when(completionPort.stream(Mockito.any()))
                .thenReturn(new LlmCompletionPort.StreamCall() {
                    @Override
                    public void subscribe(Consumer<LlmStreamEvent> onEvent,
                                          Consumer<Throwable> onError,
                                          Runnable onComplete) {
                    }

                    @Override
                    public void cancel() {
                        cancelled.set(true);
                    }
                });

        Assert.assertTrue(generator.generate(
                "帮我分析一下这个订单接口为什么超时", null, "", 1200, 40, 50).isEmpty());
        Assert.assertTrue(cancelled.get());
        Mockito.verify(completionPort, Mockito.never()).complete(Mockito.any());
    }

    @Test
    public void skipsBlankQueryWithoutCallingModel() {
        Assert.assertTrue(generator.generate("   ", null, "", 1200, 40, 2000).isEmpty());
        Mockito.verifyNoInteractions(completionPort);
    }

    private LLMSettings settings(String model) {
        return LLMSettings.builder()
                .model(model)
                .maxTokens(100_000)
                .reasoningEffort("high")
                .build();
    }
}
