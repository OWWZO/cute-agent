package org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchBundle;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchDateRange;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchDateSupport;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchHit;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchHitMetadata;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchSupport;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Brave 搜索。域名过滤通过查询语法表达，响应结构位于 {@code web.results}。
 */
public final class BraveSearchProvider implements SearchProvider {

    private final Supplier<RemoteHttpPort> httpSupplier;

    public BraveSearchProvider(Supplier<RemoteHttpPort> httpSupplier) {
        this.httpSupplier = httpSupplier;
    }

    @Override
    public String name() {
        return "brave";
    }

    @Override
    public SearchBundle search(SearchRequest request) throws Exception {
        String filteredQuery = SearchSupport.applyDomainFilters(
                request.query(), request.allowedDomains(), request.blockedDomains());
        SearchDateRange dateRange = request.dateRange();
        String freshness = null;
        if (dateRange != null && dateRange.startDate() != null && dateRange.endDate() != null) {
            freshness = dateRange.startDate() + "to" + dateRange.endDate();
        } else if (dateRange != null) {
            filteredQuery = SearchDateSupport.appendQueryHint(filteredQuery, dateRange);
        }
        String url = "https://api.search.brave.com/res/v1/web/search?q="
                + URLEncoder.encode(filteredQuery, StandardCharsets.UTF_8)
                + "&count=" + SearchSupport.MAX_RESULTS;
        if (freshness != null) {
            url += "&freshness=" + URLEncoder.encode(freshness, StandardCharsets.UTF_8);
        }

        String responseText = SearchSupport.execute(
                SearchSupport.requireHttp(httpSupplier, "Brave"),
                "GET",
                url,
                Map.of(
                        "Accept", "application/json",
                        "X-Subscription-Token", request.config().apiKey()
                ),
                null);

        JSONObject root = JSON.parseObject(responseText);
        JSONObject web = root == null ? null : root.getJSONObject("web");
        JSONArray results = web == null ? null : web.getJSONArray("results");
        List<SearchHit> hits = new ArrayList<>();
        if (results == null) {
            return bundle(hits, dateRange, freshness != null, request.includeImages());
        }
        for (int i = 0; i < results.size(); i++) {
            JSONObject item = results.getJSONObject(i);
            if (item == null) {
                continue;
            }
            JSONObject metaUrl = item.getJSONObject("meta_url");
            String favicon = metaUrl == null ? null : metaUrl.getString("favicon");
            SearchHit hit = SearchSupport.normalizeHit(
                    new SearchHitMetadata(
                            item.getString("title"),
                            item.getString("url"),
                            item.getString("description"),
                            favicon,
                            SearchSupport.firstNonBlank(
                                    item.getString("page_age"),
                                    item.getString("age")),
                            item.getString("author"),
                            SearchSupport.parseImageItems(
                                    item.getJSONArray("images"), item.getString("url"), null),
                            item.getString("canonical_url")
                    ));
            if (hit != null) {
                hits.add(hit);
            }
        }
        return bundle(hits, dateRange, freshness != null, request.includeImages());
    }

    private SearchBundle bundle(List<SearchHit> hits,
                                SearchDateRange dateRange,
                                boolean nativeFilter,
                                boolean includeImages) {
        var timeFilter = dateRange == null
                ? null
                : nativeFilter
                ? SearchDateSupport.providerFilter(dateRange, null)
                : SearchDateSupport.queryFilter(dateRange, "single-sided date range is added to query");
        return new SearchBundle(hits, null, timeFilter,
                SearchDateSupport.imageUnsupported(includeImages));
    }
}
