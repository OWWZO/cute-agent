package org.wwz.ai.infrastructure.hotspot.source;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.source.HotspotSourceAdapter;
import org.wwz.ai.domain.hotspot.source.SourceCandidate;
import org.wwz.ai.domain.hotspot.source.SourceFetchResult;
import org.wwz.ai.types.hotspot.enums.BodyStatus;
import org.wwz.ai.types.hotspot.enums.SourceKind;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class JsonListSourceAdapter implements HotspotSourceAdapter {

    private final HotspotHttpClient httpClient;

    public JsonListSourceAdapter(HotspotHttpClient httpClient) {
        this.httpClient = httpClient;
    }

    @Override
    public SourceKind kind() {
        return SourceKind.JSON_LIST;
    }

    @Override
    public SourceFetchResult fetch(Source source, boolean force) {
        JSONObject config = SourceAdapterSupport.config(source);
        String url = config.getString("url");
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("url missing");
        }
        String method = config.getString("method");
        method = method == null || method.isBlank() ? "GET" : method.toUpperCase();
        try {
            Map<String, String> headers = new java.util.LinkedHashMap<>();
            headers.put("Accept", "application/json, text/html;q=0.9");
            if (config.getJSONObject("headers") != null) {
                config.getJSONObject("headers").forEach((key, value) ->
                        headers.put(key, String.valueOf(value)));
            }
            HotspotHttpClient.HttpResult result;
            if ("GET".equals(method) && config.get("bodyJson") == null) {
                result = SourceAdapterSupport.fetchListing(source, httpClient, url, headers, "listing", force);
            } else {
                if ("POST".equals(method)) {
                    headers.put("Content-Type", "application/json");
                }
                JSONObject body = config.getJSONObject("bodyJson");
                result = "POST".equals(method)
                        ? httpClient.postJson(url, body == null ? "{}" : body.toJSONString(), headers,
                        org.wwz.ai.domain.hotspot.source.SourceConfigValidator.privateHosts(source.getConfig()))
                        : httpClient.get(url, headers,
                        org.wwz.ai.domain.hotspot.source.SourceConfigValidator.privateHosts(source.getConfig()));
            }
            if (result.status() == 304 || result.notModified()) {
                return SourceFetchResult.builder()
                        .candidates(List.of())
                        .cursor(SourceAdapterSupport.nextCursor(source, "listing", result))
                        .notModified(true).build();
            }
            if (result.status() != 200) {
                throw new IOException("JSON_LIST HTTP " + result.status());
            }
            Object root = parsePayload(result.text(), config);
            List<Object> items = items(root, config);
            List<SourceCandidate> out = new ArrayList<>();
            for (Object item : items) {
                if (isFiltered(item, config)) {
                    continue;
                }
                String target = renderTemplate(config.getString("urlTemplate"), item);
                if ((target == null || target.isBlank()) && config.get("urlTemplateFallback") != null) {
                    target = renderTemplate(config.getString("urlTemplateFallback"), item);
                }
                if (target == null || target.isBlank()) {
                    target = firstString(item, List.of("url", "link", "href", "permalink"));
                }
                target = SourceAdapterSupport.absoluteUrl(target, result.finalUrl());
                if (target == null || !SourceAdapterSupport.allowedUrl(target, config)) {
                    continue;
                }
                String title = firstString(item, stringList(config.get("titlePaths"), List.of("title", "name", "headline")));
                if (title == null || title.isBlank()) {
                    continue;
                }
                String summary = firstString(item, stringList(config.get("summaryPaths"),
                        List.of("summary", "description", "content", "text", "excerpt")));
                String author = firstString(item, stringList(config.get("authorPaths"),
                        List.of("author", "user.name", "creator")));
                String externalId = config.getString("externalIdPath") == null ? null
                        : stringValue(getPath(item, config.getString("externalIdPath")));
                String publishedRaw = config.getString("publishedAtPath") == null ? null
                        : stringValue(getPath(item, config.getString("publishedAtPath")));
                String unit = config.getString("publishedAtUnit");
                Instant published = toDate(publishedRaw, unit, config.getString("publishedAtUtcOffset"));
                String publicationTime = publishedRaw == null ? null
                        : SourceAdapterSupport.publicationTime(publishedRaw, published);
                boolean summaryIsBody = config.getBooleanValue("summaryIsBody");
                String bodyText = summary;
                boolean bodyWhole = bodyText != null && !bodyText.isBlank()
                        && (bodyText.length() > 280 || summaryIsBody);
                out.add(SourceCandidate.builder()
                        .url(target)
                        .title(title.trim())
                        .identityKey(externalId == null || externalId.isBlank() ? null
                                : "ext:" + source.getId() + ":" + externalId)
                        .author(author)
                        .publishedAt(published)
                        .publicationTime(publicationTime)
                        .excerpt(summary == null ? null : SourceAdapterSupport.truncate(summary, 2000))
                        .bodyText(bodyWhole ? bodyText : null)
                        .bodyStatus(bodyWhole ? BodyStatus.OK : BodyStatus.PENDING)
                        .raw(item)
                        .build());
            }
            return SourceFetchResult.builder()
                    .candidates(out)
                    .cursor(SourceAdapterSupport.nextCursor(source, "listing", result))
                    .etag(result.etag())
                    .lastModified(result.lastModified())
                    .build();
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("JSON 列表抓取失败: " + e.getMessage(), e);
        }
    }

    private static Object parsePayload(String text, JSONObject config) {
        String mode = config.getString("mode");
        if ("html_window_var".equals(mode)) {
            String name = Pattern.quote(config.getString("windowVar"));
            Matcher matcher = Pattern.compile("(?:window\\.)?" + name + "\\s*=\\s*").matcher(text);
            if (!matcher.find()) {
                throw new IllegalArgumentException("window." + config.getString("windowVar") + " not found");
            }
            return JSON.parse(text.substring(matcher.end()));
        }
        if ("html_json_key".equals(mode)) {
            String key = config.getString("jsonKey");
            return JSON.parseObject("{\"" + key + "\":" + extractJsonValue(text, key) + "}");
        }
        return JSON.parse(text);
    }

    private static String extractJsonValue(String html, String key) {
        Pattern pattern = Pattern.compile("(?:id=[\"']" + Pattern.quote(key) + "[\"'][^>]*>|[\"']"
                + Pattern.quote(key) + "[\"']\\s*:\\s*)([\\[{].*?[\\]}])", Pattern.DOTALL);
        Matcher matcher = pattern.matcher(html);
        if (matcher.find()) {
            return matcher.group(1);
        }
        throw new IllegalArgumentException("embedded key not found: " + key);
    }

    private static List<Object> items(Object root, JSONObject config) {
        Object paths = config.get("itemsPath");
        List<String> list = new ArrayList<>();
        if (paths instanceof JSONArray array) {
            list.addAll(array.toJavaList(String.class));
        } else if (paths instanceof String text && !text.isBlank()) {
            list.add(text);
        } else {
            list.add(config.getString("jsonKey"));
        }
        List<Object> out = new ArrayList<>();
        for (String path : list) {
            Object found = path == null || path.isBlank() ? root : getPath(root, path);
            if (config.getBooleanValue("itemsObjectValues") && found instanceof JSONObject object) {
                out.addAll(object.values());
            } else if (found instanceof JSONArray array) {
                out.addAll(array);
            } else if (found instanceof List<?> values) {
                out.addAll(values);
            } else {
                throw new IllegalArgumentException("items path did not resolve to an array: " + path);
            }
        }
        return out;
    }

    private static boolean isFiltered(Object item, JSONObject config) {
        JSONObject require = config.getJSONObject("requireBoolean");
        if (require != null) {
            Object value = getPath(item, require.getString("path"));
            if (!String.valueOf(require.get("equals")).equalsIgnoreCase(String.valueOf(value))) {
                return true;
            }
        }
        JSONObject min = config.getJSONObject("minNumeric");
        if (min != null) {
            Object value = getPath(item, min.getString("path"));
            try {
                if (value == null || Double.parseDouble(String.valueOf(value)) < min.getDoubleValue("min")) {
                    return true;
                }
            } catch (NumberFormatException e) {
                return true;
            }
        }
        return false;
    }

    private static Object getPath(Object root, String path) {
        if (path == null || path.isBlank()) {
            return root;
        }
        Object current = root;
        for (String segment : path.split("\\.")) {
            if (current == null) {
                return null;
            }
            if (current instanceof List<?> list && segment.matches("\\d+")) {
                int index = Integer.parseInt(segment);
                current = index < list.size() ? list.get(index) : null;
            } else if (current instanceof Map<?, ?> map) {
                current = map.get(segment);
            } else {
                return null;
            }
        }
        return current;
    }

    private static String renderTemplate(String template, Object item) {
        if (template == null || template.isBlank()) {
            return null;
        }
        Matcher matcher = Pattern.compile("\\{(raw:)?([^}]+)}").matcher(template);
        StringBuilder out = new StringBuilder();
        boolean missing = false;
        while (matcher.find()) {
            Object value = getPath(item, matcher.group(2));
            if (value == null || String.valueOf(value).isBlank()) {
                missing = true;
                break;
            }
            String text = String.valueOf(value);
            if (matcher.group(1) == null) {
                text = URLEncoder.encode(text, StandardCharsets.UTF_8).replace("%2F", "/");
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(text));
        }
        if (missing) {
            return null;
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static List<String> stringList(Object value, List<String> fallback) {
        if (value instanceof JSONArray array) {
            return array.toJavaList(String.class);
        }
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        if (value instanceof String text && !text.isBlank()) {
            return List.of(text);
        }
        return fallback;
    }

    private static String firstString(Object item, List<String> paths) {
        for (String path : paths) {
            String value = stringValue(getPath(item, path));
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    private static String stringValue(Object value) {
        if (value == null) {
            return null;
        }
        return value instanceof String || value instanceof Number ? String.valueOf(value) : null;
    }

    private static Instant toDate(String raw, String unit, String offset) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            if ("epoch_ms".equals(unit)) {
                return Instant.ofEpochMilli(Long.parseLong(raw));
            }
            if ("epoch_s".equals(unit)) {
                return Instant.ofEpochSecond(Long.parseLong(raw));
            }
            if ("yyyymmdd".equals(unit) && raw.matches("\\d{8}")) {
                return SourceAdapterSupport.parseDate(raw.substring(0, 4) + "-"
                        + raw.substring(4, 6) + "-" + raw.substring(6, 8), offset);
            }
        } catch (NumberFormatException ignored) {
            return null;
        }
        return SourceAdapterSupport.parseDate(raw, offset);
    }
}
