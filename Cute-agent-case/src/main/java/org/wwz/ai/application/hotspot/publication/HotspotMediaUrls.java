package org.wwz.ai.application.hotspot.publication;

import com.alibaba.fastjson.JSONObject;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 公开媒体地址：为图片代理生成与 AIHOT 一致的签名 URL，并把正文里的图片/海报/视频改写到代理。
 */
public final class HotspotMediaUrls {

    private static final long WINDOW_SECONDS = 30L * 24 * 3600;
    private static final long LIFETIME_SECONDS = 30L * 24 * 3600;
    private static final Map<String, Integer> IMAGE_WIDTHS = Map.of(
            "avatar-48", 48,
            "avatar", 96,
            "card", 336,
            "thumb", 720,
            "reading", 1200,
            "full", 1600,
            "image-1200", 1200);
    private static final Map<String, List<String>> RESPONSIVE_MODES = Map.of(
            "avatar", List.of("avatar-48", "avatar"),
            "card", List.of("card", "thumb"),
            "hero", List.of("thumb", "reading", "full"));
    private static final Set<String> TRACKING_HOSTS = Set.of(
            "ids4.ad.gt", "ids.ad.gt", "secure.adnxs.com", "sync.1rx.io",
            "ssum-sec.casalemedia.com", "sync.smartadserver.com",
            "token.rubiconproject.com", "image2.pubmatic.com",
            "sync.go.sonobi.com", "onetag-sys.com");
    private static final Pattern IMG_SRC = Pattern.compile(
            "(?is)(<img\\b[^>]*?)\\bsrc\\s*=\\s*([\"'])(.*?)\\2");
    private static final Pattern IMG_TAG = Pattern.compile("(?is)<img\\b[^>]*>");
    private static final Pattern SRC_ATTR = Pattern.compile(
            "(?is)\\bsrc\\s*=\\s*([\"'])(.*?)\\1");
    private static final Pattern VIDEO_POSTER = Pattern.compile(
            "(?is)(<video\\b[^>]*?)\\bposter\\s*=\\s*([\"'])(.*?)\\2");
    private static final Pattern VIDEO_SRC = Pattern.compile(
            "(?is)(<(?:video|source)\\b[^>]*?)\\bsrc\\s*=\\s*([\"'])(.*?)\\2");
    private static final Pattern PICTURE = Pattern.compile(
            "(?is)<(?:img|picture|video)\\b");

    private HotspotMediaUrls() {
    }

    public static String proxied(String url, String mode, HotspotProperties properties,
                                 Instant now) {
        if (url == null || url.isBlank()) {
            return null;
        }
        if (url.regionMatches(true, 0, "data:", 0, 5)) {
            return url.matches("(?i)^data:image/[a-z0-9.+-]+[;,]") ? url : null;
        }
        if (!url.matches("(?i)^https?://.+")) {
            return null;
        }
        if (isNonArticleImage(url)) {
            return null;
        }
        String secret = properties == null || properties.getMedia() == null
                ? null : properties.getMedia().getSignSecret();
        if (secret == null || secret.isBlank()) {
            return url;
        }
        long at = now == null ? Instant.now().getEpochSecond() : now.getEpochSecond();
        long exp = ((at + LIFETIME_SECONDS + WINDOW_SECONDS - 1) / WINDOW_SECONDS)
                * WINDOW_SECONDS;
        String sig = sign(secret, url, mode, Long.toString(exp)).substring(0, 16);
        String encoded = java.net.URLEncoder.encode(url, StandardCharsets.UTF_8)
                .replace("+", "%20");
        return "/api/hotspot/img-proxy?u=" + encoded + "&mode=" + mode
                + "&exp=" + exp + "&sig=" + sig;
    }

    public static String srcSet(String url, String kind, HotspotProperties properties,
                                Instant now) {
        List<String> modes = RESPONSIVE_MODES.get(kind);
        if (modes == null || url == null || url.isBlank()
                || !url.matches("(?i)^https?://.+") || isNonArticleImage(url)) {
            return null;
        }
        List<String> candidates = new ArrayList<>();
        for (String mode : modes) {
            String candidate = proxied(url, mode, properties, now);
            if (candidate != null) {
                candidates.add(candidate + " " + IMAGE_WIDTHS.get(mode) + "w");
            }
        }
        return candidates.isEmpty() ? null : String.join(", ", candidates);
    }

    public static String withCover(String html, Object cover, boolean hasPicture) {
        JSONObject payload = HotspotJson.object(cover);
        if (html == null || payload == null || hasPicture) {
            return html;
        }
        String url = payload.getString("url");
        if (url == null || url.isBlank()) {
            return html;
        }
        Integer width = payload.getInteger("width");
        Integer height = payload.getInteger("height");
        String size = (width != null && width > 0 ? " width=\"" + width + "\"" : "")
                + (height != null && height > 0 ? " height=\"" + height + "\"" : "");
        return "<figure><img src=\"" + escapeAttribute(url)
                + "\" alt=\"" + escapeAttribute(payload.getString("alt") == null
                ? "" : payload.getString("alt")) + "\"" + size + "></figure>" + html;
    }

    public static Object filterCover(Object cover, Object strippedImages) {
        JSONObject payload = HotspotJson.object(cover);
        if (payload == null) {
            return null;
        }
        String url = payload.getString("url");
        if (url == null || url.isBlank()) {
            return null;
        }
        String key = HotspotPublicViews.stripKey(url);
        for (String raw : HotspotJson.stringList(strippedImages)) {
            if (key.equals(HotspotPublicViews.stripKey(raw))) {
                return null;
            }
        }
        return payload;
    }

    public static Image usableImage(PublicItem item) {
        if (item == null) {
            return null;
        }
        Set<String> stripped = new HashSet<>();
        if (item.getStrippedImages() instanceof List<?> list) {
            for (Object raw : list) {
                if (raw != null) {
                    stripped.add(String.valueOf(raw).trim());
                }
            }
        }
        Object media = item.getMedia();
        if (!(media instanceof List<?> list)) {
            return null;
        }
        for (Object raw : list) {
            if (!(raw instanceof JSONObject image)
                    || !"image".equals(image.getString("kind"))) {
                continue;
            }
            Double width = image.getDouble("width");
            String url = image.getString("url");
            if ((width != null && width < 480) || url == null
                    || !url.matches("(?i)^https?://.+")
                    || stripped.contains(url.trim())) {
                continue;
            }
            Double height = image.getDouble("height");
            return new Image(url,
                    width == null ? null : width.intValue(),
                    height == null ? null : height.intValue());
        }
        return null;
    }

    public static String proxyBodyImages(String html, HotspotProperties properties, Instant now) {
        if (html == null || html.isBlank() || !html.matches("(?is).*<(?:img|video|source)\\b.*")) {
            return html;
        }
        String result = replaceVideoPoster(html, properties, now);
        result = replaceVideoSrc(result, properties, now);
        result = replaceImgSrc(result, properties, now);
        return result;
    }

    private static String replaceImgSrc(String html, HotspotProperties properties, Instant now) {
        Matcher matcher = IMG_SRC.matcher(html);
        StringBuffer out = new StringBuffer();
        while (matcher.find()) {
            String proxied = proxied(matcher.group(3), "reading", properties, now);
            if (proxied == null) {
                matcher.appendReplacement(out, Matcher.quoteReplacement(matcher.group(1)));
            } else {
                matcher.appendReplacement(out, Matcher.quoteReplacement(
                        matcher.group(1) + "src=\"" + proxied + "\""));
            }
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static String replaceVideoPoster(String html, HotspotProperties properties,
                                             Instant now) {
        Matcher matcher = VIDEO_POSTER.matcher(html);
        StringBuffer out = new StringBuffer();
        while (matcher.find()) {
            String proxied = proxied(matcher.group(3), "thumb", properties, now);
            String replacement = proxied == null ? matcher.group(1)
                    : matcher.group(1) + "poster=\"" + proxied + "\"";
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static String replaceVideoSrc(String html, HotspotProperties properties, Instant now) {
        Matcher matcher = VIDEO_SRC.matcher(html);
        StringBuffer out = new StringBuffer();
        while (matcher.find()) {
            String url = matcher.group(3);
            String replacement = isXVideoUrl(url)
                    ? matcher.group(1) + "src=\""
                    + proxied(url, "x-video", properties, now) + "\""
                    : matcher.group();
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    public static boolean hasPicture(String html) {
        return html != null && PICTURE.matcher(html).find();
    }

    public static List<String> extractRawMediaUrls(String html) {
        if (html == null || html.isBlank() || !html.matches("(?is).*<(?:img|video|source)\\b.*")) {
            return List.of();
        }
        Set<String> found = new LinkedHashSet<>();
        Matcher images = IMG_TAG.matcher(html);
        while (images.find()) {
            String tag = images.group();
            if (isTrackingPixel(tag)) {
                continue;
            }
            Matcher src = SRC_ATTR.matcher(tag);
            if (src.find()) {
                addRawUrl(found, src.group(2));
            }
        }
        Matcher posters = VIDEO_POSTER.matcher(html);
        while (posters.find()) {
            addRawUrl(found, posters.group(3));
        }
        Matcher videos = VIDEO_SRC.matcher(html);
        while (videos.find()) {
            String url = videos.group(3);
            if (isXVideoUrl(url)) {
                found.add(url);
            }
        }
        return new ArrayList<>(found);
    }

    public static List<String> articleRawMediaUrls(Article article, Collection<String> translations,
                                                   boolean includeCover) {
        if (article == null) {
            return List.of();
        }
        Set<String> found = new LinkedHashSet<>();
        addHtmlUrls(found, article.getBodyHtml());
        JSONObject xArticle = HotspotJson.object(article.getXArticle());
        if (xArticle != null) {
            addHtmlUrls(found, xArticle.getString("html"));
        }
        if (translations != null) {
            for (String html : translations) {
                addHtmlUrls(found, html);
            }
        }
        if (includeCover) {
            JSONObject cover = HotspotJson.object(article.getCover());
            if (cover != null) {
                addRawUrl(found, cover.getString("url"));
            }
        }
        addMediaItems(found, article.getMedia());
        JSONObject xPost = HotspotJson.object(article.getXPost());
        if (xPost != null) {
            addMediaItems(found, xPost.get("media"));
        }
        return new ArrayList<>(found);
    }

    public static List<String> postRawMediaUrls(Article article) {
        if (article == null) {
            return List.of();
        }
        Set<String> found = new LinkedHashSet<>();
        JSONObject xPost = HotspotJson.object(article.getXPost());
        if (xPost != null) {
            addMediaItems(found, xPost.get("media"));
        }
        return new ArrayList<>(found);
    }

    public static List<String> filterStripped(List<String> urls, Object strippedImages) {
        Set<String> stripped = new HashSet<>();
        for (String raw : HotspotJson.stringList(strippedImages)) {
            String key = HotspotPublicViews.stripKey(raw);
            if (!key.isBlank()) {
                stripped.add(key);
            }
        }
        if (stripped.isEmpty()) {
            return urls == null ? List.of() : urls;
        }
        List<String> kept = new ArrayList<>();
        for (String url : urls) {
            if (url != null && !stripped.contains(HotspotPublicViews.stripKey(url))) {
                kept.add(url);
            }
        }
        return kept;
    }

    private static void addHtmlUrls(Set<String> found, String html) {
        found.addAll(extractRawMediaUrls(html));
    }

    private static void addMediaItems(Set<String> found, Object raw) {
        if (!(raw instanceof List<?> items)) {
            return;
        }
        for (Object item : items) {
            JSONObject media = HotspotJson.object(item);
            if (media == null) {
                continue;
            }
            addRawUrl(found, media.getString("url"));
            addRawUrl(found, media.getString("poster"));
        }
    }

    private static void addRawUrl(Set<String> found, String url) {
        if (url != null && url.matches("(?i)^https?://.+") && !isNonArticleImage(url)) {
            found.add(url);
        }
    }

    private static boolean isTrackingPixel(String tag) {
        Integer width = attributeInt(tag, "width");
        Integer height = attributeInt(tag, "height");
        return width != null && height != null && width <= 1 && height <= 1;
    }

    private static Integer attributeInt(String tag, String name) {
        Matcher matcher = Pattern.compile(
                "(?i)\\b" + name + "\\s*=\\s*[\"']?\\s*(\\d+)").matcher(tag);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : null;
    }

    public static boolean isXVideoUrl(String url) {
        try {
            URI uri = URI.create(url);
            return "https".equalsIgnoreCase(uri.getScheme())
                    && "video.twimg.com".equalsIgnoreCase(uri.getHost())
                    && uri.getUserInfo() == null && uri.getFragment() == null
                    && uri.getPath() != null
                    && uri.getPath().matches("(?i)^/(?:amplify_video|ext_tw_video|tweet_video)/.+\\.mp4$");
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean isNonArticleImage(String url) {
        try {
            URI uri = URI.create(url);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase();
            if (TRACKING_HOSTS.contains(host)) {
                return true;
            }
            return isVideoPage(uri, host);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean isVideoPage(URI uri, String host) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return false;
        }
        String path = uri.getPath() == null ? "" : uri.getPath();
        if (host.matches("^(?:www\\.|m\\.)?youtube\\.com$")) {
            return ("/watch".equals(path) || "/watch/".equals(path))
                    && uri.getQuery() != null && uri.getQuery().contains("v=")
                    || path.matches("^/(?:shorts|embed|v)/[^/]+/?$");
        }
        if ("youtu.be".equals(host)) {
            return path.matches("^/[^/]+/?$");
        }
        if ("vimeo.com".equals(host) || "www.vimeo.com".equals(host)) {
            return path.matches("^/\\d+(?:/[a-zA-Z0-9]+)?/?$");
        }
        return "player.vimeo.com".equals(host) && path.matches("^/video/\\d+/?$");
    }

    private static String sign(String secret, String url, String mode, String exp) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(
                    (url + "|" + mode + "|" + exp).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String escapeAttribute(String value) {
        return value.replace("&", "&amp;").replace("\"", "&quot;")
                .replace("<", "&lt;").replace(">", "&gt;");
    }

    public record Image(String url, Integer width, Integer height) {
    }
}
