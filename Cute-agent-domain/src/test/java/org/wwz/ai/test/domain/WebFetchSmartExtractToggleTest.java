package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpRequest;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpResponse;
import org.wwz.ai.domain.agent.runtime.CuteLlmDependencies;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.llm.LlmCompletionPort;
import org.wwz.ai.domain.agent.runtime.llm.LlmRequest;
import org.wwz.ai.domain.agent.runtime.llm.LlmResponse;
import org.wwz.ai.domain.agent.runtime.llm.StreamResponseHandler;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.WebFetchPageCache;
import org.wwz.ai.domain.agent.runtime.tool.common.WebFetchTool;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.types.agent.config.WebFetchProperties;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

public class WebFetchSmartExtractToggleTest {

    private static final String RAW_CONTENT = "raw page body";

    @Before
    public void clearCache() {
        WebFetchPageCache.invalidateAll();
    }

    @Test
    public void defaultSchemaOnlyRequiresUrl() {
        Map<String, Object> params = new WebFetchTool().toParams();

        Assert.assertEquals(List.of("url"), params.get("required"));
        @SuppressWarnings("unchecked")
        Map<String, Object> properties = (Map<String, Object>) params.get("properties");
        Assert.assertEquals(List.of("url"), List.copyOf(properties.keySet()));
    }

    @Test
    public void disabledSchemaOnlyRequiresUrl() {
        AgentContext context = context(false, new AtomicInteger(), new AtomicInteger());
        Map<String, Object> params = new WebFetchTool().toParams(context);

        Assert.assertEquals(List.of("url"), params.get("required"));
        @SuppressWarnings("unchecked")
        Map<String, Object> properties = (Map<String, Object>) params.get("properties");
        Assert.assertEquals(List.of("url"), List.copyOf(properties.keySet()));
    }

    @Test
    public void disabledDescriptionDoesNotMentionPromptOrSecondaryModel() {
        AgentContext context = context(false, new AtomicInteger(), new AtomicInteger());
        String description = new WebFetchTool().getDescription(context);

        Assert.assertTrue(description.contains("Inputs: url (required)"));
        Assert.assertTrue(description.contains("no secondary model is called"));
        Assert.assertFalse(description.toLowerCase().contains("prompt"));
    }

    @Test
    public void disabledExecutionReturnsRawContentWithoutLlmCall() {
        AtomicInteger fetchCalls = new AtomicInteger();
        AtomicInteger llmCalls = new AtomicInteger();
        AgentContext context = context(false, fetchCalls, llmCalls);

        ToolResultPayload payload = (ToolResultPayload) new WebFetchTool().execute(
                Map.of("url", "https://example.com/raw"), context);

        Assert.assertFalse(payload.getFailed());
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) payload.getLlmData();
        Assert.assertEquals(RAW_CONTENT, data.get("content"));
        Assert.assertFalse(data.containsKey("prompt"));
        Assert.assertEquals(Boolean.FALSE, data.get("degraded"));
        Assert.assertFalse(data.containsKey("extractError"));
        Assert.assertEquals(1, fetchCalls.get());
        Assert.assertEquals(0, llmCalls.get());
    }

    @Test
    public void enabledExecutionStillUsesSecondaryModel() {
        AtomicInteger fetchCalls = new AtomicInteger();
        AtomicInteger llmCalls = new AtomicInteger();
        AgentContext context = context(true, fetchCalls, llmCalls);

        ToolResultPayload payload = (ToolResultPayload) new WebFetchTool().execute(
                Map.of("url", "https://example.com/smart", "prompt", "summarize"), context);

        Assert.assertFalse(payload.getFailed());
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) payload.getLlmData();
        Assert.assertEquals("llm-extracted", data.get("content"));
        Assert.assertEquals("summarize", data.get("prompt"));
        Assert.assertEquals(1, fetchCalls.get());
        Assert.assertEquals(1, llmCalls.get());
    }

    private static AgentContext context(boolean smartExtract,
                                        AtomicInteger fetchCalls,
                                        AtomicInteger llmCalls) {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("llm.default.base_url", "http://llm.test/v1");
        CuteConfig config = new CuteConfig();
        ReflectionTestUtils.setField(config, "webFetchUrl", "http://cute-tool:1601");
        StreamResponseHandler streamResponseHandler = new StreamResponseHandler();
        ReflectionTestUtils.setField(streamResponseHandler, "cuteConfig", config);
        CuteLlmDependencies llmDependencies = CuteLlmDependencies.builder()
                .completionPort(new CountingLlmCompletionPort(llmCalls))
                .streamResponseHandler(streamResponseHandler)
                .build();
        CuteRuntimeDependencies dependencies = CuteRuntimeDependencies.builder()
                .cuteConfig(config)
                .environment(environment)
                .llmDependencies(llmDependencies)
                .webFetchProperties(WebFetchProperties.builder().smartExtract(smartExtract).build())
                .remoteHttpPort(new StubRemoteHttpPort(fetchCalls))
                .llmExecutor(Runnable::run)
                .taskExecutor(Runnable::run)
                .toolExecutor(Runnable::run)
                .build();
        return AgentContext.builder()
                .requestId("req-web-fetch-toggle")
                .sessionId("session-web-fetch-toggle")
                .runtimeDependencies(dependencies)
                .build();
    }

    private static final class StubRemoteHttpPort implements RemoteHttpPort {
        private final AtomicInteger calls;

        private StubRemoteHttpPort(AtomicInteger calls) {
            this.calls = calls;
        }

        @Override
        public String execute(RemoteHttpRequest request) {
            return "";
        }

        @Override
        public RemoteHttpResponse executeDetailed(RemoteHttpRequest request) {
            calls.incrementAndGet();
            return RemoteHttpResponse.builder()
                    .statusCode(200)
                    .statusText("OK")
                    .headers(Map.of("Content-Type", "application/json"))
                    .body("""
                            {"code":200,"data":{"finalUrl":"https://example.com/final",
                            "content":"%s","statusCode":200,"statusText":"OK","wordCount":3}}
                            """.formatted(RAW_CONTENT))
                    .finalUrl(request.getUrl())
                    .build();
        }
    }

    private static final class CountingLlmCompletionPort implements LlmCompletionPort {
        private final AtomicInteger calls;

        private CountingLlmCompletionPort(AtomicInteger calls) {
            this.calls = calls;
        }

        @Override
        public LlmResponse complete(LlmRequest request) {
            calls.incrementAndGet();
            return LlmResponse.builder().content("llm-extracted").build();
        }

        @Override
        public StreamCall stream(LlmRequest request) {
            return new StreamCall() {
                @Override
                public void subscribe(java.util.function.Consumer<org.wwz.ai.domain.agent.runtime.llm.LlmStreamEvent> onEvent,
                                      java.util.function.Consumer<Throwable> onError,
                                      Runnable onComplete) {
                    calls.incrementAndGet();
                    onEvent.accept(org.wwz.ai.domain.agent.runtime.llm.LlmStreamEvent.builder()
                            .content("llm-extracted").build());
                    onComplete.run();
                }

                @Override
                public void cancel() {
                }
            };
        }
    }
}
