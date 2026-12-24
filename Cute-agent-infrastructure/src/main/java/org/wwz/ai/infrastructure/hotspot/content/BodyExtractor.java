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
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 抓取详情页并抽正文：优先 article/main，退回到文本量最大的正文容器。
 */
@Component
public class BodyExtractor implements ArticleContentFetchPort {

    private final HotspotHttpClient httpClient;

    public BodyExtractor(HotspotHttpClient httpClient) {
        this.httpClient = httpClient;
    }

    @Override
    public ExtractedContent fetch(String url, Object sourceConfig) {
        try {
            Map<String, String> headers = Map.of(
                    "Accept", "text/html,application/xhtml+xml;q=0.9,*/*;q=0.8",
                    "Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
            HotspotHttpClient.HttpResult result = httpClient.get(url, headers,
                    SourceConfigValidator.privateHosts(sourceConfig));
            if (result.status() != 200 || result.body().length == 0) {
                return ExtractedContent.builder().ok(false).media(List.of()).build();
            }
            String contentType = result.contentType() == null ? "" : result.contentType().toLowerCase();
            if (contentType.contains("text/plain") || contentType.contains("text/markdown")) {
                String text = result.text().trim();
                String html = HtmlSanitizer.sanitize("<pre>" + org.jsoup.nodes.Entities.escape(text) + "</pre>",
                        result.finalUrl());
                return ExtractedContent.builder()
                        .title(null)
                        .bodyHtml(html)
                        .bodyText(text)
                        .excerpt(excerpt(text))
                        .media(List.of())
                        .ok(!text.isBlank())
                        .build();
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
            return ExtractedContent.builder()
                    .title(title)
                    .bodyHtml(bodyHtml)
                    .bodyText(bodyText)
                    .excerpt(excerpt(bodyText))
                    .media(media)
                    .cover(cover)
                    .ok(bodyText.length() >= 80)
                    .build();
        } catch (IOException | RuntimeException e) {
            return ExtractedContent.builder().ok(false).media(List.of()).build();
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

}
