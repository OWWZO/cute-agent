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
import org.wwz.ai.domain.agent.runtime.llm.LlmResponse;

import java.util.List;
import java.util.Optional;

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

    @Test
    public void shouldBeDisabledWithoutCallingModel() {
        CuteUiRepairResult result = service(false).fixWithIntent(BROKEN, List.of(), null);
        Assert.assertEquals(CuteUiRepairResult.DISABLED, result.status());
        Mockito.verifyNoInteractions(completionPort, modelCatalog);
    }

    @Test
    public void shouldReturnSearchReplaceBlocksAndSendJsPrompt() {
        Mockito.when(modelCatalog.resolve(Mockito.anyString())).thenReturn(Optional.of(settings()));
        Mockito.when(completionPort.complete(Mockito.any())).thenReturn(LlmResponse.builder()
                .content("""
                        <<<<<<< SEARCH
                        useEffect(() => {}, []);
                        =======
                        const ready = true;
                        >>>>>>> REPLACE
                        """)
                .build());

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
        Mockito.verify(completionPort).complete(captor.capture());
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
        Mockito.when(completionPort.complete(Mockito.any())).thenReturn(
                LlmResponse.builder().content("无法修复").build());

        CuteUiRepairResult result = service(true).fixWithIntent(BROKEN, List.of(), null);

        Assert.assertEquals(CuteUiRepairResult.INTENT_EMPTY, result.status());
        Assert.assertTrue(result.blocks().isEmpty());
    }

    @Test
    public void shouldReuseCachedRepairForSameRequest() {
        Mockito.when(modelCatalog.resolve(Mockito.anyString())).thenReturn(Optional.of(settings()));
        Mockito.when(completionPort.complete(Mockito.any())).thenReturn(LlmResponse.builder()
                .content("""
                        <<<<<<< SEARCH
                        useEffect(() => {}, []);
                        =======
                        const ready = true;
                        >>>>>>> REPLACE
                        """)
                .build());
        CuteUiAutofixService service = service(true);
        List<CuteUiDiagnostic> diagnostics = List.of(new CuteUiDiagnostic(
                "compile", "banned-api", 1, 24,
                "禁用 API: useEffect", "useEffect(...)", null, "hash"));

        CuteUiRepairResult first = service.fixWithIntent(BROKEN, diagnostics, null);
        CuteUiRepairResult second = service.fixWithIntent(BROKEN, diagnostics, null);

        Assert.assertEquals(first, second);
        Mockito.verify(completionPort, Mockito.times(1)).complete(Mockito.any());
    }

    @Test
    public void shouldReturnErrorWhenModelCallTimesOut() {
        Mockito.when(modelCatalog.resolve(Mockito.anyString())).thenReturn(Optional.of(settings()));
        Mockito.when(completionPort.complete(Mockito.any())).thenAnswer(invocation -> {
            try {
                Thread.sleep(5_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
            return LlmResponse.builder().content("too late").build();
        });
        CuteUiAutofixService service =
                new CuteUiAutofixService(completionPort, modelCatalog, true, 50);

        long startedAt = System.nanoTime();
        CuteUiRepairResult result = service.fixWithIntent(BROKEN, List.of(), null);
        long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000;

        Assert.assertEquals(CuteUiRepairResult.ERROR, result.status());
        Assert.assertTrue(result.message().contains("超时"));
        Assert.assertTrue(elapsedMs < 1_000);
    }
}
