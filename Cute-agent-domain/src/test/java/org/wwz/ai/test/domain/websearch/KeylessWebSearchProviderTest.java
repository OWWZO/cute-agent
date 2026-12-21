package org.wwz.ai.test.domain.websearch;

import com.alibaba.fastjson.JSON;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpRequest;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpResponse;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider.DdgsSearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider.FirecrawlSearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider.KeylessMcpSearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider.LangSearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider.DiffbotSearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider.FirecrawlPublicMcpSearchProvider;

import java.io.IOException;
import java.util.List;
import java.util.Map;

public class KeylessWebSearchProviderTest {

    @Test
    public void exaMcpShouldParseRemoteJsonRpcText() throws Exception {
        RecordingHttp http = new RecordingHttp("""
                {"jsonrpc":"2.0","id":1,"result":{"content":[{"type":"text","text":"Title: Exa result\nURL: https://exa.example/doc\nHighlights: useful"}]}}
                """);

        var bundle = new KeylessMcpSearchProvider("exa-mcp", "web_search_exa", () -> http)
                .search(request("https://mcp.exa.ai/mcp"));

        Assert.assertEquals("https://mcp.exa.ai/mcp", http.request.getUrl());
        Assert.assertTrue(http.request.getBody().contains("web_search_exa"));
        Assert.assertEquals("https://exa.example/doc", bundle.hits().get(0).url());
    }

    @Test
    public void parallelMcpShouldParseJsonResultText() throws Exception {
        String nested = JSON.toJSONString(Map.of("results", List.of(Map.of(
                "title", "Parallel result",
                "url", "https://parallel.example/doc",
                "excerpts", List.of("useful")))));
        String envelope = JSON.toJSONString(Map.of(
                "jsonrpc", "2.0",
                "id", 1,
                "result", Map.of("content", List.of(Map.of("type", "text", "text", nested)))));
        RecordingHttp http = new RecordingHttp(envelope);

        var bundle = new KeylessMcpSearchProvider("parallel-mcp", "web_search", () -> http)
                .search(request("https://search.parallel.ai/mcp"));

        Assert.assertEquals("Parallel result", bundle.hits().get(0).title());
        Assert.assertTrue(http.request.getBody().contains("search_queries"));
    }

    @Test
    public void firecrawlPublicShouldNotSendAuthorization() throws Exception {
        RecordingHttp http = new RecordingHttp("""
                {"success":true,"data":[{"title":"Public result","url":"https://firecrawl.example/doc","description":"useful"}]}
                """);

        var request = new SearchProvider.SearchRequest(
                "public search", List.of(), List.of(), null, false,
                new SearchProvider.ProviderConfig(null, "https://api.firecrawl.dev/v2/search", null, null));
        var bundle = new FirecrawlSearchProvider(() -> http).search(request);

        Assert.assertNull(http.request.getHeaders().get("Authorization"));
        Assert.assertEquals("Public result", bundle.hits().get(0).title());
    }

    @Test
    public void firecrawlShouldParseV2WebEnvelope() throws Exception {
        RecordingHttp http = new RecordingHttp("""
                {"success":true,"data":{"web":[{"title":"Firecrawl v2","url":"https://firecrawl.example/v2","description":"useful"}]}}
                """);

        var request = new SearchProvider.SearchRequest(
                "v2 search", List.of(), List.of(), null, false,
                new SearchProvider.ProviderConfig("fc-key", "https://api.firecrawl.dev/v2/search", null, null));
        var bundle = new FirecrawlSearchProvider(() -> http).search(request);

        Assert.assertEquals("Bearer fc-key", http.request.getHeaders().get("Authorization"));
        Assert.assertEquals(1, bundle.hits().size());
        Assert.assertEquals("Firecrawl v2", bundle.hits().get(0).title());
        Assert.assertEquals("https://firecrawl.example/v2", bundle.hits().get(0).url());
    }

    @Test
    public void ddgsShouldCallCuteToolEndpointWithoutApiKey() throws Exception {
        RecordingHttp http = new RecordingHttp("""
                {"data":[{"title":"DDGS result","url":"https://ddgs.example/doc","snippet":"useful"}]}
                """);

        var bundle = new DdgsSearchProvider(() -> http).search(request("http://cute-tool:1601/v1/tool/web_search"));

        Assert.assertEquals("http://cute-tool:1601/v1/tool/web_search", http.request.getUrl());
        Assert.assertFalse(http.request.getHeaders().containsKey("Authorization"));
        Assert.assertTrue(http.request.getBody().contains("\"mode\":\"ddgs\""));
        Assert.assertEquals("DDGS result", bundle.hits().get(0).title());
    }

    @Test
    public void langSearchShouldParseWebPagesValue() throws Exception {
        RecordingHttp http = new RecordingHttp("""
                {"code":200,"data":{"webPages":{"value":[{"name":"Lang result","url":"https://lang.example/doc","snippet":"useful"}]}}}
                """);

        var request = request("https://api.langsearch.com/v1/web-search");
        request = new SearchProvider.SearchRequest(request.query(), request.allowedDomains(), request.blockedDomains(),
                request.dateRange(), request.includeImages(),
                new SearchProvider.ProviderConfig("lang-key", request.config().baseUrl(), null, null));
        var bundle = new LangSearchProvider(() -> http).search(request);

        Assert.assertEquals("Bearer lang-key", http.request.getHeaders().get("Authorization"));
        Assert.assertEquals("Lang result", bundle.hits().get(0).title());
    }

    @Test
    public void diffbotShouldParseSearchResults() throws Exception {
        RecordingHttp http = new RecordingHttp("""
                {"search_results":[{"title":"Diffbot result","pageUrl":"https://diffbot.example/doc","content":"useful"}]}
                """);

        var request = new SearchProvider.SearchRequest("Diffbot API", List.of(), List.of(),
                null, false,
                new SearchProvider.ProviderConfig("diff-key", "https://llm.diffbot.com/api/v1/web_search", null, null));
        var bundle = new DiffbotSearchProvider(() -> http).search(request);

        Assert.assertTrue(http.request.getUrl().contains("text=Diffbot+API"));
        Assert.assertTrue(http.request.getUrl().contains("size=8"));
        Assert.assertEquals("Bearer diff-key", http.request.getHeaders().get("Authorization"));
        Assert.assertEquals("Diffbot result", bundle.hits().get(0).title());
    }

    @Test
    public void firecrawlPublicMcpShouldInitializeSessionBeforeSearch() throws Exception {
        FirecrawlMcpHttp http = new FirecrawlMcpHttp();
        var bundle = new FirecrawlPublicMcpSearchProvider(() -> http)
                .search(request("https://mcp.firecrawl.dev/v2/mcp"));

        Assert.assertEquals(3, http.requests.size());
        Assert.assertTrue(http.requests.get(0).getBody().contains("initialize"));
        Assert.assertTrue(http.requests.get(1).getBody().contains("notifications/initialized"));
        Assert.assertTrue(http.requests.get(2).getBody().contains("firecrawl_search"));
        Assert.assertEquals("firecrawl-session", http.requests.get(2).getHeaders().get("Mcp-Session-Id"));
        Assert.assertEquals("Firecrawl MCP result", bundle.hits().get(0).title());
    }

    @Test
    public void firecrawlPublicMcpShouldWorkWithoutSessionId() throws Exception {
        FirecrawlStatelessMcpHttp http = new FirecrawlStatelessMcpHttp();
        var bundle = new FirecrawlPublicMcpSearchProvider(() -> http)
                .search(request("https://mcp.firecrawl.dev/v2/mcp"));

        Assert.assertEquals(3, http.requests.size());
        Assert.assertNull(http.requests.get(2).getHeaders().get("Mcp-Session-Id"));
        Assert.assertEquals("Firecrawl MCP result", bundle.hits().get(0).title());
    }

    private SearchProvider.SearchRequest request(String endpoint) {
        return new SearchProvider.SearchRequest(
                "keyless search", List.of(), List.of(), null, false,
                new SearchProvider.ProviderConfig(null, endpoint, null, null));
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

        @Override
        public RemoteHttpResponse executeDetailed(RemoteHttpRequest request) throws IOException {
            this.request = request;
            return RemoteHttpResponse.builder().statusCode(200).body(response).headers(Map.of()).build();
        }
    }

    private static final class FirecrawlMcpHttp implements RemoteHttpPort {
        private final java.util.List<RemoteHttpRequest> requests = new java.util.ArrayList<>();

        @Override
        public String execute(RemoteHttpRequest request) {
            throw new UnsupportedOperationException("detailed response required");
        }

        @Override
        public RemoteHttpResponse executeDetailed(RemoteHttpRequest request) {
            requests.add(request);
            if (request.getBody().contains("initialize")) {
                return RemoteHttpResponse.builder()
                        .statusCode(200)
                        .headers(Map.of("Mcp-Session-Id", "firecrawl-session"))
                        .body("event: message\ndata: {\"result\":{\"protocolVersion\":\"2025-03-26\"}}\n")
                        .build();
            }
            if (request.getBody().contains("notifications/initialized")) {
                return RemoteHttpResponse.builder().statusCode(202).headers(Map.of()).body("").build();
            }
            return RemoteHttpResponse.builder()
                    .statusCode(200)
                    .headers(Map.of("Mcp-Session-Id", "firecrawl-session"))
                    .body("event: message\ndata: {\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"{\\\"data\\\":{\\\"web\\\":[{\\\"title\\\":\\\"Firecrawl MCP result\\\",\\\"url\\\":\\\"https://firecrawl.example/mcp\\\",\\\"description\\\":\\\"ok\\\"}]}}\"}]}}\n")
                    .build();
        }
    }

    private static final class FirecrawlStatelessMcpHttp implements RemoteHttpPort {
        private final java.util.List<RemoteHttpRequest> requests = new java.util.ArrayList<>();

        @Override
        public String execute(RemoteHttpRequest request) {
            throw new UnsupportedOperationException("detailed response required");
        }

        @Override
        public RemoteHttpResponse executeDetailed(RemoteHttpRequest request) {
            requests.add(request);
            if (request.getBody().contains("initialize")) {
                return RemoteHttpResponse.builder()
                        .statusCode(200)
                        .headers(Map.of())
                        .body("event: message\ndata: {\"result\":{\"protocolVersion\":\"2025-03-26\"}}\n")
                        .build();
            }
            if (request.getBody().contains("notifications/initialized")) {
                return RemoteHttpResponse.builder().statusCode(202).headers(Map.of()).body("").build();
            }
            return RemoteHttpResponse.builder()
                    .statusCode(200)
                    .headers(Map.of())
                    .body("event: message\ndata: {\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"{\\\"data\\\":{\\\"web\\\":[{\\\"title\\\":\\\"Firecrawl MCP result\\\",\\\"url\\\":\\\"https://firecrawl.example/mcp\\\",\\\"description\\\":\\\"ok\\\"}]}}\"}]}}\n")
                    .build();
        }
    }
}
