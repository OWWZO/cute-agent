package org.wwz.ai.infrastructure.hotspot.source;

import com.alibaba.fastjson.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.source.HotspotSourceAdapter;
import org.wwz.ai.domain.hotspot.source.SourceCandidate;
import org.wwz.ai.domain.hotspot.source.SourceFetchResult;
import org.wwz.ai.types.hotspot.enums.BodyStatus;
import org.wwz.ai.types.hotspot.enums.SourceKind;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class WebListSourceAdapter implements HotspotSourceAdapter {

    private final HotspotHttpClient httpClient;

    public WebListSourceAdapter(HotspotHttpClient httpClient) {
        this.httpClient = httpClient;
    }

    @Override
    public SourceKind kind() {
        return SourceKind.WEB_LIST;
    }

    @Override
    public SourceFetchResult fetch(Source source, boolean force) {
        JSONObject config = SourceAdapterSupport.config(source);
        String url = config.getString("url");
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("url missing");
        }
        try {
            HotspotHttpClient.HttpResult result = SourceAdapterSupport.fetchListing(
                    source, httpClient, url,
                    Map.of("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8"),
                    "listing", force);
            if (result.status() == 304 || result.notModified()) {
                return SourceFetchResult.builder()
                        .candidates(List.of())
                        .cursor(SourceAdapterSupport.nextCursor(source, "listing", result))
                        .notModified(true).build();
            }
            if (result.status() != 200) {
                throw new IOException("WEB_LIST HTTP " + result.status());
            }
            String base = config.getString("baseUrl");
            if (base == null || base.isBlank()) {
                base = result.finalUrl();
            }
            String mode = config.getString("parseMode");
            List<SourceCandidate> candidates = mode != null && mode.startsWith("markdown")
                    ? fromMarkdown(result.text(), base, config)
                    : fromHtml(result.text(), base, config);
            return SourceFetchResult.builder()
                    .candidates(candidates)
                    .cursor(SourceAdapterSupport.nextCursor(source, "listing", result))
                    .etag(result.etag())
                    .lastModified(result.lastModified())
                    .build();
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("网页列表抓取失败: " + e.getMessage(), e);
        }
    }

    private static List<SourceCandidate> fromHtml(String html, String baseUrl, JSONObject config) {
        Document document = Jsoup.parse(html, baseUrl);
        String itemSelector = config.getString("itemSelector");
        if (itemSelector == null || itemSelector.isBlank()) {
            itemSelector = "a[href]";
        }
        String linkSelector = config.getString("linkSelector");
        if (linkSelector == null || linkSelector.isBlank()) {
            linkSelector = "a[href]";
        }
        String titleSelector = config.getString("titleSelector");
        String dateSelector = config.getString("publishedAtSelector");
        String dateRegex = config.getString("publishedAtRegex");
        String offset = config.getString("publishedAtUtcOffset");
        boolean preserveFragment = config.getBooleanValue("preserveUrlFragment");
        String listing = config.getString("url");
        Map<String, SourceCandidate> out = new LinkedHashMap<>();
        for (Element item : document.select(itemSelector)) {
            Element link = item.is(linkSelector) ? item : item.selectFirst(linkSelector);
            if (link == null) {
                continue;
            }
            String target = SourceAdapterSupport.absoluteUrl(link.attr("href"), baseUrl);
            if (target == null || !SourceAdapterSupport.allowedUrl(target, config)) {
                continue;
            }
            boolean sameListing = listing != null && SourceAdapterSupport.navigationLink(target, listing);
            if (sameListing && (!preserveFragment || !target.contains("#"))) {
                continue;
            }
            if (!sameListing && SourceAdapterSupport.navigationLink(target, listing)) {
                continue;
            }
            Element heading = titleSelector == null || titleSelector.isBlank()
                    ? link : (item.is(titleSelector) ? item : item.selectFirst(titleSelector));
            String title = heading == null ? link.text() : heading.text();
            title = title.replaceAll("\\s+", " ").trim();
            if (title.isBlank()) {
                title = link.attr("title").trim();
            }
            if (title.isBlank()) {
                continue;
            }
            Instant published = null;
            String publicationTime = null;
            if (dateSelector != null && !dateSelector.isBlank()) {
                Element date = item.selectFirst(dateSelector);
                if (date == null && item.is(dateSelector)) {
                    date = item;
                }
                if (date != null) {
                    for (String candidate : List.of(date.attr("datetime"), date.attr("content"),
                            date.attr("title"), date.text())) {
                        published = SourceAdapterSupport.parseDate(candidate, offset);
                        if (published != null) {
                            publicationTime = SourceAdapterSupport.publicationTime(candidate, published);
                            break;
                        }
                    }
                }
            }
            if (published == null && dateRegex != null && !dateRegex.isBlank()) {
                Matcher matcher = Pattern.compile(dateRegex).matcher(item.outerHtml());
                if (matcher.find()) {
                    String value = matcher.groupCount() >= 1 ? matcher.group(1) : matcher.group();
                    published = SourceAdapterSupport.parseDate(value, offset);
                    publicationTime = SourceAdapterSupport.publicationTime(value, published);
                }
            }
            out.putIfAbsent(target, SourceCandidate.builder()
                    .url(target)
                    .title(title)
                    .publishedAt(published)
                    .publicationTime(publicationTime)
                    .bodyStatus(BodyStatus.PENDING)
                    .build());
        }
        return List.copyOf(out.values());
    }

    private static List<SourceCandidate> fromMarkdown(String markdown, String baseUrl, JSONObject config) {
        String listing = config.getString("url");
        boolean preserveFragment = config.getBooleanValue("preserveUrlFragment");
        Map<String, SourceCandidate> out = new LinkedHashMap<>();
        Pattern link = Pattern.compile("\\[([^\\]]{6,1000})\\]\\((https?://[^)\\s]+|/[^)\\s]*)");
        Matcher matcher = link.matcher(markdown);
        while (matcher.find()) {
            String target = SourceAdapterSupport.absoluteUrl(matcher.group(2), baseUrl);
            if (target == null || !SourceAdapterSupport.allowedUrl(target, config)) {
                continue;
            }
            boolean same = listing != null && SourceAdapterSupport.navigationLink(target, listing);
            if (same && (!preserveFragment || !target.contains("#"))) {
                continue;
            }
            if (!same && SourceAdapterSupport.navigationLink(target, listing)) {
                continue;
            }
            String title = matcher.group(1).replaceAll("[*_`#]", "").replaceAll("\\s+", " ").trim();
            if (title.isBlank()) {
                continue;
            }
            out.putIfAbsent(target, SourceCandidate.builder()
                    .url(target).title(title).bodyStatus(BodyStatus.PENDING).build());
        }
        return List.copyOf(out.values());
    }
}
