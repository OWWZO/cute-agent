package org.wwz.ai.domain.hotspot.content;

import com.alibaba.fastjson.JSONObject;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 资料身份、内容 hash 与修订判断。展示字段变化不升语义修订。
 */
public final class ArticleIdentity {

    private static final Set<String> TRACKING_PARAMS = Set.of(
            "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content",
            "fbclid", "gclid", "spm", "mc_cid", "mc_eid");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private ArticleIdentity() {
    }

    public static String identityKey(String url, String explicitKey, String xTweetId,
                                     String sourceId, String title) {
        if (explicitKey != null && !explicitKey.isBlank()) {
            return explicitKey.trim();
        }
        if (xTweetId != null && !xTweetId.isBlank()) {
            return "x:" + xTweetId.trim();
        }
        String wechat = wechatIdentity(url);
        if (wechat != null) {
            return wechat;
        }
        String normalized = normalizeUrl(url, false);
        if (normalized != null) {
            String key = "url:" + normalized;
            return key.length() <= 255 ? key : "urlh:" + sha256(normalized);
        }
        return "src:" + safe(sourceId) + ":" + sha256(safe(url) + "\u0001" + safe(title)).substring(0, 32);
    }

    public static String normalizeUrl(String rawUrl, boolean keepFragment) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        try {
            URI uri = new URI(rawUrl.trim());
            String scheme = uri.getScheme() == null ? null : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                return null;
            }
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            if (host.isEmpty()) {
                return null;
            }
            int port = uri.getPort();
            if (port == 80 && "http".equals(scheme) || port == 443 && "https".equals(scheme)) {
                port = -1;
            }
            String path = uri.getPath() == null || uri.getPath().isEmpty() ? "/" : uri.getPath();
            path = path.replaceAll("/+$", "");
            if (path.isEmpty()) {
                path = "/";
            }
            String query = normalizeQuery(uri.getRawQuery());
            String fragment = keepFragment && uri.getRawFragment() != null ? "#" + uri.getRawFragment() : "";
            return scheme + "://" + host + (port > 0 ? ":" + port : "") + path
                    + (query.isEmpty() ? "" : "?" + query) + fragment;
        } catch (URISyntaxException e) {
            return null;
        }
    }

    private static String normalizeQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return "";
        }
        List<String[]> params = new ArrayList<>();
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int at = pair.indexOf('=');
            String key = decode(at < 0 ? pair : pair.substring(0, at));
            String value = at < 0 ? "" : decode(pair.substring(at + 1));
            if (TRACKING_PARAMS.contains(key.toLowerCase(Locale.ROOT))) {
                continue;
            }
            params.add(new String[]{key, value});
        }
        params.sort(Comparator.comparing((String[] p) -> p[0]).thenComparing(p -> p[1]));
        StringBuilder out = new StringBuilder();
        for (String[] p : params) {
            if (out.length() > 0) {
                out.append('&');
            }
            out.append(encode(p[0]));
            if (!p[1].isEmpty()) {
                out.append('=').append(encode(p[1]));
            }
        }
        return out.toString();
    }

    private static String wechatIdentity(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        try {
            URI uri = new URI(rawUrl.trim());
            if (uri.getHost() == null || !uri.getHost().toLowerCase(Locale.ROOT).equals("mp.weixin.qq.com")) {
                return null;
            }
            JSONObject query = new JSONObject();
            if (uri.getRawQuery() != null) {
                for (String pair : uri.getRawQuery().split("&")) {
                    int at = pair.indexOf('=');
                    if (at > 0) {
                        query.put(decode(pair.substring(0, at)), decode(pair.substring(at + 1)));
                    }
                }
            }
            String biz = query.getString("__biz");
            if (biz == null || biz.isBlank()) {
                return null;
            }
            String sn = query.getString("sn");
            if (sn != null && !sn.isBlank()) {
                return "wechat:" + biz + ":" + sn;
            }
            String mid = query.getString("mid");
            String idx = query.getString("idx");
            if (mid != null && !mid.isBlank()) {
                return "wechat:" + biz + ":" + mid + ":" + safe(idx);
            }
        } catch (URISyntaxException ignored) {
            return null;
        }
        return null;
    }

    public static String contentHash(String title, String bodyText, String excerpt) {
        String joined = collapse(title) + "\u0001" + collapse(bodyText) + "\u0001" + collapse(excerpt);
        return sha256(joined);
    }

    public static boolean contentChanged(String oldHash, String newHash) {
        return oldHash == null ? newHash != null : !oldHash.equals(newHash);
    }

    public static int nextRevision(int currentRevision, String oldHash, String newHash) {
        return contentChanged(oldHash, newHash) ? Math.max(1, currentRevision) + 1 : Math.max(1, currentRevision);
    }

    public static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(safe(value).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String collapse(String value) {
        return value == null ? "" : WHITESPACE.matcher(value).replaceAll(" ").trim();
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return value;
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }
}
