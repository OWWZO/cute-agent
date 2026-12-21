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

/** LangSearch Web Search API。 */
public final class LangSearchProvider implements SearchProvider {

    private final Supplier<RemoteHttpPort> httpSupplier;

    public LangSearchProvider(Supplier<RemoteHttpPort> httpSupplier) {
        this.httpSupplier = httpSupplier;
    }

    @Override
    public String name() {
        return "langsearch";
    }

    @Override
    public SearchBundle search(SearchRequest request) throws Exception {
        SearchDateRange dateRange = request.dateRange();
        String query = SearchSupport.applyDomainFilters(
                request.query(), request.allowedDomains(), request.blockedDomains());
        String freshness = "noLimit";
        String relative = SearchDateSupport.relativeWindow(dateRange);
        if (relative != null) {
            freshness = switch (relative) {
                case "day" -> "oneDay";
                case "week" -> "oneWeek";
                case "month" -> "oneMonth";
                case "year" -> "oneYear";
                default -> "noLimit";
            };
        } else if (dateRange != null) {
            query = SearchDateSupport.appendQueryHint(query, dateRange);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", query);
        body.put("count", SearchSupport.MAX_RESULTS);
        body.put("freshness", freshness);
        body.put("summary", false);

        String responseText = SearchSupport.execute(
                SearchSupport.requireHttp(httpSupplier, "LangSearch"), "POST",
                StringUtils.defaultIfBlank(request.config().baseUrl(), "https://api.langsearch.com/v1/web-search"),
                Map.of("Accept", "application/json", "Content-Type", "application/json",
                        "Authorization", "Bearer " + request.config().apiKey()),
                JSON.toJSONString(body));
        JSONObject root = JSON.parseObject(responseText);
        JSONObject data = root == null ? null : root.getJSONObject("data");
        JSONObject pages = data == null ? null : data.getJSONObject("webPages");
        JSONArray rows = pages == null ? null : pages.getJSONArray("value");
        List<SearchHit> hits = new ArrayList<>();
        if (rows != null) {
            for (int i = 0; i < rows.size(); i++) {
                JSONObject row = rows.getJSONObject(i);
                if (row == null) continue;
                SearchHit hit = SearchSupport.normalizeHit(
                        new SearchHitMetadata(
                                row.getString("name"),
                                row.getString("url"),
                                SearchSupport.firstNonBlank(
                                        row.getString("snippet"), row.getString("summary"),
                                        row.getString("mainText")),
                                SearchSupport.firstNonBlank(
                                        row.getString("favicon"), row.getString("icon")),
                                SearchSupport.firstNonBlank(
                                        row.getString("publishedDate"),
                                        row.getString("datePublished")),
                                row.getString("author"),
                                SearchSupport.parseImageItems(
                                        row.getJSONArray("images"), row.getString("url"), null),
                                row.getString("canonicalUrl")
                        ));
                if (hit != null) hits.add(hit);
            }
        }
        if (hits.isEmpty()) throw new IllegalStateException("LangSearch returned no results");
        var timeFilter = dateRange == null
                ? null
                : relative != null
                ? SearchDateSupport.providerFilter(dateRange, null)
                : SearchDateSupport.queryFilter(dateRange, "LangSearch freshness has no exact date range");
        return new SearchBundle(hits, null, timeFilter,
                SearchDateSupport.imageUnsupported(request.includeImages()));
    }
}
