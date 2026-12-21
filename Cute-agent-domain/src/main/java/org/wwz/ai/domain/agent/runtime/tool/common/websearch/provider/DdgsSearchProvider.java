package org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchBundle;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchDateRange;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchDateSupport;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchHit;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchHitMetadata;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchImageResult;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchSupport;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchTimeFilter;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** 通过本地 cute-tool 的 DDGS 端点搜索；DDGS 本身不需要 API Key。 */
public final class DdgsSearchProvider implements SearchProvider {

    private final Supplier<RemoteHttpPort> httpSupplier;

    public DdgsSearchProvider(Supplier<RemoteHttpPort> httpSupplier) {
        this.httpSupplier = httpSupplier;
    }

    @Override
    public String name() {
        return "ddgs";
    }

    @Override
    public SearchBundle search(SearchRequest request) throws Exception {
        String endpoint = StringUtils.trimToNull(request.config().baseUrl());
        if (endpoint == null) {
            throw new IllegalStateException("DDGS endpoint 未配置");
        }
        JSONObject body = new JSONObject();
        body.put("requestId", "web-search-ddgs");
        // Python /web_search 默认 mode=auto；显式 ddgs 防止 Java 的 DDGS 回退再次进入整条 auto 链。
        body.put("mode", "ddgs");
        String query = SearchSupport.applyDomainFilters(
                request.query(), request.allowedDomains(), request.blockedDomains());
        SearchDateRange dateRange = request.dateRange();
        body.put("query", query);
        body.put("maxResults", SearchSupport.MAX_RESULTS);
        body.put("includeImages", request.includeImages());
        if (dateRange != null) {
            if (dateRange.startDate() != null) {
                body.put("startDate", dateRange.startDate().toString());
            }
            if (dateRange.endDate() != null) {
                body.put("endDate", dateRange.endDate().toString());
            }
        }
        String responseText = SearchSupport.execute(
                SearchSupport.requireHttp(httpSupplier, "DDGS"), "POST", endpoint,
                Map.of("Accept", "application/json", "Content-Type", "application/json"),
                body.toJSONString());
        JSONObject root = JSON.parseObject(responseText);
        JSONArray rows = root == null ? null : root.getJSONArray("data");
        List<SearchHit> hits = new ArrayList<>();
        if (rows != null) {
            for (int i = 0; i < rows.size(); i++) {
                JSONObject row = rows.getJSONObject(i);
                if (row == null) continue;
                SearchHit hit = SearchSupport.normalizeHit(
                        new SearchHitMetadata(
                                row.getString("title"),
                                row.getString("url"),
                                row.getString("snippet"),
                                row.getString("faviconUrl"),
                                row.getString("publishedDate"),
                                row.getString("author"),
                                SearchSupport.parseImageItems(
                                        row.getJSONArray("images"), row.getString("url"), null),
                                row.getString("canonicalUrl")
                        ));
                if (hit != null) hits.add(hit);
            }
        }
        if (hits.isEmpty()) throw new IllegalStateException("DDGS 返回空结果");
        return new SearchBundle(
                hits,
                null,
                readTimeFilter(root, dateRange),
                readImageResult(root, request.includeImages()));
    }

    private SearchTimeFilter readTimeFilter(JSONObject root, SearchDateRange dateRange) {
        if (dateRange == null) {
            return null;
        }
        JSONObject raw = root == null ? null : root.getJSONObject("timeFilter");
        if (raw != null) {
            return new SearchTimeFilter(
                    raw.getString("startDate"),
                    raw.getString("endDate"),
                    Boolean.TRUE.equals(raw.getBoolean("applied")),
                    raw.getString("mode"),
                    raw.getString("reason"));
        }
        return SearchDateSupport.relativeWindow(dateRange) != null
                ? SearchDateSupport.providerFilter(dateRange, null)
                : SearchDateSupport.queryFilter(dateRange, "DDGS only maps exact relative windows");
    }

    private SearchImageResult readImageResult(JSONObject root, boolean requested) {
        JSONObject raw = root == null ? null : root.getJSONObject("imageResult");
        if (raw == null) {
            return SearchDateSupport.imageUnsupported(requested);
        }
        return new SearchImageResult(
                Boolean.TRUE.equals(raw.getBoolean("requested")),
                Boolean.TRUE.equals(raw.getBoolean("applied")),
                raw.getString("mode"),
                raw.getString("reason"));
    }
}
