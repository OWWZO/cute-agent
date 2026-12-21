package org.wwz.ai.domain.agent.conversation.favicon;

import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.security.OutboundUrlGuard;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 站点图标解析：不假设图标一定在 /favicon.ico。
 *
 * <p>先尝试根路径 /favicon.ico；失败时抓取首页 HTML，解析 {@code <link rel="icon">} /
 * {@code apple-touch-icon} 声明的真实路径，再回退到常见路径。所有响应都校验真实图片魔数，
 * 拒绝 SPA 把 HTML 回退页当作 200 返回的情况；同时校验图片体积，避免把大文件读进内存。</p>
 */
@Component
public class FaviconResolver {

    private static final Pattern DOMAIN_PATTERN = Pattern.compile(
            "^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$");
    private static final Pattern LINK_TAG = Pattern.compile("<link\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTRIBUTE = Pattern.compile(
            "([a-zA-Z_:][-a-zA-Z0-9_:.]*)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'<>`]+))");

    private static final int MAX_REDIRECTS = 3;
    private static final int MAX_HTML_BYTES = 512 * 1024;
    private static final int MAX_ICON_BYTES = 512 * 1024;
    private static final int MAX_DISCOVERED_ICONS = 4;
    private static final List<String> FALLBACK_PATHS = List.of(
            "/favicon.ico", "/favicon.svg", "/favicon-32.png", "/apple-touch-icon.png");

    private final FaviconFetchPort fetchPort;

    public FaviconResolver(FaviconFetchPort fetchPort) {
        this.fetchPort = fetchPort;
    }

    public Optional<FaviconResource> resolve(String rawDomain) {
        String domain = normalizeDomain(rawDomain);
        if (domain == null) {
            return Optional.empty();
        }
        for (String origin : origins(domain)) {
            Optional<FaviconResource> found = resolveOrigin(origin);
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }

    private Optional<FaviconResource> resolveOrigin(String origin) {
        Optional<FaviconResource> direct = tryIcon(origin + "/favicon.ico");
        if (direct.isPresent()) {
            return direct;
        }

        PageDiscovery discovery = discoverFromHomepage(origin);
        for (String candidate : discovery.icons()) {
            Optional<FaviconResource> icon = tryIcon(candidate);
            if (icon.isPresent()) {
                return icon;
            }
        }

        Set<String> fallbackOrigins = new LinkedHashSet<>();
        fallbackOrigins.add(origin);
        if (discovery.finalOrigin() != null) {
            fallbackOrigins.add(discovery.finalOrigin());
        }
        for (String fallbackOrigin : fallbackOrigins) {
            for (String path : FALLBACK_PATHS) {
                if ("/favicon.ico".equals(path)) {
                    continue;
                }
                Optional<FaviconResource> icon = tryIcon(fallbackOrigin + path);
                if (icon.isPresent()) {
                    return icon;
                }
            }
        }
        return Optional.empty();
    }

    private PageDiscovery discoverFromHomepage(String origin) {
        FaviconFetchPort.Result page = fetchSafely(origin + "/", MAX_HTML_BYTES);
        if (page == null || page.status() != 200 || page.body() == null || page.body().length == 0) {
            return PageDiscovery.empty();
        }
        String html = new String(page.body(), StandardCharsets.UTF_8);
        String baseUrl = StringUtils.defaultIfBlank(page.finalUrl(), origin + "/");
        List<String> discovered = discoverIconUrls(html, baseUrl);
        List<String> limited = discovered.size() > MAX_DISCOVERED_ICONS
                ? discovered.subList(0, MAX_DISCOVERED_ICONS)
                : discovered;
        return new PageDiscovery(List.copyOf(limited), originOf(baseUrl));
    }

    private Optional<FaviconResource> tryIcon(String url) {
        FaviconFetchPort.Result result = fetchSafely(url, MAX_ICON_BYTES);
        if (result == null || !result.isOk()) {
            return Optional.empty();
        }
        String contentType = sniffImage(result.body(), result.contentType());
        if (contentType == null) {
            return Optional.empty();
        }
        return Optional.of(new FaviconResource(result.body(), contentType));
    }

    private FaviconFetchPort.Result fetchSafely(String url, int maxBytes) {
        try {
            return fetchPort.fetch(url, MAX_REDIRECTS, maxBytes);
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }

    static String normalizeDomain(String rawDomain) {
        String domain = StringUtils.trimToEmpty(rawDomain).toLowerCase(Locale.ROOT);
        while (domain.endsWith(".")) {
            domain = domain.substring(0, domain.length() - 1);
        }
        if (domain.isEmpty() || domain.length() > 253) {
            return null;
        }
        if (domain.indexOf('/') >= 0 || domain.indexOf(':') >= 0 || domain.indexOf('@') >= 0) {
            return null;
        }
        if (!DOMAIN_PATTERN.matcher(domain).matches()) {
            return null;
        }
        if (OutboundUrlGuard.isBlockedHostForDisplay(domain)) {
            return null;
        }
        return domain;
    }

    private static List<String> origins(String domain) {
        List<String> origins = new ArrayList<>();
        origins.add("https://" + domain);
        if (domain.startsWith("www.")) {
            String apex = domain.substring(4);
            if (apex.indexOf('.') > 0) {
                origins.add("https://" + apex);
            }
        } else {
            origins.add("https://www." + domain);
        }
        return origins;
    }

    static List<String> discoverIconUrls(String html, String baseUrl) {
        List<String> icons = new ArrayList<>();
        List<String> touchIcons = new ArrayList<>();
        Matcher matcher = LINK_TAG.matcher(html);
        while (matcher.find()) {
            Map<String, String> attributes = parseAttributes(matcher.group());
            String href = attributes.get("href");
            if (StringUtils.isBlank(href)) {
                continue;
            }
            String rel = StringUtils.defaultString(attributes.get("rel")).toLowerCase(Locale.ROOT);
            boolean icon = false;
            boolean touch = false;
            for (String token : rel.split("\\s+")) {
                if ("icon".equals(token)) {
                    icon = true;
                } else if ("apple-touch-icon".equals(token)
                        || "apple-touch-icon-precomposed".equals(token)) {
                    touch = true;
                }
            }
            if (!icon && !touch) {
                continue;
            }
            String resolved = resolveHref(baseUrl, href);
            if (resolved == null) {
                continue;
            }
            if (icon) {
                icons.add(resolved);
            } else {
                touchIcons.add(resolved);
            }
        }
        List<String> ordered = new ArrayList<>(icons);
        ordered.addAll(touchIcons);
        return ordered;
    }

    private static Map<String, String> parseAttributes(String tag) {
        Map<String, String> attributes = new LinkedHashMap<>();
        Matcher matcher = ATTRIBUTE.matcher(tag);
        while (matcher.find()) {
            String name = matcher.group(1).toLowerCase(Locale.ROOT);
            String value = matcher.group(2) != null
                    ? matcher.group(2)
                    : matcher.group(3) != null ? matcher.group(3) : matcher.group(4);
            attributes.putIfAbsent(name, StringUtils.defaultString(value));
        }
        return attributes;
    }

    private static String resolveHref(String baseUrl, String rawHref) {
        try {
            String href = rawHref.trim().replace("&amp;", "&");
            if (href.isEmpty() || href.regionMatches(true, 0, "data:", 0, 5)) {
                return null;
            }
            URI resolved = URI.create(baseUrl).resolve(href);
            String scheme = resolved.getScheme();
            if (scheme == null
                    || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
                return null;
            }
            if (StringUtils.isBlank(resolved.getHost())) {
                return null;
            }
            return resolved.toString();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String originOf(String url) {
        try {
            URI uri = URI.create(url);
            if (uri.getScheme() == null || uri.getHost() == null) {
                return null;
            }
            String port = uri.getPort() >= 0 ? ":" + uri.getPort() : "";
            return uri.getScheme().toLowerCase(Locale.ROOT) + "://"
                    + uri.getHost().toLowerCase(Locale.ROOT) + port;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static String sniffImage(byte[] bytes, String declaredContentType) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        String declared = StringUtils.trimToEmpty(declaredContentType).toLowerCase(Locale.ROOT);
        if (declared.contains("html")) {
            return null;
        }
        if (startsWith(bytes, new byte[]{0, 0, 1, 0})) {
            return "image/x-icon";
        }
        if (startsWith(bytes, new byte[]{
                (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A})) {
            return "image/png";
        }
        if (startsWith(bytes, new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF})) {
            return "image/jpeg";
        }
        if (startsWithAscii(bytes, "GIF87a") || startsWithAscii(bytes, "GIF89a")) {
            return "image/gif";
        }
        if (startsWithAscii(bytes, "RIFF") && bytes.length >= 12 && asciiAt(bytes, 8, "WEBP")) {
            return "image/webp";
        }
        if (startsWithAscii(bytes, "BM")) {
            return "image/bmp";
        }
        String head = new String(bytes, 0, Math.min(bytes.length, 1024), StandardCharsets.UTF_8).trim();
        if (head.startsWith("\uFEFF")) {
            head = head.substring(1).trim();
        }
        String lowerHead = head.toLowerCase(Locale.ROOT);
        if (lowerHead.startsWith("<!doctype html") || lowerHead.startsWith("<html")) {
            return null;
        }
        if (lowerHead.startsWith("<svg")
                || ((declared.contains("svg") || lowerHead.startsWith("<?xml"))
                && lowerHead.contains("<svg"))) {
            return "image/svg+xml";
        }
        return null;
    }

    private static boolean startsWith(byte[] bytes, byte[] prefix) {
        if (bytes.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (bytes[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean startsWithAscii(byte[] bytes, String prefix) {
        return asciiAt(bytes, 0, prefix);
    }

    private static boolean asciiAt(byte[] bytes, int offset, String text) {
        if (bytes.length < offset + text.length()) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if ((bytes[offset + i] & 0xff) != text.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private record PageDiscovery(List<String> icons, String finalOrigin) {
        static PageDiscovery empty() {
            return new PageDiscovery(List.of(), null);
        }
    }
}
