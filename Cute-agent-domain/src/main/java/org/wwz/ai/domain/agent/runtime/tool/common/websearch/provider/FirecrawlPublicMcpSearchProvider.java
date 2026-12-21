package org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpResponse;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchBundle;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchDateRange;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchDateSupport;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchHit;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchHitMetadata;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchSupport;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** Firecrawl Hosted MCP 的无 Key搜索层；需要 Streamable HTTP 初始化会话。 */
public final class FirecrawlPublicMcpSearchProvider implements SearchProvider {

    private final Supplier<RemoteHttpPort> httpSupplier;

    public FirecrawlPublicMcpSearchProvider(Supplier<RemoteHttpPort> httpSupplier) {
        this.httpSupplier = httpSupplier;
    }

    @Override
    public String name() {
        return "firecrawl-public";
    }

    @Override
    public SearchBundle search(SearchRequest request) throws Exception {
        RemoteHttpPort http = SearchSupport.requireHttp(httpSupplier, "Firecrawl Public MCP");
        String endpoint = StringUtils.defaultIfBlank(request.config().baseUrl(),
                "https://mcp.firecrawl.dev/v2/mcp");
        Map<String, String> baseHeaders = Map.of(
                "Accept", "application/json, text/event-stream",
                "Content-Type", "application/json",
                "User-Agent", "Cute-agent");

        Map<String, Object> initialize = new LinkedHashMap<>();
        initialize.put("jsonrpc", "2.0");
        initialize.put("id", 1);
        initialize.put("method", "initialize");
        initialize.put("params", Map.of(
                "protocolVersion", "2025-03-26",
                "capabilities", Map.of(),
                "clientInfo", Map.of("name", "Cute-agent", "version", "1.0")));
        RemoteHttpResponse initResponse = SearchSupport.executeDetailed(
                http, "POST", endpoint, baseHeaders, JSON.toJSONString(initialize));
        ensureSuccess(initResponse, "initialize");
        String sessionId = header(initResponse, "Mcp-Session-Id");

        Map<String, String> sessionHeaders = new LinkedHashMap<>(baseHeaders);
        // Hosted keyless endpoint 是无状态 MCP，initialize 不返回 Mcp-Session-Id；
        // 有会话时带 header，没有时按无状态继续，不能把缺失会话当成硬失败。
        if (StringUtils.isNotBlank(sessionId)) {
            sessionHeaders.put("Mcp-Session-Id", sessionId);
        }
        Map<String, Object> initialized = new LinkedHashMap<>();
        initialized.put("jsonrpc", "2.0");
        initialized.put("method", "notifications/initialized");
        initialized.put("params", Map.of());
        SearchSupport.executeDetailed(http, "POST", endpoint, sessionHeaders,
                JSON.toJSONString(initialized));

        Map<String, Object> arguments = new LinkedHashMap<>();
        String query = SearchSupport.applyDomainFilters(
                request.query(), request.allowedDomains(), request.blockedDomains());
        if (request.dateRange() != null) {
            query = SearchDateSupport.appendQueryHint(query, request.dateRange());
        }
        arguments.put("query", query);
        arguments.put("limit", SearchSupport.MAX_RESULTS);
        arguments.put("highlights", true);
        arguments.put("sources", List.of("web"));
        arguments.put("objective", "Search the web and return ranked sources");
        Map<String, Object> call = new LinkedHashMap<>();
        call.put("jsonrpc", "2.0");
        call.put("id", 2);
        call.put("method", "tools/call");
        call.put("params", Map.of("name", "firecrawl_search", "arguments", arguments));
        RemoteHttpResponse callResponse = SearchSupport.executeDetailed(
                http, "POST", endpoint, sessionHeaders, JSON.toJSONString(call));
        ensureSuccess(callResponse, "firecrawl_search");
        String text = extractText(callResponse.getBody());
        return parseResults(text, request);
    }

    private void ensureSuccess(RemoteHttpResponse response, String operation) {
        if (response == null || response.getStatusCode() < 200 || response.getStatusCode() >= 300) {
            throw new IllegalStateException("Firecrawl Public MCP " + operation + " HTTP "
                    + (response == null ? "unknown" : response.getStatusCode()));
        }
    }

    private String header(RemoteHttpResponse response, String name) {
        if (response.getHeaders() == null) return null;
        return response.getHeaders().entrySet().stream()
                .filter(entry -> name.equalsIgnoreCase(entry.getKey()))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(null);
    }

    private String extractText(String body) {
        if (StringUtils.isBlank(body)) throw new IllegalStateException("Firecrawl Public MCP empty response");
        String dataLine = null;
        for (String line : body.split("\\r?\\n")) {
            if (line.startsWith("data: ")) dataLine = line.substring(6);
        }
        JSONObject envelope = JSON.parseObject(StringUtils.defaultIfBlank(dataLine, body).trim());
        if (envelope == null || envelope.getJSONObject("error") != null) {
            throw new IllegalStateException("Firecrawl Public MCP returned an error");
        }
        JSONObject result = envelope.getJSONObject("result");
        if (result == null || Boolean.TRUE.equals(result.getBoolean("isError"))) {
            throw new IllegalStateException("Firecrawl Public MCP tool error");
        }
        JSONArray content = result.getJSONArray("content");
        if (content != null) {
            for (int i = 0; i < content.size(); i++) {
                JSONObject item = content.getJSONObject(i);
                if (item != null && StringUtils.isNotBlank(item.getString("text"))) {
                    return item.getString("text");
                }
            }
        }
        throw new IllegalStateException("Firecrawl Public MCP returned no text");
    }

    private SearchBundle parseResults(String text, SearchRequest request) {
        JSONObject root = JSON.parseObject(text);
        JSONObject data = root == null ? null : root.getJSONObject("data");
        JSONArray rows = data == null ? null : data.getJSONArray("web");
        if (rows == null && root != null) rows = root.getJSONArray("results");
        List<SearchHit> hits = new ArrayList<>();
        if (rows != null) {
            for (int i = 0; i < rows.size(); i++) {
                JSONObject row = rows.getJSONObject(i);
                if (row == null) continue;
                SearchHit hit = SearchSupport.normalizeHit(
                        new SearchHitMetadata(
                                SearchSupport.firstNonBlank(
                                        row.getString("title"), row.getString("name")),
                                SearchSupport.firstNonBlank(
                                        row.getString("url"), row.getString("pageUrl")),
                                SearchSupport.firstNonBlank(
                                        row.getString("description"), row.getString("snippet")),
                                row.getString("favicon"),
                                SearchSupport.firstNonBlank(
                                        row.getString("publishedDate"),
                                        row.getString("publishedTime")),
                                row.getString("author"),
                                SearchSupport.parseImageItems(
                                        row.getJSONArray("images"),
                                        SearchSupport.firstNonBlank(
                                                row.getString("url"), row.getString("pageUrl")),
                                        null),
                                SearchSupport.firstNonBlank(
                                        row.getString("canonicalUrl"), row.getString("sourceURL"))
                        ));
                if (hit != null) hits.add(hit);
            }
        }
        if (hits.isEmpty()) throw new IllegalStateException("Firecrawl Public MCP returned no results");
        SearchDateRange dateRange = request.dateRange();
        var timeFilter = dateRange == null
                ? null
                : SearchDateSupport.queryFilter(dateRange, "date phrase added to query");
        return new SearchBundle(hits, null, timeFilter,
                SearchDateSupport.imageUnsupported(request.includeImages()));
    }
}
