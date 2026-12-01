package org.wwz.ai.domain.agent.runtime.tool.common.websearch.provider;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchBundle;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchHit;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchProvider;
import org.wwz.ai.domain.agent.runtime.tool.common.websearch.SearchSupport;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Firecrawl 搜索：POST /v2/search + Bearer token。
 * v2 响应把网页结果放在 {@code data.web}，旧版为 {@code data} 数组，两种都要兼容。
 */
public final class FirecrawlSearchProvider implements SearchProvider {

    private final Supplier<RemoteHttpPort> httpSupplier;

    public FirecrawlSearchProvider(Supplier<RemoteHttpPort> httpSupplier) {
        this.httpSupplier = httpSupplier;
    }

    @Override
    public String name() {
        return "firecrawl";
    }

    @Override
    public SearchBundle search(SearchRequest request) throws Exception {
        String endpoint = StringUtils.defaultIfBlank(
                request.config().baseUrl(), "https://api.firecrawl.dev/v2/search").trim();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", SearchSupport.applyDomainFilters(
                request.query(), request.allowedDomains(), request.blockedDomains()));
        body.put("limit", SearchSupport.MAX_RESULTS);

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        headers.put("Content-Type", "application/json");
        if (StringUtils.isNotBlank(request.config().apiKey())) {
            headers.put("Authorization", "Bearer " + request.config().apiKey());
        }

        String responseText = SearchSupport.execute(
                SearchSupport.requireHttp(httpSupplier, "Firecrawl"),
                "POST",
                endpoint,
                headers,
                JSON.toJSONString(body));

        JSONObject root = JSON.parseObject(responseText);
        List<SearchHit> hits = new ArrayList<>();
        JSONArray results = extractResults(root);
        if (results == null) {
            return new SearchBundle(hits, null);
        }
        for (int i = 0; i < results.size(); i++) {
            JSONObject item = results.getJSONObject(i);
            if (item == null) {
                continue;
            }
            String snippet = SearchSupport.firstNonBlank(
                    item.getString("description"),
                    item.getString("snippet"),
                    item.getString("markdown"));
            if (StringUtils.isNotBlank(snippet) && snippet.length() > 500) {
                snippet = snippet.substring(0, 500);
            }
            SearchHit hit = SearchSupport.normalizeHit(
                    item.getString("title"), item.getString("url"), snippet);
            if (hit != null) {
                hits.add(hit);
            }
        }
        return new SearchBundle(hits, null);
    }

    /**
     * v2 返回 {@code {"data":{"web":[...]}}}，旧版返回 {@code {"data":[...]}}。
     * 不能用 {@code getJSONArray("data")} 直接读：对象形态会走类型转换并抛异常。
     */
    private JSONArray extractResults(JSONObject root) {
        if (root == null) {
            return null;
        }
        Object data = root.get("data");
        if (data instanceof JSONArray array) {
            return array;
        }
        if (data instanceof JSONObject object) {
            return object.getJSONArray("web");
        }
        return null;
    }
}
