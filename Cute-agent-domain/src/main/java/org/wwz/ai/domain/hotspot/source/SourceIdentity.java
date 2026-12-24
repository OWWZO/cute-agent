package org.wwz.ai.domain.hotspot.source;

import com.alibaba.fastjson.JSONObject;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.types.hotspot.enums.SourceKind;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 不依赖数据库的信源重复身份：同一类型且同一抓取入口视为同一条信源。
 */
public final class SourceIdentity {

    private SourceIdentity() {
    }

    public static String duplicateKey(Source source) {
        JSONObject config = SourceConfigValidator.asObject(source.getConfig());
        String endpoint = switch (source.getKind()) {
            case RSS -> config.getString("feedUrl");
            case WEB_LIST, JSON_LIST -> config.getString("url");
            case X_SEARCH -> firstNonBlank(
                    endpointForSearch(config.getString("query"), config.getString("searchType")),
                    config.getString("xUserId"));
            case MP_ACCOUNT -> firstNonBlank(
                    config.getString("wxid"), config.getString("ghid"), config.getString("nickname"));
            case EXTERNAL -> firstNonBlank(source.getId(), source.getName());
        };
        return source.getKind().value() + ":" + normalizeEndpoint(endpoint);
    }

    public static boolean isDuplicate(Source left, Source right) {
        return left != null && right != null && duplicateKey(left).equals(duplicateKey(right));
    }

    public static String primaryEndpoint(Source source) {
        return duplicateKey(source).substring(duplicateKey(source).indexOf(':') + 1);
    }

    public static boolean isRegularKind(SourceKind kind) {
        return kind == SourceKind.RSS || kind == SourceKind.WEB_LIST || kind == SourceKind.JSON_LIST;
    }

    private static String endpointForSearch(String query, String searchType) {
        if (query == null || query.isBlank()) {
            return null;
        }
        return (searchType == null || searchType.isBlank() ? "latest" : searchType.trim().toLowerCase(Locale.ROOT))
                + "|" + query.trim().toLowerCase(Locale.ROOT);
    }

    private static String normalizeEndpoint(String endpoint) {
        if (endpoint == null || endpoint.isBlank()) {
            return "";
        }
        String value = endpoint.trim();
        if (value.startsWith("http://") || value.startsWith("https://")) {
            try {
                URI uri = new URI(value);
                String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
                String path = uri.getPath() == null || uri.getPath().isBlank()
                        ? "/" : uri.getPath().replaceAll("/+$", "");
                String query = uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery();
                return (uri.getScheme() + "://" + host + path + query).toLowerCase(Locale.ROOT);
            } catch (URISyntaxException ignored) {
                return value.toLowerCase(Locale.ROOT);
            }
        }
        return value.replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }
}
