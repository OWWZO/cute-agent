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

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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
        SearchDateRange dateRange = request.dateRange();
        if (dateRange != null) {
            String tbs = firecrawlTbs(dateRange);
            if (tbs != null) {
                body.put("tbs", tbs);
            }
        }
        if (request.includeImages()) {
            body.put("sources", List.of("web", "images"));
        }

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        headers.put("Content-Type", "application/json");
        if (StringUtils.isNotBlank(request.config().apiKey())) {
            headers.put("Authorization", "Bearer " + request.config().apiKey());
        }

        String responseText;
        boolean imagesSent = request.includeImages();
        try {
            responseText = SearchSupport.execute(
                    SearchSupport.requireHttp(httpSupplier, "Firecrawl"),
                    "POST",
                    endpoint,
                    headers,
                    JSON.toJSONString(body));
        } catch (Exception e) {
            if (!request.includeImages()) {
                throw e;
            }
            body.remove("sources");
            imagesSent = false;
            responseText = SearchSupport.execute(
                    SearchSupport.requireHttp(httpSupplier, "Firecrawl"),
                    "POST",
                    endpoint,
                    headers,
                    JSON.toJSONString(body));
        }

        JSONObject root = JSON.parseObject(responseText);
        List<SearchHit> hits = new ArrayList<>();
        JSONArray results = extractResults(root);
        if (results == null) {
            return bundle(hits, dateRange, request.includeImages(), request.includeImages() && imagesSent);
        }
        List<SearchImage> sharedImages = extractImages(root);
        for (int i = 0; i < results.size(); i++) {
            JSONObject item = results.getJSONObject(i);
            if (item == null) {
                continue;
            }
            JSONObject metadata = item.getJSONObject("metadata");
            String snippet = SearchSupport.firstNonBlank(
                    item.getString("description"),
                    item.getString("snippet"),
                    item.getString("markdown"));
            if (StringUtils.isNotBlank(snippet) && snippet.length() > 500) {
                snippet = snippet.substring(0, 500);
            }
            List<SearchImage> images = new ArrayList<>(SearchSupport.parseImageItems(
                    item.getJSONArray("images"), item.getString("url"), null));
            if (i == 0 && images.isEmpty()) {
                images.addAll(sharedImages);
            }
            SearchHit hit = SearchSupport.normalizeHit(
                    new SearchHitMetadata(
                            item.getString("title"),
                            item.getString("url"),
                            snippet,
                            SearchSupport.firstNonBlank(
                                    item.getString("favicon"),
                                    metadata == null ? null : metadata.getString("favicon")),
                            SearchSupport.firstNonBlank(
                                    item.getString("publishedDate"),
                                    item.getString("publishedTime"),
                                    metadata == null ? null : SearchSupport.firstNonBlank(
                                            metadata.getString("publishedDate"),
                                            metadata.getString("publishedTime"))),
                            SearchSupport.firstNonBlank(
                                    item.getString("author"),
                                    metadata == null ? null : metadata.getString("author")),
                            images,
                            SearchSupport.firstNonBlank(
                                    item.getString("canonicalUrl"),
                                    metadata == null ? null : metadata.getString("sourceURL"))
                    ));
            if (hit != null) {
                hits.add(hit);
            }
        }
        return bundle(hits, dateRange, request.includeImages(), request.includeImages() && imagesSent);
    }

    private static String firecrawlTbs(SearchDateRange range) {
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("MM/dd/yyyy", Locale.US);
        List<String> parts = new ArrayList<>();
        if (range.startDate() != null) {
            parts.add("cd_min:" + formatter.format(range.startDate()));
        }
        if (range.endDate() != null) {
            parts.add("cd_max:" + formatter.format(range.endDate()));
        }
        if (parts.isEmpty()) {
            return null;
        }
        return "cdr:1," + String.join(",", parts);
    }

    private static List<SearchImage> extractImages(JSONObject root) {
        if (root == null) {
            return List.of();
        }
        Object data = root.get("data");
        JSONArray images = null;
        if (data instanceof JSONObject object) {
            images = object.getJSONArray("images");
        }
        if (images == null) {
            images = root.getJSONArray("images");
        }
        return SearchSupport.parseImageItems(images, null, null);
    }

    private SearchBundle bundle(List<SearchHit> hits,
                                SearchDateRange dateRange,
                                boolean includeImages,
                                boolean imageApplied) {
        var timeFilter = dateRange == null
                ? null
                : SearchDateSupport.providerFilter(dateRange, null);
        var imageResult = !includeImages
                ? SearchDateSupport.imageUnsupported(false)
                : imageApplied
                ? SearchDateSupport.imageApplied(true)
                : SearchDateSupport.imageUnsupported(true);
        return new SearchBundle(
                hits,
                null,
                timeFilter,
                imageResult);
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
