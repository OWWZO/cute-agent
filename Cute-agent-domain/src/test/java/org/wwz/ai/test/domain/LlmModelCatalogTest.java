package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.springframework.core.env.Environment;
import org.wwz.ai.domain.agent.adapter.repository.ILlmModelConfigRepository;
import org.wwz.ai.domain.agent.runtime.CuteLlmDependencies;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.llm.ApiMode;
import org.wwz.ai.domain.agent.runtime.llm.LlmModelBinding;
import org.wwz.ai.domain.agent.runtime.llm.LlmModelCatalog;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;

import java.util.List;
import java.util.Optional;

public class LlmModelCatalogTest {

    private static final LlmModelBinding GROK = LlmModelBinding.builder()
            .modelId("m-grok")
            .modelName("grok-4.5")
            .apiId("api-1")
            .baseUrl("https://example.com/v1")
            .apiKey("sk-test")
            .apiMode(ApiMode.CHAT_COMPLETIONS.value())
            .completionsPath("/chat/completions")
            .contextWindow(1_000_000)
            .build();

    private static final LlmModelBinding GPT = LlmModelBinding.builder()
            .modelId("m-gpt")
            .modelName("gpt-4o")
            .apiId("api-1")
            .modelUsage("fallback")
            .baseUrl("https://example.com/v1")
            .apiKey("sk-test")
            .apiMode(ApiMode.CHAT_COMPLETIONS.value())
            .build();

    private static final LlmModelBinding CLAUDE = LlmModelBinding.builder()
            .modelId("m-claude")
            .modelName("claude-3-7-sonnet")
            .apiId("api-2")
            .modelUsage("backup")
            .baseUrl("https://example.com/v1")
            .apiKey("sk-test")
            .apiMode(ApiMode.CHAT_COMPLETIONS.value())
            .build();

    @Test
    public void pickByModelId() {
        LlmModelBinding picked = LlmModelCatalog.pick(List.of(GROK, GPT), "m-gpt");
        Assert.assertSame(GPT, picked);
    }

    @Test
    public void pickByUpstreamModelName() {
        LlmModelBinding picked = LlmModelCatalog.pick(List.of(GROK, GPT), "grok-4.5");
        Assert.assertSame(GROK, picked);
    }

    @Test
    public void pickDefaultUsesFirst() {
        Assert.assertSame(GROK, LlmModelCatalog.pick(List.of(GROK, GPT), null));
        Assert.assertSame(GROK, LlmModelCatalog.pick(List.of(GROK, GPT), "default"));
        Assert.assertSame(GROK, LlmModelCatalog.pick(List.of(GROK, GPT), ""));
    }

    @Test
    public void pickUnknownDoesNotFallback() {
        Assert.assertNull(LlmModelCatalog.pick(List.of(GROK, GPT), "missing"));
    }

    @Test
    public void defaultPickSkipsFallbackModel() {
        Assert.assertSame(GROK, LlmModelCatalog.pick(List.of(GPT, GROK), null));
    }

    @Test
    public void userCatalogExcludesFallbackAndDeduplicatesModelIds() {
        LlmModelBinding duplicate = LlmModelBinding.builder()
                .modelId("m-grok")
                .modelName("grok-4.5-duplicate")
                .modelType("openai")
                .supportsThinking(1)
                .contextWindow(128_000)
                .modelUsage("default")
                .apiMode(ApiMode.CHAT_COMPLETIONS.value())
                .build();
        ILlmModelConfigRepository repository = Mockito.mock(ILlmModelConfigRepository.class);
        Mockito.when(repository.listUsable()).thenReturn(List.of(duplicate, GROK, GPT));
        LlmModelCatalog catalog = new LlmModelCatalog(repository, null, 0L);

        Assert.assertEquals(1, catalog.listUserSelectableModels().size());
        Assert.assertEquals("m-grok", catalog.listUserSelectableModels().get(0).getModelId());
        // catalog 必须带回 modelUsage，否则只读模型页拿不到用途只能瞎标默认
        Assert.assertEquals("default", catalog.listUserSelectableModels().get(0).getModelUsage());
        Assert.assertFalse(catalog.isUserSelectableModel("m-gpt"));
        Assert.assertFalse(catalog.isUserSelectableModel(LlmModelCatalog.BINDING_REF_PREFIX + "2"));
        Assert.assertTrue(catalog.isUserSelectableModel("m-grok"));
    }

    @Test
    public void userSelectabilityMirrorsPickPrecedence() {
        // fallback 行的 modelId 与 primary 行的 modelName 同名：pick 先按 modelId 命中 fallback。
        // 校验必须与解析给出同一结论，不能只看 primary 的 modelName 就放行。
        LlmModelBinding primary = LlmModelBinding.builder()
                .id(1L)
                .modelId("m-primary")
                .modelName("shared-model")
                .modelUsage("default")
                .apiMode(ApiMode.CHAT_COMPLETIONS.value())
                .build();
        LlmModelBinding fallback = LlmModelBinding.builder()
                .id(2L)
                .modelId("shared-model")
                .modelName("fallback-upstream")
                .modelUsage("fallback")
                .apiMode(ApiMode.CHAT_COMPLETIONS.value())
                .build();
        ILlmModelConfigRepository repository = Mockito.mock(ILlmModelConfigRepository.class);
        Mockito.when(repository.listUsable()).thenReturn(List.of(primary, fallback));
        LlmModelCatalog catalog = new LlmModelCatalog(repository, null, 0L);

        Assert.assertSame(fallback, LlmModelCatalog.pick(List.of(primary, fallback), "shared-model"));
        Assert.assertFalse("校验必须与 pick 的实际解析结果一致", catalog.isUserSelectableModel("shared-model"));
    }

    @Test
    public void fallbackModelComesFromDatabaseUsage() {
        ILlmModelConfigRepository repository = Mockito.mock(ILlmModelConfigRepository.class);
        Mockito.when(repository.listUsable()).thenReturn(List.of(GROK, GPT));
        LlmModelCatalog catalog = new LlmModelCatalog(
                repository,
                null,
                0L);

        Assert.assertEquals("m-gpt", catalog.resolveFallbackModelName("grok-4.5").orElse(null));
    }

    @Test
    public void fallbackModelsKeepDatabaseOrderAndExcludePrimary() {
        ILlmModelConfigRepository repository = Mockito.mock(ILlmModelConfigRepository.class);
        Mockito.when(repository.listUsable()).thenReturn(List.of(GROK, GPT, CLAUDE));
        LlmModelCatalog catalog = new LlmModelCatalog(repository, null, 0L);

        Assert.assertEquals(
                List.of("m-gpt", "m-claude"),
                catalog.resolveFallbackModelNames("grok-4.5")
        );
    }

    @Test
    public void enabledModelsFillFallbackChainWhenNoExplicitFallbackExists() {
        LlmModelBinding primary = LlmModelBinding.builder()
                .id(1L)
                .modelId("primary")
                .modelName("primary-upstream")
                .apiId("api-primary")
                .modelUsage("default")
                .apiMode(ApiMode.CHAT_COMPLETIONS.value())
                .build();
        LlmModelBinding sameApiReserve = LlmModelBinding.builder()
                .id(2L)
                .modelId("same-api-reserve")
                .modelName("same-api-upstream")
                .apiId("api-primary")
                .modelUsage("default")
                .apiMode(ApiMode.CHAT_COMPLETIONS.value())
                .build();
        LlmModelBinding differentApiReserve = LlmModelBinding.builder()
                .id(3L)
                .modelId("different-api-reserve")
                .modelName("different-api-upstream")
                .apiId("api-reserve")
                .modelUsage("default")
                .apiMode(ApiMode.CHAT_COMPLETIONS.value())
                .build();
        ILlmModelConfigRepository repository = Mockito.mock(ILlmModelConfigRepository.class);
        Mockito.when(repository.listUsable())
                .thenReturn(List.of(primary, sameApiReserve, differentApiReserve));
        LlmModelCatalog catalog = new LlmModelCatalog(repository, null, 0L);

        Assert.assertEquals(
                List.of("different-api-reserve", "same-api-reserve"),
                catalog.resolveFallbackModelNames("primary")
        );
    }

    @Test
    public void explicitFallbackStillPrecedesAutomaticReserve() {
        LlmModelBinding primary = LlmModelBinding.builder()
                .id(1L)
                .modelId("primary")
                .modelName("primary-upstream")
                .apiId("api-primary")
                .modelUsage("default")
                .apiMode(ApiMode.CHAT_COMPLETIONS.value())
                .build();
        LlmModelBinding reserve = LlmModelBinding.builder()
                .id(2L)
                .modelId("reserve")
                .modelName("reserve-upstream")
                .apiId("api-reserve")
                .modelUsage("default")
                .apiMode(ApiMode.CHAT_COMPLETIONS.value())
                .build();
        LlmModelBinding explicitFallback = LlmModelBinding.builder()
                .id(3L)
                .modelId("explicit-fallback")
                .modelName("explicit-fallback-upstream")
                .apiId("api-fallback")
                .modelUsage("fallback")
                .apiMode(ApiMode.CHAT_COMPLETIONS.value())
                .build();
        ILlmModelConfigRepository repository = Mockito.mock(ILlmModelConfigRepository.class);
        Mockito.when(repository.listUsable())
                .thenReturn(List.of(primary, reserve, explicitFallback));
        LlmModelCatalog catalog = new LlmModelCatalog(repository, null, 0L);

        Assert.assertEquals(
                List.of("explicit-fallback", "reserve"),
                catalog.resolveFallbackModelNames("primary")
        );
    }

    @Test
    public void responsesModelsRequirePassedProbeInRuntimeCatalog() {
        LlmModelBinding passed = LlmModelBinding.builder()
                .modelId("responses-passed")
                .modelName("responses-passed")
                .apiMode(ApiMode.RESPONSES.value())
                .responsesProbeStatus("PASSED")
                .build();
        LlmModelBinding notRequired = LlmModelBinding.builder()
                .modelId("responses-not-required")
                .modelName("responses-not-required")
                .apiMode(ApiMode.RESPONSES.value())
                .responsesProbeStatus("NOT_REQUIRED")
                .build();
        LlmModelBinding notChecked = LlmModelBinding.builder()
                .modelId("responses-not-checked")
                .modelName("responses-not-checked")
                .apiMode(ApiMode.RESPONSES.value())
                .responsesProbeStatus("NOT_CHECKED")
                .build();
        LlmModelBinding chat = LlmModelBinding.builder()
                .modelId("chat-empty")
                .modelName("chat-empty")
                .apiMode(ApiMode.CHAT_COMPLETIONS.value())
                .build();
        ILlmModelConfigRepository repository = Mockito.mock(ILlmModelConfigRepository.class);
        Mockito.when(repository.listUsable()).thenReturn(List.of(passed, notRequired, notChecked, chat));
        LlmModelCatalog catalog = new LlmModelCatalog(repository, null, 0L);

        Assert.assertEquals(List.of("responses-passed", "chat-empty"),
                catalog.listUserSelectableModels().stream().map(m -> m.getModelId()).toList());
        Assert.assertTrue(catalog.isUserSelectableModel("responses-passed"));
        Assert.assertFalse(catalog.isUserSelectableModel("responses-not-required"));
        Assert.assertFalse(catalog.isUserSelectableModel("responses-not-checked"));
        Assert.assertTrue(catalog.isUserSelectableModel("chat-empty"));
    }

    @Test
    public void toSettingsMapsBinding() {
        LLMSettings settings = LlmModelCatalog.toSettings(GROK);
        Assert.assertEquals("grok-4.5", settings.getModel());
        Assert.assertEquals("https://example.com/v1", settings.getBaseUrl());
        Assert.assertEquals("sk-test", settings.getApiKey());
        Assert.assertEquals("/chat/completions", settings.getInterfaceUrl());
        Assert.assertEquals(1_000_000, settings.getMaxInputTokens());
    }

    @Test
    public void staleLoadCannotRepublishAfterInvalidate() throws Exception {
        LlmModelBinding stale = LlmModelBinding.builder()
                .modelId("stale-model")
                .modelName("stale-upstream")
                .baseUrl("https://example.com/v1")
                .build();
        LlmModelBinding fresh = LlmModelBinding.builder()
                .modelId("fresh-model")
                .modelName("fresh-upstream")
                .baseUrl("https://example.com/v1")
                .build();
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        ILlmModelConfigRepository repository = () -> {
            if (calls.incrementAndGet() == 1) {
                entered.countDown();
                try {
                    release.await(5, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return List.of(stale);
            }
            return List.of(fresh);
        };
        LlmModelCatalog catalog = new LlmModelCatalog(repository, () -> { }, 60_000L);

        Thread loader = new Thread(() -> catalog.resolve("stale-model"));
        loader.start();
        Assert.assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));

        catalog.invalidateAll();
        release.countDown();
        loader.join(5_000);

        Assert.assertFalse("失效前读到的旧行不能在失效后回填缓存",
                catalog.resolve("stale-model").isPresent());
        Assert.assertTrue(catalog.resolve("fresh-model").isPresent());
    }

    @Test
    public void ymlSettingsAreDefensiveCopiesPerResolve() {
        org.wwz.ai.domain.agent.cute.config.CuteConfig config =
                new org.wwz.ai.domain.agent.cute.config.CuteConfig();
        config.setLLMSettingsMap("{\"m-copy\":{\"model\":\"m-copy\","
                + "\"base_url\":\"https://example.com/v1\",\"reasoning_effort\":\"high\"}}");
        CuteRuntimeDependencies dependencies = CuteRuntimeDependencies.builder()
                .environment(Mockito.mock(Environment.class))
                .cuteConfig(config)
                .build();

        LLMSettings first = dependencies.resolveLlmSettings("m-copy");
        first.setReasoningEffort(null);

        LLMSettings second = dependencies.resolveLlmSettings("m-copy");
        Assert.assertNotSame("每次解析必须返回独立副本", first, second);
        Assert.assertEquals("单轮 thinking 覆盖不得污染 yml 全局配置",
                "high", second.getReasoningEffort());
    }

    @Test
    public void runtimeKeepsDatabaseContextWindowWhenMergingYmlDefaults() {
        LlmModelCatalog catalog = Mockito.mock(LlmModelCatalog.class);
        Mockito.when(catalog.resolve("m-grok")).thenReturn(Optional.of(
                LlmModelCatalog.toSettings(GROK)));

        Environment environment = Mockito.mock(Environment.class);
        CuteRuntimeDependencies dependencies = CuteRuntimeDependencies.builder()
                .environment(environment)
                .cuteConfig(null)
                .llmDependencies(CuteLlmDependencies.builder()
                        .modelCatalog(catalog)
                        .build())
                .build();

        LLMSettings resolved = dependencies.resolveLlmSettings("m-grok");

        Assert.assertEquals(1_000_000, resolved.getMaxInputTokens());
    }
}
