package org.wwz.ai.test.domain.websearch;

import com.alibaba.fastjson.JSON;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpRequest;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.WebSearchTool;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchDateRange;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchDateSupport;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchProviderCapabilities;
import org.wwz.ai.types.agent.config.WebSearchProperties;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class WebSearchDateRangeTest {

    @Test
    public void paramsExposeExactDatesAndImagesWithoutRelativeEnum() {
        Map<String, Object> params = new WebSearchTool().toParams();
        @SuppressWarnings("unchecked")
        Map<String, Object> properties = (Map<String, Object>) params.get("properties");

        Assert.assertTrue(properties.containsKey("start_date"));
        Assert.assertTrue(properties.containsKey("end_date"));
        Assert.assertTrue(properties.containsKey("include_images"));
        Assert.assertFalse(properties.containsKey("time_range"));
        Assert.assertEquals(List.of("query"), params.get("required"));
    }

    @Test
    public void rejectsMalformedAndInvertedDates() {
        WebSearchTool tool = new WebSearchTool();
        Map<String, Object> malformed = new LinkedHashMap<>();
        malformed.put("query", "date test");
        malformed.put("start_date", "2026-13-01");
        ToolResultPayload malformedPayload = (ToolResultPayload) tool.execute(malformed, null);
        Assert.assertTrue(malformedPayload.getToolResult().contains("必须是 YYYY-MM-DD"));

        Map<String, Object> inverted = new LinkedHashMap<>();
        inverted.put("query", "date test");
        inverted.put("start_date", "2026-12-20");
        inverted.put("end_date", "2026-12-14");
        ToolResultPayload invertedPayload = (ToolResultPayload) tool.execute(inverted, null);
        Assert.assertTrue(invertedPayload.getToolResult().contains("start_date 不能晚于 end_date"));
    }

    @Test
    public void rejectsMutuallyExclusiveDomainFilters() {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("query", "domain test");
        input.put("allowed_domains", List.of("a.example"));
        input.put("blocked_domains", List.of("b.example"));
        ToolResultPayload payload = (ToolResultPayload) new WebSearchTool().execute(input, null);
        Assert.assertTrue(payload.getToolResult().contains("不能同时指定 allowed_domains 与 blocked_domains"));
    }

    @Test
    public void relativeWindowAndCapabilityModesMatchProtocol() {
        Assert.assertEquals("day", SearchDateSupport.relativeWindow(range("2026-12-20", "2026-12-20")));
        Assert.assertEquals("week", SearchDateSupport.relativeWindow(range("2026-12-14", "2026-12-20")));
        Assert.assertEquals("month", SearchDateSupport.relativeWindow(range("2026-11-01", "2026-11-30")));
        Assert.assertEquals("year", SearchDateSupport.relativeWindow(range("2026-01-01", "2026-12-31")));
        Assert.assertNull(SearchDateSupport.relativeWindow(range("2026-12-01", "2026-12-20")));

        Assert.assertEquals("provider", SearchProviderCapabilities.of("tavily")
                .timeFilterMode(range("2026-12-01", "2026-12-20")));
        Assert.assertEquals("provider", SearchProviderCapabilities.of("langsearch")
                .timeFilterMode(range("2026-12-14", "2026-12-20")));
        Assert.assertEquals("query", SearchProviderCapabilities.of("langsearch")
                .timeFilterMode(range("2026-12-01", "2026-12-20")));
        Assert.assertEquals("query", SearchProviderCapabilities.of("exa-mcp")
                .timeFilterMode(range("2026-12-14", "2026-12-20")));
        Assert.assertEquals("unsupported", SearchProviderCapabilities.of("unknown")
                .timeFilterMode(range("2026-12-14", "2026-12-20")));
    }

    @Test
    public void tavilySendsExactDatesAndParsesMetadataAndImages() {
        List<RemoteHttpRequest> requests = new ArrayList<>();
        RemoteHttpPort http = request -> {
            requests.add(request);
            return """
                    {"results":[{"title":"Tavily result","url":"https://tavily.example/a",
                      "content":"body","published_date":"2026-12-18","author":"Alice",
                      "favicon":"https://tavily.example/favicon.ico",
                      "images":["https://tavily.example/a.png"]}]}
                    """;
        };
        WebSearchProperties config = WebSearchProperties.builder()
                .mode("tavily")
                .tavilyApiKey("tvly-test")
                .keylessFallbackEnabled(false)
                .build();

        ToolResultPayload payload = execute("tavily dates", config, http, Map.of(
                "start_date", "2026-12-14",
                "end_date", "2026-12-20",
                "include_images", true
        ));

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        Assert.assertTrue(requests.get(0).getBody().contains("\"start_date\":\"2026-12-14\""));
        Assert.assertTrue(requests.get(0).getBody().contains("\"end_date\":\"2026-12-20\""));
        Assert.assertTrue(requests.get(0).getBody().contains("\"include_images\":true"));
        String data = JSON.toJSONString(payload.getLlmData());
        Assert.assertTrue(data.contains("\"mode\":\"provider\""));
        Assert.assertTrue(data.contains("\"applied\":true"));
        Assert.assertTrue(data.contains("\"publishedDate\":\"2026-12-18\""));
        Assert.assertTrue(data.contains("\"author\":\"Alice\""));
        Assert.assertTrue(data.contains("\"imageUrl\":\"https://tavily.example/a.png\""));
    }

    @Test
    public void exaUsesNativePublishedDatesAndImageLinks() {
        List<RemoteHttpRequest> requests = new ArrayList<>();
        RemoteHttpPort http = request -> {
            requests.add(request);
            return """
                    {"results":[{"title":"Exa result","url":"https://exa.example/a",
                      "text":"body","publishedDate":"2026-12-18","author":"Bob",
                      "favicon":"https://exa.example/favicon.ico",
                      "imageLinks":["https://exa.example/a.png"]}]}
                    """;
        };
        WebSearchProperties config = WebSearchProperties.builder()
                .mode("exa")
                .exaApiKey("exa-test")
                .keylessFallbackEnabled(false)
                .build();

        ToolResultPayload payload = execute("exa dates", config, http, Map.of(
                "start_date", "2026-12-14",
                "end_date", "2026-12-20",
                "include_images", true
        ));

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        String body = requests.get(0).getBody();
        Assert.assertTrue(body.contains("\"startPublishedDate\":\"2026-12-14T00:00:00Z\""));
        Assert.assertTrue(body.contains("\"endPublishedDate\":\"2026-12-20T23:59:59.999Z\""));
        Assert.assertTrue(body.contains("\"imageLinks\":true"));
        String data = JSON.toJSONString(payload.getLlmData());
        Assert.assertTrue(data.contains("\"publishedDate\":\"2026-12-18\""));
        Assert.assertTrue(data.contains("\"author\":\"Bob\""));
        Assert.assertTrue(data.contains("\"imageUrl\":\"https://exa.example/a.png\""));
    }

    @Test
    public void braveUsesFreshnessForDoubleDateAndQueryHintForSingleDate() {
        List<String> urls = new ArrayList<>();
        RemoteHttpPort http = request -> {
            urls.add(request.getUrl());
            return """
                    {"web":{"results":[{"title":"Brave result","url":"https://brave.example/a",
                      "description":"body","page_age":"2026-12-18T08:00:00Z",
                      "meta_url":{"favicon":"https://brave.example/favicon.ico"}}]}}
                    """;
        };
        WebSearchProperties config = WebSearchProperties.builder()
                .mode("brave")
                .braveApiKey("brave-test")
                .keylessFallbackEnabled(false)
                .build();

        ToolResultPayload ranged = execute("brave dates", config, http, Map.of(
                "start_date", "2026-12-14",
                "end_date", "2026-12-20"
        ));
        Assert.assertFalse(Boolean.TRUE.equals(ranged.getFailed()));
        Assert.assertTrue(urls.get(0).contains("freshness=2026-12-14to2026-12-20"));
        Assert.assertTrue(JSON.toJSONString(ranged.getLlmData()).contains("\"mode\":\"provider\""));

        urls.clear();
        ToolResultPayload single = execute("brave single", config, http, Map.of(
                "start_date", "2026-12-14"
        ));
        Assert.assertFalse(Boolean.TRUE.equals(single.getFailed()));
        Assert.assertFalse(urls.get(0).contains("freshness="));
        String data = JSON.toJSONString(single.getLlmData());
        Assert.assertTrue(data.contains("\"mode\":\"query\""));
        Assert.assertTrue(data.contains("\"publishedDate\":\"2026-12-18\""));
    }

    @Test
    public void firecrawlSendsTbsAndDegradesWhenImageSourcesAreRejected() {
        List<RemoteHttpRequest> requests = new ArrayList<>();
        RemoteHttpPort http = request -> {
            requests.add(request);
            if (request.getBody().contains("\"sources\"")) {
                throw new IOException("image sources unsupported");
            }
            return """
                    {"success":true,"data":{"web":[{"title":"Firecrawl result",
                      "url":"https://firecrawl.example/a","description":"body",
                      "metadata":{"publishedDate":"2026-12-18","author":"Carol",
                      "favicon":"https://firecrawl.example/favicon.ico"}}]}}
                    """;
        };
        WebSearchProperties config = WebSearchProperties.builder()
                .mode("firecrawl")
                .firecrawlApiKey("fc-test")
                .keylessFallbackEnabled(false)
                .build();

        ToolResultPayload payload = execute("firecrawl dates", config, http, Map.of(
                "start_date", "2026-12-14",
                "end_date", "2026-12-20",
                "include_images", true
        ));

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        Assert.assertEquals(2, requests.size());
        Assert.assertTrue(requests.get(0).getBody().contains("\"sources\":[\"web\",\"images\"]"));
        Assert.assertTrue(requests.get(0).getBody().contains("cdr:1,cd_min:12/14/2026,cd_max:12/20/2026"));
        Assert.assertFalse(requests.get(1).getBody().contains("\"sources\""));
        String data = JSON.toJSONString(payload.getLlmData());
        Assert.assertTrue(data.contains("\"requested\":true"));
        Assert.assertTrue(data.contains("\"applied\":false"));
        Assert.assertTrue(data.contains("\"mode\":\"provider\""));
        Assert.assertTrue(data.contains("\"publishedDate\":\"2026-12-18\""));
        Assert.assertTrue(data.contains("\"author\":\"Carol\""));
    }

    @Test
    public void autoFallbackReportsFinalProviderTimeFilterMode() {
        WebSearchProperties config = WebSearchProperties.builder()
                .mode("auto")
                .exaApiKey("exa-test")
                .ddgsSearchUrl("http://cute-tool:1601/v1/tool/web_search")
                .keylessFallbackEnabled(true)
                .tavilyKeylessEnabled(false)
                .build();
        RemoteHttpPort http = request -> {
            if (request.getUrl().contains("api.exa.ai")) {
                return "{\"results\":[]}";
            }
            Assert.assertTrue(request.getBody().contains("\"startDate\":\"2026-12-01\""));
            Assert.assertTrue(request.getBody().contains("\"endDate\":\"2026-12-20\""));
            return """
                    {"timeFilter":{"startDate":"2026-12-01","endDate":"2026-12-20",
                      "applied":true,"mode":"query"},
                     "imageResult":{"requested":false,"applied":false,"mode":"disabled"},
                     "data":[{"title":"DDG hit","url":"https://ddg.example/a",
                       "snippet":"body","publishedDate":"2026-12-18"}]}
                    """;
        };

        ToolResultPayload payload = execute("fallback dates", config, http, Map.of(
                "start_date", "2026-12-01",
                "end_date", "2026-12-20"
        ));

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        String data = JSON.toJSONString(payload.getLlmData());
        Assert.assertTrue(data.contains("\"provider\":\"ddgs\""));
        Assert.assertTrue(data.contains("\"mode\":\"query\""));
        Assert.assertTrue(data.contains("DDG hit"));
    }

    private static SearchDateRange range(String start, String end) {
        return new SearchDateRange(LocalDate.parse(start), LocalDate.parse(end));
    }

    private static ToolResultPayload execute(String query,
                                             WebSearchProperties config,
                                             RemoteHttpPort http,
                                             Map<String, Object> extra) {
        CuteRuntimeDependencies dependencies = CuteRuntimeDependencies.builder()
                .remoteHttpPort(http)
                .webSearchProperties(config)
                .build();
        AgentContext context = AgentContext.builder()
                .requestId("req-date")
                .sessionId("session-date")
                .runtimeDependencies(dependencies)
                .build();
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("query", query);
        input.putAll(extra);
        return (ToolResultPayload) new WebSearchTool().execute(input, context);
    }
}
