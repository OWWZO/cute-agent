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

/** Exa/Parallel 的远程无 Key MCP JSON-RPC 搜索适配。 */
public final class KeylessMcpSearchProvider implements SearchProvider {

    private final String name;
    private final String tool;
    private final Supplier<RemoteHttpPort> httpSupplier;

    public KeylessMcpSearchProvider(String name, String tool, Supplier<RemoteHttpPort> httpSupplier) {
        this.name = name;
        this.tool = tool;
        this.httpSupplier = httpSupplier;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public SearchBundle search(SearchRequest request) throws Exception {
        Map<String, Object> arguments = new LinkedHashMap<>();
        String query = SearchSupport.applyDomainFilters(
                request.query(), request.allowedDomains(), request.blockedDomains());
        if (request.dateRange() != null) {
            query = SearchDateSupport.appendQueryHint(query, request.dateRange());
        }
        if ("exa-mcp".equals(name)) {
            arguments.put("query", query);
            arguments.put("numResults", SearchSupport.MAX_RESULTS);
        } else {
            arguments.put("objective", query);
            arguments.put("search_queries", List.of(query));
        }
        Map<String, Object> params = Map.of("name", tool, "arguments", arguments);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("jsonrpc", "2.0");
        payload.put("id", 1);
        payload.put("method", "tools/call");
        payload.put("params", params);
        RemoteHttpResponse response = SearchSupport.executeDetailed(
                SearchSupport.requireHttp(httpSupplier, name), "POST", endpoint(request),
                Map.of("Accept", "application/json, text/event-stream", "Content-Type", "application/json", "User-Agent", "Cute-agent"),
                JSON.toJSONString(payload));
        if (response.getStatusCode() < 200 || response.getStatusCode() >= 300) {
            throw new IllegalStateException(name + " MCP HTTP " + response.getStatusCode());
        }
        String text = parseText(response.getBody());
        if ("parallel-mcp".equals(name)) return parseParallel(text, request);
        return parseExa(text, request);
    }

    private String endpoint(SearchRequest request) {
        return StringUtils.defaultIfBlank(request.config().baseUrl(),
                "exa-mcp".equals(name) ? "https://mcp.exa.ai/mcp" : "https://search.parallel.ai/mcp");
    }

    private String parseText(String body) {
        if (StringUtils.isBlank(body)) throw new IllegalStateException(name + " MCP empty response");
        JSONObject envelope = null;
        String raw = body.trim();
        if (raw.startsWith("{")) envelope = JSON.parseObject(raw);
        if (envelope == null) {
            for (String line : raw.split("\\r?\\n")) {
                if (line.startsWith("data: ")) {
                    envelope = JSON.parseObject(line.substring(6));
                    break;
                }
            }
        }
        if (envelope == null) throw new IllegalStateException(name + " MCP invalid response");
        if (envelope.getJSONObject("error") != null) throw new IllegalStateException(String.valueOf(envelope.get("error")));
        JSONObject result = envelope.getJSONObject("result");
        JSONArray content = result == null ? null : result.getJSONArray("content");
        if (result != null && Boolean.TRUE.equals(result.getBoolean("isError"))) throw new IllegalStateException("MCP tool error");
        if (content == null) throw new IllegalStateException(name + " MCP has no content");
        for (int i = 0; i < content.size(); i++) {
            JSONObject item = content.getJSONObject(i);
            if (item != null && StringUtils.isNotBlank(item.getString("text"))) return item.getString("text");
        }
        throw new IllegalStateException(name + " MCP has no text");
    }

    private SearchBundle parseParallel(String text, SearchRequest request) {
        JSONObject root = JSON.parseObject(text);
        JSONArray rows = root == null ? null : root.getJSONArray("results");
        List<SearchHit> hits = new ArrayList<>();
        if (rows != null) for (int i = 0; i < rows.size(); i++) {
            JSONObject row = rows.getJSONObject(i);
            if (row == null) continue;
            SearchHit hit = SearchSupport.normalizeHit(
                    new SearchHitMetadata(
                            row.getString("title"),
                            row.getString("url"),
                            String.join(" ", row.getJSONArray("excerpts") == null
                                    ? List.<String>of()
                                    : row.getJSONArray("excerpts").toJavaList(String.class)),
                            row.getString("faviconUrl"),
                            row.getString("publishedDate"),
                            row.getString("author"),
                            SearchSupport.parseImageItems(
                                    row.getJSONArray("images"), row.getString("url"), null),
                            row.getString("canonicalUrl")
                    ));
            if (hit != null) hits.add(hit);
        }
        if (hits.isEmpty()) throw new IllegalStateException("Parallel MCP returned no results");
        return bundle(hits, request);
    }

    private SearchBundle parseExa(String text, SearchRequest request) {
        List<SearchHit> hits = new ArrayList<>();
        for (String block : text.split("\\n---\\n")) {
            String title = field(block, "Title:");
            String url = field(block, "URL:");
            String highlights = field(block, "Highlights:");
            SearchHit hit = SearchSupport.normalizeHit(
                    new SearchHitMetadata(
                            title,
                            url,
                            highlights,
                            field(block, "Favicon:"),
                            field(block, "Published:"),
                            field(block, "Author:"),
                            List.of(),
                            null
                    ));
            if (hit != null) hits.add(hit);
        }
        if (hits.isEmpty()) throw new IllegalStateException("Exa MCP returned no results");
        return bundle(hits, request);
    }

    private SearchBundle bundle(List<SearchHit> hits, SearchRequest request) {
        SearchDateRange dateRange = request.dateRange();
        var timeFilter = dateRange == null
                ? null
                : SearchDateSupport.queryFilter(dateRange, "date phrase added to query");
        return new SearchBundle(hits, null, timeFilter,
                SearchDateSupport.imageUnsupported(request.includeImages()));
    }

    private String field(String block, String label) {
        for (String line : block.split("\\r?\\n")) if (line.startsWith(label)) return line.substring(label.length()).trim();
        return "";
    }
}
