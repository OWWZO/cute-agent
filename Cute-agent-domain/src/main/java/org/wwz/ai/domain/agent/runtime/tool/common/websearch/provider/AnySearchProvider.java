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
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchSupport;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * AnySearch 搜索：POST /v1/search + Bearer token，结果位于 data.results。
 */
public final class AnySearchProvider implements SearchProvider {

    private final Supplier<RemoteHttpPort> httpSupplier;

    public AnySearchProvider(Supplier<RemoteHttpPort> httpSupplier) {
        this.httpSupplier = httpSupplier;
    }

    @Override
    public String name() {
        return "anysearch";
    }

    @Override
    public SearchBundle search(SearchRequest request) throws Exception {
        String endpoint = StringUtils.defaultIfBlank(
                request.config().baseUrl(), "https://api.anysearch.com/v1/search").trim();
        SearchDateRange dateRange = request.dateRange();
        String query = request.query();
        if (!request.allowedDomains().isEmpty()) {
            query = SearchSupport.applyDomainFilters(request.query(), request.allowedDomains(), List.of());
        } else if (!request.blockedDomains().isEmpty()) {
            query = SearchSupport.applyDomainFilters(request.query(), List.of(), request.blockedDomains());
        }
        if (dateRange != null) {
            query = SearchDateSupport.appendQueryHint(query, dateRange);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", query);
        body.put("max_results", SearchSupport.MAX_RESULTS);

        String responseText = SearchSupport.execute(
                SearchSupport.requireHttp(httpSupplier, "AnySearch"),
                "POST",
                endpoint,
                Map.of(
                        "Accept", "application/json",
                        "Content-Type", "application/json",
                        "Authorization", "Bearer " + request.config().apiKey()
                ),
                JSON.toJSONString(body));

        JSONObject root = JSON.parseObject(responseText);
        JSONObject data = root == null ? null : root.getJSONObject("data");
        JSONArray results = data == null ? null : data.getJSONArray("results");
        List<SearchHit> hits = new ArrayList<>();
        if (results == null) {
            return bundle(hits, dateRange, request.includeImages());
        }
        for (int i = 0; i < results.size(); i++) {
            JSONObject item = results.getJSONObject(i);
            if (item == null) {
                continue;
            }
            String snippet = SearchSupport.firstNonBlank(
                    item.getString("snippet"),
                    item.getString("content"));
            if (StringUtils.isNotBlank(snippet) && snippet.length() > 500) {
                snippet = snippet.substring(0, 500);
            }
            SearchHit hit = SearchSupport.normalizeHit(
                    new SearchHitMetadata(
                            item.getString("title"),
                            item.getString("url"),
                            snippet,
                            item.getString("faviconUrl"),
                            SearchSupport.firstNonBlank(
                                    item.getString("publishedDate"),
                                    item.getString("published_date")),
                            item.getString("author"),
                            SearchSupport.parseImageItems(
                                    item.getJSONArray("images"), item.getString("url"), null),
                            item.getString("canonicalUrl")
                    ));
            if (hit != null) {
                hits.add(hit);
            }
        }
        return bundle(hits, dateRange, request.includeImages());
    }

    private SearchBundle bundle(List<SearchHit> hits,
                                SearchDateRange dateRange,
                                boolean includeImages) {
        var timeFilter = dateRange == null
                ? null
                : SearchDateSupport.queryFilter(dateRange, "date phrase added to query");
        return new SearchBundle(hits, null, timeFilter,
                SearchDateSupport.imageUnsupported(includeImages));
    }
}
