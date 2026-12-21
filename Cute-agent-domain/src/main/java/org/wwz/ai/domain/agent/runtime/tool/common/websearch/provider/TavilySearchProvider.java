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
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchImage;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchSupport;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Tavily 搜索。原生支持域名白名单/黑名单，优先放入请求字段。
 * apiKey 为空时使用官方 keyless 模式，必须带 X-Tavily-Access-Mode 请求头。
 */
public final class TavilySearchProvider implements SearchProvider {

    private final Supplier<RemoteHttpPort> httpSupplier;

    public TavilySearchProvider(Supplier<RemoteHttpPort> httpSupplier) {
        this.httpSupplier = httpSupplier;
    }

    @Override
    public String name() {
        return "tavily";
    }

    @Override
    public SearchBundle search(SearchRequest request) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", request.query());
        body.put("max_results", SearchSupport.MAX_RESULTS);
        body.put("search_depth", "basic");
        body.put("include_answer", false);
        body.put("include_favicon", true);
        body.put("include_images", request.includeImages());
        SearchDateRange dateRange = request.dateRange();
        if (dateRange != null) {
            if (dateRange.startDate() != null) {
                body.put("start_date", dateRange.startDate().toString());
            }
            if (dateRange.endDate() != null) {
                body.put("end_date", dateRange.endDate().toString());
            }
        }
        if (!request.allowedDomains().isEmpty()) {
            body.put("include_domains", request.allowedDomains());
        }
        if (!request.blockedDomains().isEmpty()) {
            body.put("exclude_domains", request.blockedDomains());
        }

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json");
        if (StringUtils.isBlank(request.config().apiKey())) {
            headers.put("X-Tavily-Access-Mode", "keyless");
        } else {
            headers.put("Authorization", "Bearer " + request.config().apiKey());
        }

        String responseText = SearchSupport.execute(
                SearchSupport.requireHttp(httpSupplier, "Tavily"),
                "POST",
                StringUtils.defaultIfBlank(request.config().baseUrl(), "https://api.tavily.com/search"),
                headers,
                JSON.toJSONString(body));

        JSONObject root = JSON.parseObject(responseText);
        JSONArray results = root == null ? null : root.getJSONArray("results");
        JSONArray rootImages = root == null ? null : root.getJSONArray("images");
        List<SearchHit> hits = new ArrayList<>();
        if (results == null) {
            return bundle(hits, dateRange, request.includeImages());
        }
        for (int i = 0; i < results.size(); i++) {
            JSONObject item = results.getJSONObject(i);
            if (item == null) {
                continue;
            }
            List<SearchImage> images = new ArrayList<>(SearchSupport.parseImageItems(
                    item.getJSONArray("images"), item.getString("url"), null));
            if (i == 0 && images.isEmpty() && rootImages != null) {
                images.addAll(SearchSupport.parseImageItems(
                        rootImages, item.getString("url"), null));
            }
            SearchHit hit = SearchSupport.normalizeHit(
                    new SearchHitMetadata(
                            item.getString("title"),
                            item.getString("url"),
                            item.getString("content"),
                            item.getString("favicon"),
                            SearchSupport.firstNonBlank(
                                    item.getString("published_date"),
                                    item.getString("publishedDate")),
                            item.getString("author"),
                            images,
                            SearchSupport.firstNonBlank(
                                    item.getString("canonical_url"),
                                    item.getString("canonicalUrl"))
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
        return new SearchBundle(
                hits,
                null,
                dateRange == null ? null : SearchDateSupport.providerFilter(dateRange, null),
                SearchDateSupport.imageApplied(includeImages));
    }
}
