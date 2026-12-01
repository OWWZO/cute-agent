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

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** Diffbot LLM Web Search API。 */
public final class DiffbotSearchProvider implements SearchProvider {

    private final Supplier<RemoteHttpPort> httpSupplier;

    public DiffbotSearchProvider(Supplier<RemoteHttpPort> httpSupplier) {
        this.httpSupplier = httpSupplier;
    }

    @Override
    public String name() {
        return "diffbot";
    }

    @Override
    public SearchBundle search(SearchRequest request) throws Exception {
        String query = SearchSupport.applyDomainFilters(
                request.query(), request.allowedDomains(), request.blockedDomains());
        String endpoint = StringUtils.defaultIfBlank(request.config().baseUrl(),
                "https://llm.diffbot.com/api/v1/web_search");
        String url = endpoint + "?text=" + URLEncoder.encode(query, StandardCharsets.UTF_8)
                + "&size=" + SearchSupport.MAX_RESULTS;
        String responseText = SearchSupport.execute(
                SearchSupport.requireHttp(httpSupplier, "Diffbot"), "GET", url,
                Map.of("Accept", "application/json", "Authorization", "Bearer " + request.config().apiKey()), null);
        JSONObject root = JSON.parseObject(responseText);
        JSONArray rows = root == null ? null : root.getJSONArray("search_results");
        List<SearchHit> hits = new ArrayList<>();
        if (rows != null) {
            for (int i = 0; i < rows.size(); i++) {
                JSONObject row = rows.getJSONObject(i);
                if (row == null) continue;
                SearchHit hit = SearchSupport.normalizeHit(row.getString("title"), row.getString("pageUrl"),
                        SearchSupport.firstNonBlank(row.getString("content"), row.getString("summary")));
                if (hit != null) hits.add(hit);
            }
        }
        if (hits.isEmpty()) throw new IllegalStateException("Diffbot returned no results");
        return new SearchBundle(hits, null);
    }
}
