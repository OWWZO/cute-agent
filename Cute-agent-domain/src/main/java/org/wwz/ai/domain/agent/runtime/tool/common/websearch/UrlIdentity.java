package org.wwz.ai.domain.agent.runtime.tool.common.websearch;

import org.apache.commons.lang3.StringUtils;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 搜索结果 URL 归一化：仅用于去重和来源账本，展示与点击仍用原始 URL。
 */
public final class UrlIdentity {

    private static final Set<String> TRACKING_PARAMS = Set.of(
            "spm", "from", "ref", "share_token", "fbclid", "gclid", "dclid",
            "msclkid", "mc_cid", "mc_eid", "igshid", "si"
    );

    private UrlIdentity() {
    }

    public static String normalize(String raw) {
        String value = StringUtils.trimToNull(raw);
        if (value == null) {
            return null;
        }
        try {
            URI uri = URI.create(value);
            String scheme = StringUtils.trimToNull(uri.getScheme());
            String host = StringUtils.trimToNull(uri.getHost());
            if (scheme == null || host == null) {
                return value;
            }
            scheme = scheme.toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                return value;
            }
            host = host.toLowerCase(Locale.ROOT);
            int port = uri.getPort();
            if (("http".equals(scheme) && port == 80) || ("https".equals(scheme) && port == 443)) {
                port = -1;
            }
            String path = StringUtils.defaultIfBlank(uri.getRawPath(), "/");
            if (path.length() > 1 && path.endsWith("/")) {
                path = path.substring(0, path.length() - 1);
            }
            String query = normalizeQuery(uri.getRawQuery());
            StringBuilder builder = new StringBuilder(scheme).append("://").append(host);
            if (port >= 0) {
                builder.append(':').append(port);
            }
            builder.append(path);
            if (StringUtils.isNotBlank(query)) {
                builder.append('?').append(query);
            }
            return builder.toString();
        } catch (IllegalArgumentException e) {
            return value;
        }
    }

    private static String normalizeQuery(String rawQuery) {
        if (StringUtils.isBlank(rawQuery)) {
            return null;
        }
        List<String> kept = new ArrayList<>();
        for (String param : rawQuery.split("&")) {
            if (StringUtils.isBlank(param)) {
                continue;
            }
            String rawKey = param.contains("=") ? param.substring(0, param.indexOf('=')) : param;
            String key;
            try {
                key = URLDecoder.decode(rawKey, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
            } catch (IllegalArgumentException e) {
                key = rawKey.toLowerCase(Locale.ROOT);
            }
            if (key.startsWith("utm_") || TRACKING_PARAMS.contains(key)) {
                continue;
            }
            kept.add(param);
        }
        if (kept.isEmpty()) {
            return null;
        }
        kept.sort(String::compareTo);
        return String.join("&", kept);
    }
}
