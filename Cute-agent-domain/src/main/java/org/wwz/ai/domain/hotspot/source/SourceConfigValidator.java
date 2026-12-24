package org.wwz.ai.domain.hotspot.source;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.wwz.ai.types.hotspot.enums.SourceKind;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 六类信源只接受适配器真正实现的配置键；未知键直接拒绝，避免静默回退到通用解析。
 */
public final class SourceConfigValidator {

    private static final List<String> PUBLISHER = List.of(
            "publisherRole", "publisherUrlPrefixes", "publisherRequiresDiscovery");
    private static final List<String> COLLECTED = concat(PUBLISHER, List.of(
            "_aihot", "allowUrlPrefixes", "denyUrlPrefixes", "ingestNoiseFilter",
            "itemUrlPrefixRewrite", "sortByPublishedAt", "detail", "fetchPublicContent",
            "publishedAfter", "acceptLanguage"));

    private static final Map<SourceKind, Set<String>> KEYS = Map.of(
            SourceKind.RSS, Set.copyOf(concat(COLLECTED, List.of(
                    "feedUrl", "summaryIsBody", "preserveUrlFragment", "allowCategories",
                    "denyCategories", "publishedAtUtcOffset"))),
            SourceKind.WEB_LIST, Set.copyOf(concat(COLLECTED, List.of(
                    "url", "baseUrl", "parseMode", "adapter", "cacheToleranceSeconds",
                    "linksStartLine", "preserveUrlFragment", "itemSelector", "linkSelector",
                    "titleSelector", "publishedAtSelector", "publishedAtRegex", "publishedAtUtcOffset"))),
            SourceKind.JSON_LIST, Set.copyOf(concat(COLLECTED, List.of(
                    "url", "mode", "method", "headers", "bodyJson", "jsonKey", "windowVar",
                    "itemsPath", "itemsObjectValues", "titlePaths", "summaryPaths", "summaryIsBody",
                    "authorPaths", "publishedAtPath", "publishedAtUnit", "publishedAtUtcOffset",
                    "externalIdPath", "urlTemplate", "urlTemplateFallback",
                    "publishedAtForFallbackUrl", "requireBoolean", "minNumeric"))),
            SourceKind.X_SEARCH, Set.copyOf(concat(PUBLISHER, List.of(
                    "_aihot", "ingestNoiseFilter", "itemUrlPrefixRewrite",
                    "query", "searchType", "xUserId"))),
            SourceKind.MP_ACCOUNT, Set.copyOf(concat(PUBLISHER, List.of(
                    "wxid", "ghid", "nickname"))),
            SourceKind.EXTERNAL, Set.copyOf(PUBLISHER)
    );

    private static final Map<String, Set<String>> NESTED = Map.of(
            "_aihot", Set.of("initialBackfillLimit", "initialBackfillMonths", "privateHosts"),
            "ingestNoiseFilter", Set.of("dropMarkers", "dropMarkersTitleOnly", "keepIfMatches"),
            "itemUrlPrefixRewrite", Set.of("from", "to"),
            "requireBoolean", Set.of("path", "equals"),
            "minNumeric", Set.of("path", "min"),
            "detail", Set.of(
                    "maxFetches", "publishedAtSelector", "publishedAtRegex", "publishedAtUtcOffset",
                    "publishedAtAuthoritative", "upgradeDatePrecision", "titleSelector", "titleRegex",
                    "titleAuthoritative", "summarySelector", "preserve", "bodyUrlSuffix")
    );

    private static final Map<String, Set<String>> VALUES = Map.of(
            "publisherRole", Set.of("organization", "person"),
            "adapter", Set.of("mimo_home"),
            "parseMode", Set.of("html", "markdown", "docusaurus_changelog",
                    "markdown_changelog", "intercom_changelog"));

    private static final Pattern ACCEPT_LANGUAGE = Pattern.compile(
            "^(?:[A-Za-z]{1,8}(?:-[A-Za-z0-9]{1,8})*|\\*)(?:;q=(?:0(?:\\.\\d{1,3})?|1(?:\\.0{1,3})?))?"
                    + "(?: *, *(?:[A-Za-z]{1,8}(?:-[A-Za-z0-9]{1,8})*|\\*)(?:;q=(?:0(?:\\.\\d{1,3})?|1(?:\\.0{1,3})?))?)*$");

    private SourceConfigValidator() {
    }

    public static List<String> unsupportedConfig(SourceKind kind, Object rawConfig) {
        JSONObject config = asObject(rawConfig);
        Set<String> allowed = KEYS.getOrDefault(kind, Set.of());
        List<String> bad = new ArrayList<>();
        for (String key : config.keySet()) {
            Object value = config.get(key);
            if (!allowed.contains(key)) {
                bad.add(key);
                continue;
            }
            if ("publisherRequiresDiscovery".equals(key)) {
                boolean flag = Boolean.TRUE.equals(value);
                JSONArray prefixes = config.getJSONArray("publisherUrlPrefixes");
                if (!(value instanceof Boolean) || flag && (prefixes == null || prefixes.isEmpty())) {
                    bad.add(key);
                }
            } else if ("xUserId".equals(key) && !(value instanceof String && ((String) value).matches("\\d+"))) {
                bad.add(key);
            } else if ("itemsPath".equals(key) && !validItemsPath(value)) {
                bad.add(key);
            } else if ("publishedAfter".equals(key) && !utcInstant(value)) {
                bad.add(key);
            } else if ("publishedAtForFallbackUrl".equals(key)) {
                boolean flag = Boolean.TRUE.equals(value);
                if (!(value instanceof Boolean) || flag && (
                        blank(config.getString("urlTemplate"))
                                || blank(config.getString("urlTemplateFallback"))
                                || blank(config.getString("publishedAtPath")))) {
                    bad.add(key);
                }
            } else if ("acceptLanguage".equals(key) && !(value instanceof String
                    && ACCEPT_LANGUAGE.matcher((String) value).matches())) {
                bad.add(key);
            } else if ("publisherUrlPrefixes".equals(key) && !(value instanceof JSONArray
                    && ((JSONArray) value).stream().allMatch(v -> v instanceof String && !((String) v).isBlank()))) {
                bad.add(key);
            } else if (VALUES.containsKey(key) && !VALUES.get(key).contains(String.valueOf(value))) {
                bad.add(key + "=" + value);
            } else if (NESTED.containsKey(key) && value != null) {
                if (!(value instanceof JSONObject)) {
                    bad.add(key);
                } else {
                    JSONObject nested = (JSONObject) value;
                    for (String sub : nested.keySet()) {
                        if (!NESTED.get(key).contains(sub)) {
                            bad.add(key + "." + sub);
                        }
                    }
                    if ("_aihot".equals(key) && nested.containsKey("privateHosts")) {
                        Object hosts = nested.get("privateHosts");
                        if (!(hosts instanceof JSONArray array)
                                || array.stream().anyMatch(v -> !(v instanceof String text) || text.isBlank())) {
                            bad.add("_aihot.privateHosts");
                        }
                    }
                }
            }
        }
        return bad;
    }

    public static void assertSupportedConfig(SourceKind kind, Object rawConfig) {
        JSONObject config = asObject(rawConfig);
        List<String> bad = new ArrayList<>(unsupportedConfig(kind, rawConfig));
        if (kind == SourceKind.RSS && blank(config.getString("feedUrl"))) {
            bad.add("feedUrl(required)");
        }
        if ((kind == SourceKind.WEB_LIST || kind == SourceKind.JSON_LIST) && blank(config.getString("url"))) {
            bad.add("url(required)");
        }
        if (kind == SourceKind.X_SEARCH && blank(config.getString("query"))
                && blank(config.getString("xUserId"))) {
            bad.add("query|xUserId(required)");
        }
        if (kind == SourceKind.MP_ACCOUNT
                && blank(config.getString("wxid"))
                && blank(config.getString("ghid"))
                && blank(config.getString("nickname"))) {
            bad.add("wxid|ghid|nickname(required)");
        }
        if (!bad.isEmpty()) {
            throw new IllegalArgumentException("不支持的配置项：" + String.join("、", new LinkedHashSet<>(bad)));
        }
    }

    public static boolean isReplaceable(SourceKind kind) {
        return kind == SourceKind.RSS || kind == SourceKind.WEB_LIST || kind == SourceKind.JSON_LIST;
    }

    public static boolean canReplace(SourceKind from, SourceKind to) {
        return from == to || isReplaceable(from) && isReplaceable(to);
    }

    public static void assertReplaceable(SourceKind from, SourceKind to) {
        if (!canReplace(from, to)) {
            throw new IllegalArgumentException("信源类型不可替换：" + from.value() + " -> " + to.value());
        }
    }

    public static JSONObject asObject(Object rawConfig) {
        if (rawConfig == null) {
            return new JSONObject();
        }
        if (rawConfig instanceof JSONObject json) {
            return json;
        }
        Object parsed = JSON.toJSON(rawConfig);
        return parsed instanceof JSONObject json ? json : new JSONObject();
    }

    public static Set<String> privateHosts(Object rawConfig) {
        JSONObject config = asObject(rawConfig);
        JSONObject aiHot = config.getJSONObject("_aihot");
        if (aiHot == null) {
            return Set.of();
        }
        JSONArray hosts = aiHot.getJSONArray("privateHosts");
        if (hosts == null || hosts.isEmpty()) {
            return Set.of();
        }
        return hosts.stream()
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private static boolean validItemsPath(Object value) {
        if (value instanceof String text) {
            return !text.isBlank();
        }
        if (value instanceof JSONArray array || value instanceof List<?>) {
            List<?> list = value instanceof JSONArray array ? array : (List<?>) value;
            return !list.isEmpty() && list.stream().allMatch(v -> v instanceof String s && !s.isBlank());
        }
        return false;
    }

    private static boolean utcInstant(Object value) {
        if (!(value instanceof String text)
                || !text.matches("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{3})?Z$")) {
            return false;
        }
        try {
            Instant.parse(text);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static List<String> concat(List<String> left, List<String> right) {
        List<String> out = new ArrayList<>(left);
        out.addAll(right);
        return List.copyOf(out);
    }
}
