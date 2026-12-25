package org.wwz.ai.test.domain.websearch;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpRequest;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.WebSearchTool;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchDateRange;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider.KeenableSearchProvider;
import org.wwz.ai.types.agent.config.WebSearchProperties;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class KeenableSearchProviderTest {

    @Test
    public void keenableShouldParseResultsAndMapFilters() throws Exception {
        RecordingHttp http = new RecordingHttp("""
                {"query":"agent","mode":"pro","results":[
                  {"title":"Keenable result","url":"https://keenable.example/doc",
                   "snippet":"useful snippet","published_at":"2026-12-20T10:00:00Z"},
                  {"title":"No date","url":"https://keenable.example/other","snippet":"second"}
                ]}
                """);

        var request = new SearchProvider.SearchRequest(
                "agent framework",
                List.of("example.com"),
                List.of("spam.example"),
                new SearchDateRange(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 25)),
                false,
                new SearchProvider.ProviderConfig(
                        "keen-test", "https://api.keenable.ai/v1/search", null, null));
        var bundle = new KeenableSearchProvider(() -> http).search(request);

        Assert.assertEquals("https://api.keenable.ai/v1/search", http.request.getUrl());
        Assert.assertEquals("keen-test", http.request.getHeaders().get("X-API-Key"));
        JSONObject body = JSON.parseObject(http.request.getBody());
        Assert.assertEquals("agent framework", body.getString("query"));
        Assert.assertEquals("example.com", body.getString("site"));
        Assert.assertEquals(List.of("spam.example"),
                body.getJSONArray("exclude_domains").toJavaList(String.class));
        Assert.assertEquals("2026-12-01", body.getString("published_after"));
        Assert.assertEquals("2026-12-25", body.getString("published_before"));
        Assert.assertEquals(2, bundle.hits().size());
        Assert.assertEquals("Keenable result", bundle.hits().get(0).title());
        Assert.assertEquals("useful snippet", bundle.hits().get(0).snippet());
        Assert.assertEquals("2026-12-20", bundle.hits().get(0).publishedDate());
        Assert.assertNotNull(bundle.timeFilter());
    }

    @Test
    public void keenableShouldUseSiteSyntaxForMultipleAllowedDomains() throws Exception {
        RecordingHttp http = new RecordingHttp("{\"results\":[]}");
        var request = new SearchProvider.SearchRequest(
                "agent", List.of("a.example", "b.example"), List.of(), null, false,
                new SearchProvider.ProviderConfig(
                        "keen-test", "https://api.keenable.ai/v1/search", null, null));

        new KeenableSearchProvider(() -> http).search(request);

        JSONObject body = JSON.parseObject(http.request.getBody());
        Assert.assertFalse(body.containsKey("site"));
        Assert.assertTrue(body.getString("query").contains("site:a.example"));
        Assert.assertTrue(body.getString("query").contains("site:b.example"));
    }

    @Test
    public void keenableHttpFailureShouldThrowForFallback() {
        RemoteHttpPort http = request -> {
            throw new IOException("HTTP 429");
        };
        var request = new SearchProvider.SearchRequest(
                "agent", List.of(), List.of(), null, false,
                new SearchProvider.ProviderConfig(
                        "keen-test", "https://api.keenable.ai/v1/search", null, null));

        try {
            new KeenableSearchProvider(() -> http).search(request);
            Assert.fail("expected IOException");
        } catch (Exception e) {
            Assert.assertTrue(e instanceof IOException);
        }
    }

    @Test
    public void modeKeenableShouldSelectOnlyKeenable() {
        WebSearchProperties webSearch = WebSearchProperties.builder()
                .mode("keenable")
                .keenableApiKey("keen-test")
                .exaApiKey("exa-key")
                .build();
        List<String> urls = new ArrayList<>();
        RemoteHttpPort http = request -> {
            urls.add(request.getUrl());
            return """
                    {"results":[{"title":"Only Keenable","url":"https://keenable.example","snippet":"ok"}]}
                    """;
        };

        ToolResultPayload payload = execute(webSearch, http);

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        Assert.assertEquals(List.of("https://api.keenable.ai/v1/search"), urls);
        Assert.assertTrue(JSON.toJSONString(payload.getLlmData()).contains("Only Keenable"));
    }

    @Test
    public void autoShouldTryKeenableAfterKeyedProvidersAndBeforeKeyless() {
        WebSearchProperties webSearch = WebSearchProperties.builder()
                .mode("auto")
                .diffbotApiKey("diff-key")
                .keenableApiKey("keen-test")
                .tavilyKeylessEnabled(true)
                .keylessFallbackEnabled(true)
                .build();
        List<String> urls = new ArrayList<>();
        RemoteHttpPort http = request -> {
            urls.add(request.getUrl());
            if (request.getUrl().contains("diffbot")) {
                throw new IOException("diffbot down");
            }
            if (request.getUrl().contains("api.keenable.ai")) {
                return """
                        {"results":[{"title":"Keenable fallback hit","url":"https://keenable.example","snippet":"ok"}]}
                        """;
            }
            throw new AssertionError("keyless provider should not be reached: " + request.getUrl());
        };

        ToolResultPayload payload = execute(webSearch, http);

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        Assert.assertEquals(2, urls.size());
        Assert.assertTrue(urls.get(0).contains("diffbot"));
        Assert.assertTrue(urls.get(1).contains("api.keenable.ai"));
        String data = JSON.toJSONString(payload.getLlmData());
        Assert.assertTrue(data.contains("keenable"));
        Assert.assertTrue(data.contains("Keenable fallback hit"));
    }

    private ToolResultPayload execute(WebSearchProperties webSearch, RemoteHttpPort http) {
        CuteRuntimeDependencies dependencies = CuteRuntimeDependencies.builder()
                .remoteHttpPort(http)
                .webSearchProperties(webSearch)
                .build();
        AgentContext context = AgentContext.builder()
                .requestId("req-keenable")
                .sessionId("session-keenable")
                .runtimeDependencies(dependencies)
                .build();
        return (ToolResultPayload) new WebSearchTool()
                .execute(Map.of("query", "keenable fallback"), context);
    }

    private static final class RecordingHttp implements RemoteHttpPort {
        private final String response;
        private RemoteHttpRequest request;

        private RecordingHttp(String response) {
            this.response = response;
        }

        @Override
        public String execute(RemoteHttpRequest request) {
            this.request = request;
            return response;
        }
    }
}
