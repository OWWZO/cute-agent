package org.wwz.ai.infrastructure.hotspot.content;

import com.alibaba.fastjson.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.content.ArticleContentFetchPort;
import org.wwz.ai.domain.hotspot.content.ExtractedContent;
import org.wwz.ai.domain.hotspot.content.MediaItem;
import org.wwz.ai.domain.hotspot.source.SourceConfigValidator;
import org.wwz.ai.infrastructure.hotspot.source.HotspotHttpClient;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 抓取详情页并抽正文：优先 article/main，退回到文本量最大的正文容器；
 * 直连拿不到正文时依次尝试 Next.js RSC 文本与 Jina Reader。
 */
@Component
public class BodyExtractor implements ArticleContentFetchPort {

    private static final int MIN_BODY_CHARS = 80;
    private static final String JINA_CONTENT_MARKER = "\nMarkdown Content:\n";
    private static final Pattern JINA_WARNING = Pattern.compile(
            "^Warning:.*(?:Target URL returned error [45]\\d\\d\\b|requiring CAPTCHA).*$",
            Pattern.MULTILINE);
    private static final Pattern JINA_TITLE = Pattern.compile("^Title:\\s*(.*)$", Pattern.MULTILINE);
    private static final Pattern SIGN_IN_PATH = Pattern.compile(
            "(?i)/(?:login|signin|sign-in|auth)(?:[/?#]|$)");

    private final HotspotHttpClient httpClient;

    public BodyExtractor(HotspotHttpClient httpClient) {
        this.httpClient = httpClient;
    }

    @Override
    public ExtractedContent fetch(String url, Object sourceConfig) {
        Set<String> privateHosts = SourceConfigValidator.privateHosts(sourceConfig);
        DirectFetch direct = fetchDirect(url, privateHosts);
        if (direct.content() != null && direct.content().isOk()) {
            return direct.content();
        }
        if (direct.skipFallback()) {
            return direct.content();
        }
        if (direct.html() != null && !direct.html().isBlank()) {
            ExtractedContent rsc = RscBodyExtractor.extract(direct.html(), direct.pageUrl());
            if (rsc != null && rsc.isOk()) {
                return rsc;
            }
        }
        ExtractedContent jina = fetchViaJina(url, privateHosts);
        if (jina != null) {
            return jina;
        }
        return direct.content() == null
                ? ExtractedContent.builder().ok(false).media(List.of()).build()
                : direct.content();
    }

    private DirectFetch fetchDirect(String url, Set<String> privateHosts) {
        try {
            Map<String, String> headers = Map.of(
                    "Accept", "text/html,application/xhtml+xml;q=0.9,*/*;q=0.8",
                    "Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
            HotspotHttpClient.HttpResult result = httpClient.get(url, headers, privateHosts);
            boolean skipFallback = result.status() == 410 || result.status() == 401
                    || result.status() == 403 || result.status() == 451
                    || isSignInRedirect(url, result.finalUrl());
            if (result.status() != 200 || result.body().length == 0) {
                return new DirectFetch(ExtractedContent.builder().ok(false).media(List.of()).build(),
                        skipFallback, null, result.finalUrl());
            }
            String contentType = result.contentType() == null ? "" : result.contentType().toLowerCase();
            if (contentType.contains("text/markdown")) {
                String markdown = result.text().trim();
                String html = HtmlSanitizer.sanitize(MarkdownToHtml.render(markdown), result.finalUrl());
                String text = HtmlSanitizer.text(html);
                return new DirectFetch(ExtractedContent.builder()
                        .title(null)
                        .bodyHtml(html)
                        .bodyText(text)
                        .excerpt(excerpt(text))
                        .media(List.of())
                        .ok(text.length() >= MIN_BODY_CHARS)
                        .build(), skipFallback, null, result.finalUrl());
            }
            if (contentType.contains("text/plain")) {
                String text = result.text().trim();
                String html = HtmlSanitizer.sanitize("<pre>" + org.jsoup.nodes.Entities.escape(text) + "</pre>",
                        result.finalUrl());
                return new DirectFetch(ExtractedContent.builder()
                        .title(null)
                        .bodyHtml(html)
                        .bodyText(text)
                        .excerpt(excerpt(text))
                        .media(List.of())
                        .ok(!text.isBlank())
                        .build(), skipFallback, null, result.finalUrl());
            }
            Document document = Jsoup.parse(result.text(), result.finalUrl());
            document.select("script, style, nav, footer, aside, form, iframe, noscript, svg").remove();
            String title = firstNonBlank(
                    text(document.selectFirst("meta[property='og:title']"), "content"),
                    text(document.selectFirst("h1"), null),
                    document.title());
            Element content = chooseContent(document);
            if (content == null) {
                content = document.body();
            }
            String bodyHtml = HtmlSanitizer.sanitize(content.html(), result.finalUrl());
            String bodyText = HtmlSanitizer.text(bodyHtml);
            List<MediaItem> media = MediaExtractor.extract(document, result.finalUrl());
            MediaItem cover = MediaExtractor.cover(media);
            ExtractedContent extracted = ExtractedContent.builder()
                    .title(title)
                    .bodyHtml(bodyHtml)
                    .bodyText(bodyText)
                    .excerpt(excerpt(bodyText))
                    .media(media)
                    .cover(cover)
                    .ok(bodyText.length() >= MIN_BODY_CHARS)
                    .build();
            return new DirectFetch(extracted, skipFallback, result.text(), result.finalUrl());
        } catch (IOException | RuntimeException e) {
            return new DirectFetch(ExtractedContent.builder().ok(false).media(List.of()).build(),
                    false, null, url);
        }
    }

    private ExtractedContent fetchViaJina(String url, Set<String> privateHosts) {
        String key = firstNonBlank(System.getProperty("jina.api.key"), System.getenv("JINA_API_KEY"));
        if (key == null || key.isBlank() || !pageFetchable(url)) {
            return null;
        }
        String base = firstNonBlank(System.getProperty("jina.base.url"),
                System.getenv("JINA_BASE_URL"), "https://r.jina.ai").replaceAll("/+$", "");
        try {
            HotspotHttpClient.HttpResult result = httpClient.get(base + "/" + url,
                    Map.of("Authorization", "Bearer " + key,
                            "x-return-format", "markdown",
                            "Accept", "text/plain"),
                    privateHosts, 60);
            if (result.status() != 200 || result.body().length == 0) {
                return null;
            }
            String raw = result.text();
            int at = raw.indexOf(JINA_CONTENT_MARKER);
            String header = at < 0 ? "" : raw.substring(0, at);
            if (JINA_WARNING.matcher(header).find()) {
                return null;
            }
            String markdown = (at < 0 ? raw : raw.substring(at + JINA_CONTENT_MARKER.length())).trim();
            if (markdown.length() < MIN_BODY_CHARS) {
                return null;
            }
            String bodyHtml = HtmlSanitizer.sanitize(MarkdownToHtml.render(markdown), url);
            String bodyText = HtmlSanitizer.text(bodyHtml);
            if (bodyText.length() < MIN_BODY_CHARS) {
                return null;
            }
            Matcher titleMatcher = JINA_TITLE.matcher(header);
            String title = titleMatcher.find() ? titleMatcher.group(1).trim() : null;
            return ExtractedContent.builder()
                    .title(title)
                    .bodyHtml(bodyHtml)
                    .bodyText(bodyText)
                    .excerpt(excerpt(bodyText))
                    .media(List.of())
                    .ok(true)
                    .build();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static boolean pageFetchable(String url) {
        try {
            URI uri = URI.create(url);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase();
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                return false;
            }
            return !(host.equals("x.com") || host.endsWith(".x.com")
                    || host.equals("twitter.com") || host.endsWith(".twitter.com")
                    || host.equals("mp.weixin.qq.com"));
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean isSignInRedirect(String requested, String landed) {
        if (requested == null || landed == null || requested.equals(landed)) {
            return false;
        }
        try {
            String requestedPath = URI.create(requested).getPath();
            String landedPath = URI.create(landed).getPath();
            return landedPath != null && !landedPath.equals(requestedPath)
                    && SIGN_IN_PATH.matcher(landedPath).find();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static Element chooseContent(Document document) {
        for (String selector : List.of("article", "main", "[role=main]", ".post-content", ".article-content", ".entry-content")) {
            Element candidate = document.selectFirst(selector);
            if (candidate != null && candidate.text().length() >= 120) {
                return candidate;
            }
        }
        Element best = null;
        int bestScore = 0;
        for (Element element : document.select("div, section")) {
            int score = element.text().length() + element.select("p").size() * 40;
            if (score > bestScore && element.select("p").size() >= 2) {
                best = element;
                bestScore = score;
            }
        }
        return best;
    }

    private static String text(Element element, String attribute) {
        if (element == null) {
            return "";
        }
        return attribute == null ? element.text().trim() : element.attr(attribute).trim();
    }

    private static String excerpt(String text) {
        if (text == null) {
            return null;
        }
        String collapsed = HtmlSanitizer.collapse(text);
        return collapsed.length() <= 320 ? collapsed : collapsed.substring(0, 320);
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private record DirectFetch(ExtractedContent content, boolean skipFallback,
                               String html, String pageUrl) {
    }
}
