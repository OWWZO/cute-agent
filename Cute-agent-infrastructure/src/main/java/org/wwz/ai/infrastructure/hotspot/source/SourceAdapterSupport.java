package org.wwz.ai.infrastructure.hotspot.source;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.source.SourceConfigValidator;

import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class SourceAdapterSupport {

    private static final Set<String> LISTING_PARAMS = Set.of(
            "page", "paged", "cat", "category", "categories", "tag", "tags",
            "label", "labels", "author", "authors");

    private SourceAdapterSupport() {
    }

    static JSONObject config(Source source) {
        return SourceConfigValidator.asObject(source.getConfig());
    }

    static HotspotHttpClient.HttpResult fetchListing(Source source, HotspotHttpClient client,
                                                     String url, Map<String, String> headers,
                                                     String cursorKey, boolean force) throws IOException {
        Map<String, String> requestHeaders = new LinkedHashMap<>(headers == null ? Map.of() : headers);
        JSONObject cursor = cursor(source);
        if (!force && cursor != null) {
            JSONObject conditional = cursor.getJSONObject(cursorKey);
            if (conditional != null) {
                String etag = conditional.getString("etag");
                String lastModified = conditional.getString("lastModified");
                if (etag != null && !etag.isBlank()) {
                    requestHeaders.put("If-None-Match", etag);
                }
                if (lastModified != null && !lastModified.isBlank()) {
                    requestHeaders.put("If-Modified-Since", lastModified);
                }
            }
        }
        return client.get(url, requestHeaders, SourceConfigValidator.privateHosts(source.getConfig()));
    }

    static JSONObject cursor(Source source) {
        if (source.getCursor() == null) {
            return new JSONObject();
        }
        return source.getCursor() instanceof JSONObject json ? json
                : JSON.parseObject(JSON.toJSONString(source.getCursor()));
    }

    static JSONObject nextCursor(Source source, String cursorKey, HotspotHttpClient.HttpResult result) {
        JSONObject cursor = cursor(source);
        JSONObject validator = new JSONObject();
        if (result.etag() != null) {
            validator.put("etag", result.etag());
        }
        if (result.lastModified() != null) {
            validator.put("lastModified", result.lastModified());
        }
        cursor.put(cursorKey, validator);
        return cursor;
    }

    static boolean allowedUrl(String url, JSONObject config) {
        String target = stripScheme(url);
        JSONArray deny = config.getJSONArray("denyUrlPrefixes");
        if (deny != null) {
            for (Object prefix : deny) {
                if (prefix instanceof String p && !p.isBlank() && target.startsWith(stripScheme(p))) {
                    return false;
                }
            }
        }
        JSONArray allow = config.getJSONArray("allowUrlPrefixes");
        if (allow == null || allow.isEmpty()) {
            return true;
        }
        for (Object prefix : allow) {
            if (prefix instanceof String p && !p.isBlank() && target.startsWith(stripScheme(p))) {
                return true;
            }
        }
        return false;
    }

    static boolean navigationLink(String url, String listing) {
        try {
            URI target = URI.create(url);
            URI base = URI.create(listing);
            String targetPath = target.getPath() == null ? "/" : target.getPath();
            String basePath = base.getPath() == null ? "/" : base.getPath();
            if (target.getHost() != null && target.getHost().equalsIgnoreCase(base.getHost())
                    && targetPath.replaceAll("/+$", "").equals(basePath.replaceAll("/+$", ""))
                    && queryWithoutListingParams(target.getRawQuery())
                    .equals(queryWithoutListingParams(base.getRawQuery()))) {
                return true;
            }
            String lower = targetPath.toLowerCase();
            return lower.matches(".*/(label|labels|tag|tags|category|categories|author|authors|page)(/.*)?")
                    || lower.matches(".*/(19|20)\\d{2}(/\\d{1,2})?/?");
        } catch (RuntimeException e) {
            return true;
        }
    }

    private static String queryWithoutListingParams(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return "";
        }
        List<String> kept = new ArrayList<>();
        for (String pair : rawQuery.split("&")) {
            String key = pair.contains("=") ? pair.substring(0, pair.indexOf('=')) : pair;
            if (!LISTING_PARAMS.contains(key.toLowerCase())) {
                kept.add(pair);
            }
        }
        return String.join("&", kept);
    }

    static String absoluteUrl(String href, String base) {
        if (href == null || href.isBlank()) {
            return null;
        }
        try {
            URI resolved = URI.create(base).resolve(href.trim());
            String scheme = resolved.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                return null;
            }
            if ("http".equalsIgnoreCase(scheme) && base.startsWith("https://")
                    && resolved.getHost() != null && resolved.getHost().equalsIgnoreCase(URI.create(base).getHost())) {
                resolved = new URI("https", resolved.getUserInfo(), resolved.getHost(), resolved.getPort(),
                        resolved.getPath(), resolved.getQuery(), resolved.getFragment());
            }
            return resolved.toString();
        } catch (Exception e) {
            return null;
        }
    }

    static Instant parseDate(String raw, String utcOffset) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.trim();
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException ignored) {
            // continue
        }
        try {
            return OffsetDateTime.parse(text).toInstant();
        } catch (DateTimeParseException ignored) {
            // continue
        }
        try {
            return ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
        } catch (DateTimeParseException ignored) {
            // continue
        }
        ZoneOffset offset = parseOffset(utcOffset);
        for (DateTimeFormatter formatter : List.of(
                DateTimeFormatter.ISO_LOCAL_DATE_TIME,
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"),
                DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm:ss"),
                DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm"),
                DateTimeFormatter.ofPattern("yyyy-MM-dd"))
        ) {
            try {
                if (formatter == DateTimeFormatter.ISO_LOCAL_DATE_TIME) {
                    return LocalDateTime.parse(text, formatter).toInstant(offset);
                }
                if (text.matches("\\d{4}[-/]\\d{1,2}[-/]\\d{1,2}")) {
                    String normalized = text.replace('/', '-');
                    String[] parts = normalized.split("-");
                    return LocalDate.of(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                            Integer.parseInt(parts[2])).atStartOfDay().toInstant(offset);
                }
                return LocalDateTime.parse(text, formatter).toInstant(offset);
            } catch (RuntimeException ignored) {
                // continue
            }
        }
        try {
            return Instant.ofEpochMilli(Long.parseLong(text));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    static String publicationTime(String raw, Instant parsed) {
        if (parsed == null) {
            return null;
        }
        if (raw != null && raw.trim().matches("\\d{4}[-/]\\d{1,2}[-/]\\d{1,2}")) {
            return parsed.atOffset(ZoneOffset.UTC).toLocalDate().toString();
        }
        return parsed.toString();
    }

    static String text(String html) {
        if (html == null || html.isBlank()) {
            return "";
        }
        Document document = Jsoup.parse(html);
        document.select("script, style").remove();
        return document.text().replaceAll("\\s+", " ").trim();
    }

    static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static ZoneOffset parseOffset(String value) {
        if (value == null || value.isBlank()) {
            return ZoneOffset.UTC;
        }
        try {
            return ZoneOffset.of(value.trim());
        } catch (RuntimeException e) {
            return ZoneOffset.UTC;
        }
    }

    private static String stripScheme(String url) {
        return url.replaceFirst("(?i)^https?://", "");
    }
}
