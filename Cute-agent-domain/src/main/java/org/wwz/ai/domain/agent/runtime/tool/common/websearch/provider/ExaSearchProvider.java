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

import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Exa 搜索：POST /search + x-api-key，正文走 contents.text。
 */
public final class ExaSearchProvider implements SearchProvider {

    private final Supplier<RemoteHttpPort> httpSupplier;

    public ExaSearchProvider(Supplier<RemoteHttpPort> httpSupplier) {
        this.httpSupplier = httpSupplier;
    }

    @Override
    public String name() {
        return "exa";
    }

    @Override
    public SearchBundle search(SearchRequest request) throws Exception {
        String endpoint = StringUtils.defaultIfBlank(
                request.config().baseUrl(), "https://api.exa.ai/search").trim();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", request.query());
        body.put("numResults", SearchSupport.MAX_RESULTS);
        body.put("useAutoprompt", true);
        Map<String, Object> contents = new LinkedHashMap<>();
        contents.put("text", Map.of("maxCharacters", 2000));
        if (request.includeImages()) {
            contents.put("imageLinks", true);
            contents.put("richImageLinks", true);
        }
        body.put("contents", contents);
        SearchDateRange dateRange = request.dateRange();
        if (dateRange != null) {
            if (dateRange.startDate() != null) {
                body.put("startPublishedDate",
                        dateRange.startDate().atStartOfDay().atOffset(ZoneOffset.UTC).toInstant().toString());
            }
            if (dateRange.endDate() != null) {
                body.put("endPublishedDate",
                        dateRange.endDate().atTime(23, 59, 59, 999_000_000)
                                .atOffset(ZoneOffset.UTC).toInstant().toString());
            }
        }
        if (!request.allowedDomains().isEmpty()) {
            body.put("includeDomains", request.allowedDomains());
        }
        if (!request.blockedDomains().isEmpty()) {
            body.put("excludeDomains", request.blockedDomains());
        }

        String responseText = SearchSupport.execute(
                SearchSupport.requireHttp(httpSupplier, "Exa"),
                "POST",
                endpoint,
                Map.of(
                        "Accept", "application/json",
                        "Content-Type", "application/json",
                        "x-api-key", request.config().apiKey()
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
            String snippet = SearchSupport.firstNonBlank(
                    item.getString("text"),
                    item.getString("extract"),
                    item.getString("summary"),
                    item.getString("snippet"));
            if (StringUtils.isNotBlank(snippet) && snippet.length() > 500) {
                snippet = snippet.substring(0, 500);
            }
            List<SearchImage> images = new ArrayList<>();
            addImages(images, item.getJSONArray("imageLinks"), item.getString("url"));
            addImages(images, item.getJSONArray("richImageLinks"), item.getString("url"));
            addImages(images, item.getJSONArray("images"), item.getString("url"));
            JSONObject nestedContents = item.getJSONObject("contents");
            if (nestedContents != null) {
                addImages(images, nestedContents.getJSONArray("imageLinks"), item.getString("url"));
                addImages(images, nestedContents.getJSONArray("richImageLinks"), item.getString("url"));
            }
            if (item.get("image") instanceof String image) {
                images.add(new SearchImage(image, null, item.getString("url"), null, null));
            }
            SearchHit hit = SearchSupport.normalizeHit(
                    new SearchHitMetadata(
                            item.getString("title"),
                            item.getString("url"),
                            snippet,
                            item.getString("favicon"),
                            SearchSupport.firstNonBlank(
                                    item.getString("publishedDate"),
                                    item.getString("published_date")),
                            item.getString("author"),
                            images,
                            SearchSupport.firstNonBlank(
                                    item.getString("canonicalUrl"),
                                    item.getString("canonical_url"))
                    ));
            if (hit != null) {
                hits.add(hit);
            }
        }
        return bundle(hits, dateRange, request.includeImages());
    }

    private static void addImages(List<SearchImage> images, JSONArray array, String pageUrl) {
        images.addAll(SearchSupport.parseImageItems(array, pageUrl, null));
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
