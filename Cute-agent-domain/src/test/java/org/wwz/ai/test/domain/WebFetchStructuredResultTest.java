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
import org.wwz.ai.domain.agent.runtime.llm.LlmStreamEvent;
import org.wwz.ai.domain.agent.runtime.llm.StreamResponseHandler;
import org.wwz.ai.domain.agent.runtime.tool.access.ToolAccessPolicy;
import org.wwz.ai.domain.agent.runtime.tool.common.WebFetchPageCache;
import org.wwz.ai.domain.agent.runtime.tool.common.WebFetchTool;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.types.agent.config.WebFetchProperties;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

public class WebFetchStructuredResultTest {

    @Before
    public void clearPageCache() {
        WebFetchPageCache.invalidateAll();
    }

    @Test
    public void descriptionWarnsAboutDynamicPageShellAndBrowserFallback() {
        String description = new WebFetchTool().getDescription();

        Assert.assertTrue(description.contains("200"));
        Assert.assertTrue(description.contains("JS"));
        Assert.assertTrue(description.contains("exec_command"));
        Assert.assertTrue(description.contains("browser"));
    }

    @Test
    public void secondFetchOfSameUrlUsesCachedPage() {
        AtomicInteger calls = new AtomicInteger();
        WebFetchTool tool = new WebFetchTool();
        AgentContext context = context(calls);

        ToolResultPayloadHelper first = execute(tool, context, "https://example.com/cached");
        ToolResultPayloadHelper second = execute(tool, context, "https://example.com/cached");

        Assert.assertEquals(Boolean.FALSE, first.data.get("fromCache"));
        Assert.assertEquals(Boolean.TRUE, second.data.get("fromCache"));
        Assert.assertEquals(1, calls.get());
        Assert.assertEquals("test response", second.data.get("content"));
    }

    @Test
    public void cachedPageIsUsableWhenNetworkCircuitIsOpen() {
        AtomicInteger calls = new AtomicInteger();
        WebFetchTool tool = new WebFetchTool();
        AgentContext context = context(calls);
        ToolAccessPolicy policy = context.getToolAccessPolicy();

        ToolResultPayloadHelper first = execute(tool, context, "https://example.com/circuit-cache");
        Assert.assertEquals(Boolean.FALSE, first.data.get("fromCache"));

        policy.recordWebFetchFailure("https://example.com/circuit-cache", true);
        policy.recordWebFetchFailure("https://example.com/circuit-cache", true);
        policy.recordWebFetchFailure("https://example.com/circuit-cache", true);
        Assert.assertTrue(policy.isWebFetchCircuitOpen("https://example.com/circuit-cache"));

        ToolResultPayloadHelper second = execute(tool, context, "https://example.com/circuit-cache");

        Assert.assertFalse(Boolean.TRUE.equals(second.failed));
        Assert.assertEquals(Boolean.TRUE, second.data.get("fromCache"));
        Assert.assertEquals(1, calls.get());
    }

    @Test
    public void circuitOpenBlocksCacheMiss() {
        AtomicInteger calls = new AtomicInteger();
        WebFetchTool tool = new WebFetchTool();
        AgentContext context = context(calls);
        ToolAccessPolicy policy = context.getToolAccessPolicy();
        policy.recordWebFetchFailure("https://example.com/circuit-miss", true);
        policy.recordWebFetchFailure("https://example.com/circuit-miss", true);
        policy.recordWebFetchFailure("https://example.com/circuit-miss", true);

        ToolResultPayloadHelper result = execute(tool, context, "https://example.com/circuit-miss");

        Assert.assertEquals(Boolean.TRUE, result.failed);
        Assert.assertEquals("origin_circuit_open", result.data.get("failureClass"));
        Assert.assertEquals("https://example.com", result.data.get("origin"));
        Assert.assertEquals("OPEN", result.data.get("circuitState"));
        Assert.assertEquals(0, calls.get());
    }

    @Test
    public void rawGithubFailureDoesNotBlockHuggingFace() {
        AtomicInteger calls = new AtomicInteger();
        WebFetchTool tool = new WebFetchTool();
        AgentContext context = context(calls, failingRemoteHttpPort(502, "PROXY_CONNECT_FAILED"));
        String rawUrl = "https://raw.githubusercontent.com/example/repo/main/README.md";

        execute(tool, context, rawUrl);
        execute(tool, context, rawUrl + "?x=2");
        execute(tool, context, rawUrl + "#top");
        ToolResultPayloadHelper rawBlocked = execute(tool, context, rawUrl + "?x=3");

        Assert.assertEquals("origin_circuit_open", rawBlocked.data.get("failureClass"));
        Assert.assertEquals("https://raw.githubusercontent.com", rawBlocked.data.get("origin"));

        AgentContext huggingFaceContext = context(calls);
        ToolResultPayloadHelper huggingFace = execute(
                tool,
                huggingFaceContext,
                "https://huggingface.co/api/models/tencent/Hy4-flash"
        );

        Assert.assertFalse(Boolean.TRUE.equals(huggingFace.failed));
        Assert.assertEquals("test response", huggingFace.data.get("content"));
    }

    @Test
    public void stableTransportErrorCodesCountTowardOriginCircuit() {
        AtomicInteger calls = new AtomicInteger();
        WebFetchTool tool = new WebFetchTool();
        AgentContext context = context(calls, failingRemoteHttpPort(502, "PROXY_CONNECT_FAILED"));
        String url = "https://raw.githubusercontent.com/example/repo/main/LICENSE";

        ToolResultPayloadHelper first = execute(tool, context, url);
        ToolResultPayloadHelper second = execute(tool, context, url + "?x=1");
        ToolResultPayloadHelper third = execute(tool, context, url + "?x=2");
        ToolResultPayloadHelper blocked = execute(tool, context, url + "?x=3");

        Assert.assertEquals("network_transport", first.data.get("failureClass"));
        Assert.assertEquals("network_transport", second.data.get("failureClass"));
        Assert.assertEquals("network_transport", third.data.get("failureClass"));
        Assert.assertEquals("origin_circuit_open", blocked.data.get("failureClass"));
        Assert.assertEquals("PROXY_CONNECT_FAILED", first.data.get("errorCode"));
        Assert.assertEquals("https://raw.githubusercontent.com", blocked.data.get("origin"));
    }

    @Test
    public void businessHttpErrorsDoNotOpenCircuit() {
        AtomicInteger calls = new AtomicInteger();
        WebFetchTool tool = new WebFetchTool();
        AgentContext context = context(calls, failingRemoteHttpPort(403, "HTTP_FORBIDDEN"));
        String url = "https://example.com/forbidden";

        execute(tool, context, url + "/a");
        execute(tool, context, url + "/b");
        ToolResultPayloadHelper third = execute(tool, context, url + "/c");

        Assert.assertEquals("access_blocked", third.data.get("failureClass"));
        Assert.assertEquals(0, context.getToolAccessPolicy().getConsecutiveNetworkFailures(url));
        Assert.assertFalse(context.getToolAccessPolicy().isWebFetchCircuitOpen(url));
    }

    @Test
    public void httpFailuresUseActionableClasses() {
        WebFetchTool tool = new WebFetchTool();

        assertFailureClass(tool, 401, "HTTP_UNAUTHORIZED", "access_blocked");
        assertFailureClass(tool, 402, "HTTP_PAYMENT_REQUIRED", "access_blocked");
        assertFailureClass(tool, 403, "HTTP_FORBIDDEN", "access_blocked");
        assertFailureClass(tool, 429, "HTTP_RATE_LIMITED", "access_blocked");
        assertFailureClass(tool, 404, "HTTP_NOT_FOUND", "source_missing");
        assertFailureClass(tool, 422, "CONTENT_EXTRACTION_FAILED", "extraction_failed");
    }

    @Test
    public void remoteServerErrorDoesNotOpenNetworkCircuit() {
        AtomicInteger calls = new AtomicInteger();
        WebFetchTool tool = new WebFetchTool();
        AgentContext context = context(calls, failingRemoteHttpPort(502, "REMOTE_5XX"));
        String url = "https://example.com/remote-5xx";

        execute(tool, context, url + "/a");
        execute(tool, context, url + "/b");
        ToolResultPayloadHelper third = execute(tool, context, url + "/c");

        Assert.assertEquals("upstream_error", third.data.get("failureClass"));
        Assert.assertEquals(0, context.getToolAccessPolicy().getConsecutiveNetworkFailures(url));
        Assert.assertFalse(context.getToolAccessPolicy().isWebFetchCircuitOpen(url));
    }

    @Test
    public void extractionDiagnosticsArePassedThrough() {
        RemoteHttpPort httpPort = new RemoteHttpPort() {
            @Override
            public String execute(RemoteHttpRequest request) {
                return "";
            }

            @Override
            public RemoteHttpResponse executeDetailed(RemoteHttpRequest request) {
                return RemoteHttpResponse.builder()
                        .statusCode(422)
                        .statusText("Unprocessable Entity")
                        .headers(Map.of("Content-Type", "application/json"))
                        .body("""
                                {
                                  "code": 422,
                                  "message": "网页正文提取失败",
                                  "errorCode": "CONTENT_EXTRACTION_FAILED",
                                  "stage": "extract",
                                  "upstreamStatus": 200,
                                  "details": {
                                    "pageStatusCode": 200,
                                    "contentType": "text/html",
                                    "responseBytes": 1234,
                                    "extractor": "trafilatura",
                                    "extractorChars": 0,
                                    "markdownAlternate": null
                                  }
                                }
                                """)
                        .finalUrl(request.getUrl())
                        .build();
            }
        };
        ToolResultPayloadHelper result = execute(
                new WebFetchTool(),
                context(new AtomicInteger(), httpPort),
                "https://example.com/extraction-diagnostics"
        );

        Assert.assertEquals("extraction_failed", result.data.get("failureClass"));
        Assert.assertEquals(200, result.data.get("pageStatusCode"));
        Assert.assertEquals("text/html", result.data.get("contentType"));
        Assert.assertEquals(1234, result.data.get("responseBytes"));
        Assert.assertEquals("trafilatura", result.data.get("extractor"));
        Assert.assertEquals(0, result.data.get("extractorChars"));
        Assert.assertTrue(result.data.containsKey("markdownAlternate"));
        Assert.assertTrue(String.valueOf(result.data.get("hint")).contains("exec_command"));
        Assert.assertTrue(String.valueOf(result.data.get("hint")).contains("browser"));
    }

    @Test
    public void documentProviderFailureUsesBashHintAndDoesNotOpenCircuit() {
        AtomicInteger calls = new AtomicInteger();
        WebFetchTool tool = new WebFetchTool();
        String url = "https://example.com/report.pdf";
        AgentContext context = context(
                calls,
                failingDocumentProviderPort(
                        502,
                        "DOCUMENT_PROVIDER_FAILED",
                        "{\"detectedType\":\"pdf\",\"provider\":\"exa\"}"
                )
        );

        ToolResultPayloadHelper first = execute(tool, context, url);
        ToolResultPayloadHelper second = execute(tool, context, url + "?x=2");
        ToolResultPayloadHelper third = execute(tool, context, url + "?x=3");

        Assert.assertEquals("document_provider_failed", first.data.get("failureClass"));
        Assert.assertEquals("document_provider_failed", second.data.get("failureClass"));
        Assert.assertEquals("document_provider_failed", third.data.get("failureClass"));
        Assert.assertEquals(Boolean.FALSE, first.data.get("retryable"));
        Assert.assertTrue(String.valueOf(first.data.get("hint")).contains("code_execution"));
        Assert.assertEquals(0, context.getToolAccessPolicy().getConsecutiveNetworkFailures(url));
        Assert.assertFalse(context.getToolAccessPolicy().isWebFetchCircuitOpen(url));
    }

    @Test
    public void documentProviderFailureDoesNotResetExistingOriginFailures() {
        AtomicInteger calls = new AtomicInteger();
        WebFetchTool tool = new WebFetchTool();
        String url = "https://example.com/report.pdf";
        AgentContext context = context(
                calls,
                failingDocumentProviderPort(
                        502,
                        "DOCUMENT_PROVIDER_FAILED",
                        "{\"detectedType\":\"pdf\",\"provider\":\"exa\"}"
                )
        );
        context.getToolAccessPolicy().recordWebFetchFailure(url, true);
        context.getToolAccessPolicy().recordWebFetchFailure(url, true);

        execute(tool, context, url);

        Assert.assertEquals(
                2,
                context.getToolAccessPolicy().getConsecutiveNetworkFailures(url)
        );
        Assert.assertFalse(context.getToolAccessPolicy().isWebFetchCircuitOpen(url));
    }

    @Test
    public void documentProviderMissingUsesBashHint() {
        AtomicInteger calls = new AtomicInteger();
        WebFetchTool tool = new WebFetchTool();
        AgentContext context = context(
                calls,
                failingDocumentProviderPort(
                        503,
                        "DOCUMENT_PROVIDER_NOT_CONFIGURED",
                        "{\"detectedType\":\"docx\",\"provider\":\"jina\"}"
                )
        );

        ToolResultPayloadHelper result = execute(
                tool,
                context,
                "https://example.com/files/report.docx"
        );

        Assert.assertEquals("document_provider_failed", result.data.get("failureClass"));
        Assert.assertEquals(Boolean.FALSE, result.data.get("retryable"));
        Assert.assertTrue(String.valueOf(result.data.get("hint")).contains("code_execution"));
    }

    @Test
    public void unsupportedDocumentTypeUsesBashHint() {
        AtomicInteger calls = new AtomicInteger();
        WebFetchTool tool = new WebFetchTool();
        AgentContext context = context(
                calls,
                failingDocumentProviderPort(
                        415,
                        "CONTENT_TYPE_UNSUPPORTED",
                        "{\"contentType\":\"application/pdf\",\"detectedType\":\"pdf\","
                                + "\"finalUrl\":\"https://example.com/download?id=123\"}"
                )
        );

        ToolResultPayloadHelper result = execute(
                tool,
                context,
                "https://example.com/download?id=123"
        );

        Assert.assertEquals("content_type_unsupported", result.data.get("failureClass"));
        Assert.assertTrue(String.valueOf(result.data.get("hint")).contains("code_execution"));
        Assert.assertFalse(String.valueOf(result.data.get("hint")).contains("Exa"));
        Assert.assertFalse(String.valueOf(result.data.get("hint")).contains("Jina"));
    }

    @Test
    public void unsupportedXmlRssUsesScriptHint() {
        AtomicInteger calls = new AtomicInteger();
        WebFetchTool tool = new WebFetchTool();
        AgentContext context = context(
                calls,
                failingDocumentProviderPort(
                        415,
                        "CONTENT_TYPE_UNSUPPORTED",
                        "{\"contentType\":\"application/atom+xml\",\"detectedType\":\"xml_rss\","
                                + "\"finalUrl\":\"https://export.arxiv.org/api/query?id_list=1\"}"
                )
        );

        ToolResultPayloadHelper result = execute(
                tool,
                context,
                "https://export.arxiv.org/api/query?id_list=1"
        );

        Assert.assertEquals("content_type_unsupported", result.data.get("failureClass"));
        Assert.assertTrue(String.valueOf(result.data.get("hint")).contains("XML/RSS"));
        Assert.assertTrue(String.valueOf(result.data.get("hint")).contains("不要重复 web_fetch"));
    }

    @Test
    public void providerRouteResultIsCachedWithProviderMetadata() {
        AtomicInteger calls = new AtomicInteger();
        WebFetchTool tool = new WebFetchTool();
        RemoteHttpPort httpPort = new RemoteHttpPort() {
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
                                {"code":200,"data":{"finalUrl":"https://example.com/report.pdf",
                                "content":"PDF body","contentFormat":"text",
                                "contentSource":"exa","wordCount":2,"statusCode":200,
                                "statusText":"OK","metadata":{"provider":"exa"}}}
                                """)
                        .finalUrl(request.getUrl())
                        .build();
            }
        };
        AgentContext context = context(calls, httpPort);
        String url = "https://example.com/report.pdf";

        ToolResultPayloadHelper first = execute(tool, context, url);
        ToolResultPayloadHelper second = execute(tool, context, url);

        Assert.assertEquals(Boolean.FALSE, first.data.get("fromCache"));
        Assert.assertEquals(Boolean.TRUE, second.data.get("fromCache"));
        Assert.assertEquals(1, calls.get());
        Assert.assertEquals("exa", second.data.get("contentSource"));
        Assert.assertEquals("exa", ((Map<?, ?>) second.data.get("metadata")).get("provider"));
    }

    @Test
    public void failureMessageDoesNotRepeatWebFetchPrefix() {
        org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload payload =
                (org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload) new WebFetchTool().execute(
                        Map.of("url", "https://example.com/prefix", "prompt", "extract"),
                        context(new AtomicInteger(), failingRemoteHttpPort(403, "HTTP_FORBIDDEN"))
                );

        Assert.assertTrue(payload.getFailed());
        Assert.assertTrue(payload.getErrorMsg().startsWith("web_fetch 失败：HTTP 403"));
        Assert.assertFalse(payload.getErrorMsg().contains("web_fetch 失败：web_fetch 失败："));
    }

    private static void assertFailureClass(WebFetchTool tool,
                                           int statusCode,
                                           String errorCode,
                                           String expectedFailureClass) {
        AtomicInteger calls = new AtomicInteger();
        AgentContext context = context(calls, failingRemoteHttpPort(statusCode, errorCode));
        ToolResultPayloadHelper result = execute(
                tool,
                context,
                "https://example.com/status-" + statusCode
        );

        Assert.assertEquals(expectedFailureClass, result.data.get("failureClass"));
        Assert.assertEquals(Boolean.FALSE, result.data.get("retryable"));
    }

    private static RemoteHttpPort failingRemoteHttpPort(int statusCode, String errorCode) {
        return new RemoteHttpPort() {
            @Override
            public String execute(RemoteHttpRequest request) {
                return "";
            }

            @Override
            public RemoteHttpResponse executeDetailed(RemoteHttpRequest request) {
                return RemoteHttpResponse.builder()
                        .statusCode(statusCode)
                        .statusText("error")
                        .headers(Map.of("Content-Type", "application/json"))
                        .body("""
                                {"code":%d,"message":"failed","errorCode":"%s","stage":"download"}
                                """.formatted(statusCode, errorCode))
                        .finalUrl(request.getUrl())
                        .build();
            }
        };
    }

    private static RemoteHttpPort failingDocumentProviderPort(
            int statusCode,
            String errorCode,
            String detailsJson
    ) {
        return new RemoteHttpPort() {
            @Override
            public String execute(RemoteHttpRequest request) {
                return "";
            }

            @Override
            public RemoteHttpResponse executeDetailed(RemoteHttpRequest request) {
                return RemoteHttpResponse.builder()
                        .statusCode(statusCode)
                        .statusText("error")
                        .headers(Map.of("Content-Type", "application/json"))
                        .body("""
                                {"code":%d,"message":"failed","errorCode":"%s",
                                 "stage":"provider","details":%s}
                                """.formatted(statusCode, errorCode, detailsJson))
                        .finalUrl(request.getUrl())
                        .build();
            }
        };
    }

    private static ToolResultPayloadHelper execute(WebFetchTool tool,
                                                   AgentContext context,
                                                   String url) {
        Object raw = tool.execute(Map.of("url", url, "prompt", "extract"), context);
        Assert.assertTrue(raw instanceof org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload);
        org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload payload =
                (org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload) raw;
        Object data = payload.getLlmData();
        Assert.assertTrue(data instanceof Map<?, ?>);
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) data;
        return new ToolResultPayloadHelper(Boolean.TRUE.equals(payload.getFailed()), map);
    }

    private static AgentContext context(AtomicInteger calls) {
        RemoteHttpPort httpPort = new RemoteHttpPort() {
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
                                {"code":200,"data":{"finalUrl":"%s","content":"cached body","statusCode":200,"statusText":"OK","wordCount":2}}
                                """.formatted(extractUrlFromBodyRequest(request)))
                        .finalUrl(request.getUrl())
                        .build();
            }
        };
        return context(calls, httpPort);
    }

    private static String extractUrlFromBodyRequest(RemoteHttpRequest request) {
        String body = String.valueOf(request.getBody());
        int start = body.indexOf("\"url\":\"");
        if (start < 0) {
            return "https://example.com/unknown";
        }
        start += "\"url\":\"".length();
        int end = body.indexOf('"', start);
        return body.substring(start, end);
    }

    private static AgentContext context(AtomicInteger calls, RemoteHttpPort httpPort) {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("llm.default.base_url", "http://llm.test/v1");
        CuteConfig config = new CuteConfig();
        ReflectionTestUtils.setField(config, "webFetchUrl", "http://cute-tool:1601");
        StreamResponseHandler streamResponseHandler = new StreamResponseHandler();
        ReflectionTestUtils.setField(streamResponseHandler, "cuteConfig", config);
        CuteLlmDependencies llmDependencies = CuteLlmDependencies.builder()
                .completionPort(new TestLlmCompletionPort())
                .streamResponseHandler(streamResponseHandler)
                .build();
        CuteRuntimeDependencies dependencies = CuteRuntimeDependencies.builder()
                .cuteConfig(config)
                .environment(environment)
                .llmDependencies(llmDependencies)
                .webFetchProperties(WebFetchProperties.builder().smartExtract(true).build())
                .remoteHttpPort(httpPort)
                .llmExecutor(Runnable::run)
                .taskExecutor(Runnable::run)
                .toolExecutor(Runnable::run)
                .build();
        return AgentContext.builder()
                .requestId("req-web-fetch-cache")
                .sessionId("session-web-fetch-cache")
                .runtimeDependencies(dependencies)
                .build();
    }

    private record ToolResultPayloadHelper(boolean failed, Map<String, Object> data) {
    }

    private static final class TestLlmCompletionPort implements LlmCompletionPort {

        @Override
        public LlmResponse complete(LlmRequest request) {
            return LlmResponse.builder().content("test response").build();
        }

        @Override
        public StreamCall stream(LlmRequest request) {
            return new StreamCall() {
                @Override
                public void subscribe(java.util.function.Consumer<LlmStreamEvent> onEvent,
                                      java.util.function.Consumer<Throwable> onError,
                                      Runnable onComplete) {
                    onEvent.accept(LlmStreamEvent.builder().content("test response").build());
                    onComplete.run();
                }

                @Override
                public void cancel() {
                }
            };
        }
    }
}
