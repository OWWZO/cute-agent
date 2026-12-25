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
 * Keenable 备用搜索：POST /v1/search + X-API-Key。
 * <p>
 * 排在其他有 Key 后端之后、keyless 之前。未知参数会被服务端以 400 拒绝，
 * 因此只发送官方文档列出的字段：query / max_results / snippet_max_length /
 * site / exclude_domains / published_after / published_before。
 * 单个白名单域名走原生 {@code site}，多个白名单域名退回 site: 查询语法；
 * 黑名单走原生 {@code exclude_domains}。不提供图片与 favicon。
 */
public final class KeenableSearchProvider implements SearchProvider {

    private final Supplier<RemoteHttpPort> httpSupplier;

    public KeenableSearchProvider(Supplier<RemoteHttpPort> httpSupplier) {
        this.httpSupplier = httpSupplier;
    }

    @Override
    public String name() {
        return "keenable";
    }

    @Override
    public SearchBundle search(SearchRequest request) throws Exception {
        String endpoint = StringUtils.defaultIfBlank(
                request.config().baseUrl(), "https://api.keenable.ai/v1/search").trim();
        List<String> allowed = request.allowedDomains() == null
                ? List.of() : request.allowedDomains();
        String query = allowed.size() > 1
                ? SearchSupport.applyDomainFilters(request.query(), allowed, List.of())
                : request.query();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", query);
        body.put("max_results", SearchSupport.MAX_RESULTS);
        body.put("snippet_max_length", 1000);
        if (allowed.size() == 1) {
            body.put("site", allowed.get(0));
        }
        if (request.blockedDomains() != null && !request.blockedDomains().isEmpty()) {
            body.put("exclude_domains", request.blockedDomains());
        }
        SearchDateRange dateRange = request.dateRange();
        if (dateRange != null) {
            if (dateRange.startDate() != null) {
                body.put("published_after", dateRange.startDate().toString());
            }
            if (dateRange.endDate() != null) {
                body.put("published_before", dateRange.endDate().toString());
            }
        }

        String responseText = SearchSupport.execute(
                SearchSupport.requireHttp(httpSupplier, "Keenable"),
                "POST",
                endpoint,
                Map.of(
                        "Accept", "application/json",
                        "Content-Type", "application/json",
                        "X-API-Key", StringUtils.defaultString(request.config().apiKey())
                ),
                JSON.toJSONString(body));

        JSONObject root = JSON.parseObject(responseText);
        JSONArray results = root == null ? null : root.getJSONArray("results");
        List<SearchHit> hits = new ArrayList<>();
        if (results == null) {
            return bundle(hits, dateRange, request.includeImages());
        }
        for (int i = 0; i < results.size(); i++) {
            JSONObject item = results.getJSONObject(i);
            if (item == null) {
                continue;
            }
            SearchHit hit = SearchSupport.normalizeHit(
                    new SearchHitMetadata(
                            item.getString("title"),
                            item.getString("url"),
                            item.getString("snippet"),
                            item.getString("favicon"),
                            SearchSupport.firstNonBlank(
                                    item.getString("published_at"),
                                    item.getString("publishedDate")),
                            item.getString("author"),
                            List.of(),
                            null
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
                SearchDateSupport.imageUnsupported(includeImages));
    }
}
