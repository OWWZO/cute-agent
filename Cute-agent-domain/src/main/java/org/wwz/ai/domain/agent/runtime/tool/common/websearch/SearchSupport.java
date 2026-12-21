package org.wwz.ai.domain.agent.runtime.tool.common.websearch;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpRequest;

import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 各 provider 共用的 HTTP / 结果归一工具。
 */
public final class SearchSupport {

    /** 单次搜索最多返回条数。 */
    public static final int MAX_RESULTS = 8;
    /** provider HTTP 超时。 */
    public static final long HTTP_TIMEOUT_SECONDS = 60L;

    private SearchSupport() {
    }

    /** 按 provider 语义把域名过滤拼进查询串。 */
    public static String applyDomainFilters(String query,
                                            List<String> allowedDomains,
                                            List<String> blockedDomains) {
        // allowed 与 blocked 已在入口互斥校验；这里仅负责转换为各 provider 都能理解的 site 语法。
        StringBuilder sb = new StringBuilder();
        if (allowedDomains != null && !allowedDomains.isEmpty()) {
            sb.append('(');
            for (int i = 0; i < allowedDomains.size(); i++) {
                if (i > 0) {
                    sb.append(" OR ");
                }
                sb.append("site:").append(allowedDomains.get(i));
            }
            sb.append(") ");
        }
        if (blockedDomains != null) {
            for (String domain : blockedDomains) {
                sb.append("-site:").append(domain).append(' ');
            }
        }
        sb.append(query);
        return sb.toString().trim();
    }

    /** 归一单条结果；url 为空返回 null。 */
    public static SearchHit normalizeHit(SearchHitMetadata metadata) {
        if (metadata == null || StringUtils.isBlank(metadata.url())) {
            return null;
        }
        String url = metadata.url().trim();
        String safeTitle = StringUtils.defaultIfBlank(metadata.title(), url).trim();
        String canonical = normalizeHttpUrl(metadata.canonicalUrl());
        String normalized = UrlIdentity.normalize(url);
        return new SearchHit(
                safeTitle,
                url,
                StringUtils.defaultString(metadata.snippet()).trim(),
                normalizeFaviconUrl(metadata.faviconUrl()),
                normalizePublishedDate(metadata.publishedDate()),
                StringUtils.trimToNull(metadata.author()),
                normalizeImages(metadata.images(), url),
                canonical,
                normalized);
    }

    static String normalizeFaviconUrl(String raw) {
        return normalizeHttpUrl(raw);
    }

    static String normalizeHttpUrl(String raw) {
        if (StringUtils.isBlank(raw)) {
            return null;
        }
        String candidate = raw.trim();
        if (candidate.startsWith("//")) {
            candidate = "https:" + candidate;
        }
        try {
            java.net.URI uri = java.net.URI.create(candidate);
            String scheme = uri.getScheme();
            if (scheme == null
                    || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                    || StringUtils.isBlank(uri.getHost())) {
                return null;
            }
            return uri.toString();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static List<SearchImage> normalizeImages(List<SearchImage> images, String pageUrl) {
        if (images == null || images.isEmpty()) {
            return List.of();
        }
        Map<String, SearchImage> result = new LinkedHashMap<>();
        for (SearchImage image : images) {
            if (image == null) {
                continue;
            }
            String imageUrl = normalizeHttpUrl(image.imageUrl());
            if (imageUrl == null) {
                continue;
            }
            SearchImage normalized = new SearchImage(
                    imageUrl,
                    normalizeHttpUrl(image.thumbnailUrl()),
                    normalizeHttpUrl(StringUtils.defaultIfBlank(image.pageUrl(), pageUrl)),
                    StringUtils.trimToNull(image.title()),
                    StringUtils.trimToNull(image.sourceDomain()));
            result.putIfAbsent(imageUrl, normalized);
            if (result.size() >= 6) {
                break;
            }
        }
        return new ArrayList<>(result.values());
    }

    /** provider 日期格式差异较大，统一归一为 YYYY-MM-DD，无法解析时返回 null。 */
    public static String normalizePublishedDate(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number number) {
            long value = number.longValue();
            if (value <= 0) {
                return null;
            }
            Instant instant = value > 10_000_000_000L
                    ? Instant.ofEpochMilli(value)
                    : Instant.ofEpochSecond(value);
            return instant.atOffset(ZoneOffset.UTC).toLocalDate().toString();
        }
        String text = String.valueOf(raw).trim();
        if (StringUtils.isBlank(text) || "unknown".equalsIgnoreCase(text)) {
            return null;
        }
        if (text.matches("\\d{10,13}")) {
            return normalizePublishedDate(Long.parseLong(text));
        }
        try {
            return LocalDate.parse(text, DateTimeFormatter.ISO_LOCAL_DATE).toString();
        } catch (DateTimeParseException ignored) {
            // 继续尝试时间戳格式。
        }
        try {
            return OffsetDateTime.parse(text).toLocalDate().toString();
        } catch (DateTimeParseException ignored) {
            // 继续尝试 Instant。
        }
        try {
            return Instant.parse(text).atOffset(ZoneOffset.UTC).toLocalDate().toString();
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    public static List<SearchImage> parseImageItems(JSONArray array, String pageUrl, String sourceDomain) {
        List<SearchImage> images = new ArrayList<>();
        if (array == null) {
            return images;
        }
        for (int i = 0; i < array.size(); i++) {
            Object raw = array.get(i);
            if (raw instanceof String url) {
                images.add(new SearchImage(url, null, pageUrl, null, sourceDomain));
                continue;
            }
            if (raw instanceof JSONObject object) {
                String imageUrl = firstNonBlank(
                        object.getString("imageUrl"),
                        object.getString("image_url"),
                        object.getString("url"));
                if (StringUtils.isBlank(imageUrl)) {
                    continue;
                }
                images.add(new SearchImage(
                        imageUrl,
                        firstNonBlank(object.getString("thumbnailUrl"), object.getString("thumbnail_url")),
                        firstNonBlank(object.getString("pageUrl"), object.getString("page_url"),
                                object.getString("sourceUrl"), object.getString("source_url"), pageUrl),
                        firstNonBlank(object.getString("title"), object.getString("description")),
                        sourceDomain));
            }
        }
        return images;
    }

    /** 按 canonical > normalized > 原始 URL 去重并截断，保持 provider 返回顺序。 */
    public static List<SearchHit> dedupeHits(List<SearchHit> hits) {
        Map<String, SearchHit> map = new LinkedHashMap<>();
        for (SearchHit hit : hits) {
            if (hit == null || StringUtils.isBlank(hit.url())) {
                continue;
            }
            String key = firstNonBlank(
                    hit.canonicalUrl(),
                    hit.normalizedUrl(),
                    hit.url());
            map.putIfAbsent(key, hit);
            if (map.size() >= MAX_RESULTS) {
                break;
            }
        }
        return new ArrayList<>(map.values());
    }

    /** 返回第一个非空白值（已 trim）。 */
    public static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (StringUtils.isNotBlank(value)) {
                return value.trim();
            }
        }
        return null;
    }

    /** 拼接 baseUrl 与 interfaceUrl。 */
    public static String joinUrl(String baseUrl, String interfaceUrl) {
        String base = StringUtils.removeEnd(StringUtils.trimToEmpty(baseUrl), "/");
        String path = StringUtils.defaultIfBlank(interfaceUrl, "/v1/chat/completions").trim();
        if (!path.startsWith("/")) {
            path = "/" + path;
        }
        return base + path;
    }

    /**
     * 发一次带超时的 HTTP 请求。
     *
     * @param httpPort 由调用方注入，便于测试替换
     */
    public static String execute(RemoteHttpPort httpPort,
                                 String method,
                                 String url,
                                 Map<String, String> headers,
                                 String body) throws IOException {
        RemoteHttpRequest request = RemoteHttpRequest.builder()
                .method(method)
                .url(url)
                .headers(headers)
                .body(body)
                .connectTimeoutSeconds(HTTP_TIMEOUT_SECONDS)
                .readTimeoutSeconds(HTTP_TIMEOUT_SECONDS)
                .writeTimeoutSeconds(HTTP_TIMEOUT_SECONDS)
                .callTimeoutSeconds(HTTP_TIMEOUT_SECONDS)
                .build();
        return httpPort.execute(request);
    }

    /** 返回带真实状态码的响应，供 MCP/公共匿名接口解析错误和响应体。 */
    public static org.wwz.ai.domain.agent.adapter.port.RemoteHttpResponse executeDetailed(
            RemoteHttpPort httpPort,
            String method,
            String url,
            Map<String, String> headers,
            String body) throws IOException {
        return httpPort.executeDetailed(RemoteHttpRequest.builder()
                .method(method)
                .url(url)
                .headers(headers)
                .body(body)
                .connectTimeoutSeconds(HTTP_TIMEOUT_SECONDS)
                .readTimeoutSeconds(HTTP_TIMEOUT_SECONDS)
                .writeTimeoutSeconds(HTTP_TIMEOUT_SECONDS)
                .callTimeoutSeconds(HTTP_TIMEOUT_SECONDS)
                .build());
    }

    /** 惰性取 HTTP 端口，避免 provider 构造时就要求依赖齐备。 */
    public static RemoteHttpPort requireHttp(Supplier<RemoteHttpPort> supplier, String providerName) {
        RemoteHttpPort port = supplier.get();
        if (port == null) {
            throw new IllegalStateException(providerName + " 缺少 RemoteHttpPort");
        }
        return port;
    }

    /**
     * 从 OpenAI chat completion 响应里取 assistant 正文。
     * <p>
     * content 有四种形状：字符串、parts 数组（字符串或 {"text":...} 混合）、
     * 缺 message 时回退 choice.text、其它类型走 message 原值。任一环节缺失都返回空串，
     * 由调用方决定是否改用 citations。
     */
    public static String extractAssistantContent(JSONObject root) {
        JSONArray choices = root.getJSONArray("choices");
        if (choices == null || choices.isEmpty()) {
            return "";
        }
        JSONObject first = choices.getJSONObject(0);
        if (first == null) {
            return "";
        }
        JSONObject message = first.getJSONObject("message");
        if (message == null) {
            return first.getString("text");
        }
        Object content = message.get("content");
        if (content instanceof String text) {
            return text;
        }
        if (content instanceof JSONArray parts) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.size(); i++) {
                Object part = parts.get(i);
                if (part instanceof String s) {
                    sb.append(s);
                } else if (part instanceof JSONObject obj) {
                    String t = obj.getString("text");
                    if (StringUtils.isNotBlank(t)) {
                        sb.append(t);
                    }
                }
            }
            return sb.toString();
        }
        return message.getString("content");
    }
}
