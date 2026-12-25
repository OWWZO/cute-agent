package org.wwz.ai.test.domain.cuteui;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.runtime.cuteui.CuteUiAutofixService;
import org.wwz.ai.domain.agent.runtime.cuteui.CuteUiDiagnostic;
import org.wwz.ai.domain.agent.runtime.cuteui.CuteUiRepairResult;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.llm.LlmCompletionPort;
import org.wwz.ai.domain.agent.runtime.llm.LlmModelCatalog;
import org.wwz.ai.domain.agent.runtime.llm.LlmRequest;
import org.wwz.ai.domain.agent.runtime.llm.LlmStreamEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

public class CuteUiIntentRepairTest {

    private static final String BROKEN = "function Block() { useEffect(() => {}, []); return <Stack />; }";

    private LlmCompletionPort completionPort;
    private LlmModelCatalog modelCatalog;

    @Before
    public void setUp() {
        completionPort = Mockito.mock(LlmCompletionPort.class);
        modelCatalog = Mockito.mock(LlmModelCatalog.class);
    }

    private CuteUiAutofixService service(boolean enabled) {
        return new CuteUiAutofixService(completionPort, modelCatalog, enabled);
    }

    private static LLMSettings settings() {
        return LLMSettings.builder()
                .model("test-model")
                .baseUrl("https://llm.example")
                .apiKey("sk-test")
                .interfaceUrl("/chat/completions")
                .maxTokens(16384)
                .temperature(0.0)
                .functionCallType("function_call")
                .build();
    }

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
    public void shouldBeDisabledWithoutCallingModel() {
        CuteUiRepairResult result = service(false).fixWithIntent(BROKEN, List.of(), null);
        Assert.assertEquals(CuteUiRepairResult.DISABLED, result.status());
        Mockito.verifyNoInteractions(completionPort, modelCatalog);
    }

    @Test
    public void shouldReturnSearchReplaceBlocksAndSendJsPrompt() {
        Mockito.when(modelCatalog.resolve(Mockito.anyString())).thenReturn(Optional.of(settings()));
        Mockito.when(completionPort.stream(Mockito.any())).thenReturn(streamCall(
                "<<<<<<< SEARCH\n",
                "useEffect(() => {}, []);\n",
                "=======\n",
                "const ready = true;\n",
                ">>>>>>> REPLACE\n"));

        CuteUiRepairResult result = service(true).fixWithIntent(
                BROKEN,
                List.of(new CuteUiDiagnostic(
                        "compile", "banned-api", 1, 24,
                        "禁用 API: useEffect", "useEffect(...)", null, "hash")),
                "上一轮 SEARCH 不唯一");

        Assert.assertEquals(CuteUiRepairResult.INTENT_OK, result.status());
        Assert.assertEquals(1, result.blocks().size());
        Assert.assertEquals("useEffect(() => {}, []);", result.blocks().get(0).searchText());
        Assert.assertEquals("const ready = true;", result.blocks().get(0).replaceText());

        ArgumentCaptor<LlmRequest> captor = ArgumentCaptor.forClass(LlmRequest.class);
        Mockito.verify(completionPort).stream(captor.capture());
        Mockito.verify(completionPort, Mockito.never()).complete(Mockito.any());
        LlmRequest request = captor.getValue();
        Assert.assertEquals(0.0, request.getTemperature(), 1e-9);
        Assert.assertTrue(request.getMessages().get(0).getContent().contains("cute-ui"));
        String user = request.getMessages().get(1).getContent();
        Assert.assertTrue(user.contains("banned-api"));
        Assert.assertTrue(user.contains("useEffect"));
        Assert.assertTrue(user.contains("上一轮 SEARCH 不唯一"));
        Assert.assertTrue(user.contains(BROKEN));
    }

    @Test
    public void shouldDegradeWhenModelReturnsNoBlocks() {
        Mockito.when(modelCatalog.resolve(Mockito.anyString())).thenReturn(Optional.of(settings()));
        Mockito.when(completionPort.stream(Mockito.any())).thenReturn(streamCall("无法修复"));

        CuteUiRepairResult result = service(true).fixWithIntent(BROKEN, List.of(), null);

        Assert.assertEquals(CuteUiRepairResult.INTENT_EMPTY, result.status());
        Assert.assertTrue(result.blocks().isEmpty());
    }

    @Test
    public void shouldParseMoreThanThreeBlocksAndNotPromptForATruncatedPatchList() {
        Mockito.when(modelCatalog.resolve(Mockito.anyString())).thenReturn(Optional.of(settings()));
        Mockito.when(completionPort.stream(Mockito.any())).thenReturn(streamCall("""
                <<<<<<< SEARCH
                a
                =======
                A
                >>>>>>> REPLACE
                <<<<<<< SEARCH
                b
                =======
                B
                >>>>>>> REPLACE
                <<<<<<< SEARCH
                c
                =======
                C
                >>>>>>> REPLACE
                <<<<<<< SEARCH
                d
                =======
                D
                >>>>>>> REPLACE
                <<<<<<< SEARCH
                e
                =======
                E
                >>>>>>> REPLACE
                """));

        CuteUiRepairResult result = service(true).fixWithIntent(BROKEN, List.of(), null);

        Assert.assertEquals(CuteUiRepairResult.INTENT_OK, result.status());
        Assert.assertEquals(5, result.blocks().size());
        Assert.assertEquals("e", result.blocks().get(4).searchText());
        ArgumentCaptor<LlmRequest> captor = ArgumentCaptor.forClass(LlmRequest.class);
        Mockito.verify(completionPort).stream(captor.capture());
        Assert.assertFalse(captor.getValue().getMessages().get(1).getContent().contains("最多 3"));
        Mockito.verify(completionPort, Mockito.never()).complete(Mockito.any());
    }

    @Test
    public void shouldReuseCachedRepairForSameRequest() {
        Mockito.when(modelCatalog.resolve(Mockito.anyString())).thenReturn(Optional.of(settings()));
        Mockito.when(completionPort.stream(Mockito.any())).thenReturn(streamCall("""
                <<<<<<< SEARCH
                useEffect(() => {}, []);
                =======
                const ready = true;
                >>>>>>> REPLACE
                """));
        CuteUiAutofixService service = service(true);
        List<CuteUiDiagnostic> diagnostics = List.of(new CuteUiDiagnostic(
                "compile", "banned-api", 1, 24,
                "禁用 API: useEffect", "useEffect(...)", null, "hash"));

        CuteUiRepairResult first = service.fixWithIntent(BROKEN, diagnostics, null);
        CuteUiRepairResult second = service.fixWithIntent(BROKEN, diagnostics, null);

        Assert.assertEquals(first, second);
        Mockito.verify(completionPort, Mockito.times(1)).stream(Mockito.any());
        Mockito.verify(completionPort, Mockito.never()).complete(Mockito.any());
    }

    @Test
    public void shouldReturnErrorWhenModelCallTimesOut() {
        Mockito.when(modelCatalog.resolve(Mockito.anyString())).thenReturn(Optional.of(settings()));
        AtomicBoolean cancelled = new AtomicBoolean();
        Mockito.when(completionPort.stream(Mockito.any())).thenReturn(new LlmCompletionPort.StreamCall() {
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
        CuteUiAutofixService service =
                new CuteUiAutofixService(completionPort, modelCatalog, true, 50);

        long startedAt = System.nanoTime();
        CuteUiRepairResult result = service.fixWithIntent(BROKEN, List.of(), null);
        long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000;

        Assert.assertEquals(CuteUiRepairResult.ERROR, result.status());
        Assert.assertTrue(result.message().contains("超时"));
        Assert.assertTrue(elapsedMs < 1_000);
        Assert.assertTrue("超时必须取消底层流", cancelled.get());
        Mockito.verify(completionPort, Mockito.never()).complete(Mockito.any());
    }

    @Test
    public void shouldShareOneInFlightRepairForTheSameRequest() throws Exception {
        Mockito.when(modelCatalog.resolve(Mockito.anyString())).thenReturn(Optional.of(settings()));
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        Mockito.when(completionPort.stream(Mockito.any())).thenAnswer(invocation -> {
            calls.incrementAndGet();
            return new LlmCompletionPort.StreamCall() {
                @Override
                public void subscribe(Consumer<LlmStreamEvent> onEvent,
                                      Consumer<Throwable> onError,
                                      Runnable onComplete) {
                    entered.countDown();
                    try {
                        release.await(2, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        onError.accept(e);
                        return;
                    }
                    onEvent.accept(LlmStreamEvent.builder()
                            .content("""
                                    <<<<<<< SEARCH
                                    useEffect(() => {}, []);
                                    =======
                                    const ready = true;
                                    >>>>>>> REPLACE
                                    """)
                            .build());
                    onComplete.run();
                }

                @Override
                public void cancel() {
                }
            };
        });
        CuteUiAutofixService service = service(true);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<CuteUiRepairResult> first =
                    pool.submit(() -> service.fixWithIntent(BROKEN, List.of(), null));
            Assert.assertTrue(entered.await(2, TimeUnit.SECONDS));
            Future<CuteUiRepairResult> second =
                    pool.submit(() -> service.fixWithIntent(BROKEN, List.of(), null));
            Thread.sleep(150);
            release.countDown();

            Assert.assertEquals(CuteUiRepairResult.INTENT_OK,
                    first.get(3, TimeUnit.SECONDS).status());
            Assert.assertEquals(CuteUiRepairResult.INTENT_OK,
                    second.get(3, TimeUnit.SECONDS).status());
            Assert.assertEquals(1, calls.get());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    public void shouldCapConcurrentDistinctRepairCalls() throws Exception {
        Mockito.when(modelCatalog.resolve(Mockito.anyString())).thenReturn(Optional.of(settings()));
        CountDownLatch fourStarted = new CountDownLatch(4);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();
        Mockito.when(completionPort.stream(Mockito.any())).thenAnswer(invocation -> {
            return new LlmCompletionPort.StreamCall() {
                @Override
                public void subscribe(Consumer<LlmStreamEvent> onEvent,
                                      Consumer<Throwable> onError,
                                      Runnable onComplete) {
                    int now = active.incrementAndGet();
                    maxActive.accumulateAndGet(now, Math::max);
                    fourStarted.countDown();
                    try {
                        release.await(2, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        onError.accept(e);
                        active.decrementAndGet();
                        return;
                    }
                    onEvent.accept(LlmStreamEvent.builder()
                            .content("""
                                    <<<<<<< SEARCH
                                    useEffect(() => {}, []);
                                    =======
                                    const ready = true;
                                    >>>>>>> REPLACE
                                    """)
                            .build());
                    active.decrementAndGet();
                    onComplete.run();
                }

                @Override
                public void cancel() {
                }
            };
        });
        CuteUiAutofixService service = service(true);
        ExecutorService pool = Executors.newFixedThreadPool(5);
        try {
            List<Future<CuteUiRepairResult>> futures = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                String source = BROKEN + "\n// " + i;
                futures.add(pool.submit(() -> service.fixWithIntent(source, List.of(), null)));
            }
            Assert.assertTrue(fourStarted.await(2, TimeUnit.SECONDS));

            CuteUiRepairResult fifth =
                    service.fixWithIntent(BROKEN + "\n// fifth", List.of(), null);
            Assert.assertEquals(CuteUiRepairResult.ERROR, fifth.status());
            Assert.assertTrue(fifth.message().contains("繁忙"));
            Assert.assertEquals(4, maxActive.get());
            release.countDown();
            for (Future<CuteUiRepairResult> future : futures) {
                Assert.assertEquals(CuteUiRepairResult.INTENT_OK,
                        future.get(3, TimeUnit.SECONDS).status());
            }
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }
}
