package org.wwz.ai.infrastructure.hotspot.source;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.rometools.rome.feed.synd.SyndCategory;
import com.rometools.rome.feed.synd.SyndContent;
import com.rometools.rome.feed.synd.SyndEnclosure;
import com.rometools.rome.feed.synd.SyndEntry;
import com.rometools.rome.feed.synd.SyndFeed;
import com.rometools.rome.io.SyndFeedInput;
import com.rometools.rome.io.XmlReader;
import org.jsoup.Jsoup;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.content.MediaItem;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.source.HotspotSourceAdapter;
import org.wwz.ai.domain.hotspot.source.SourceCandidate;
import org.wwz.ai.domain.hotspot.source.SourceFetchResult;
import org.wwz.ai.infrastructure.hotspot.content.HtmlSanitizer;
import org.wwz.ai.types.hotspot.enums.BodyStatus;
import org.wwz.ai.types.hotspot.enums.SourceKind;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Component
public class RssSourceAdapter implements HotspotSourceAdapter {

    private final HotspotHttpClient httpClient;

    public RssSourceAdapter(HotspotHttpClient httpClient) {
        this.httpClient = httpClient;
    }

    @Override
    public SourceKind kind() {
        return SourceKind.RSS;
    }

    @Override
    public SourceFetchResult fetch(Source source, boolean force) {
        JSONObject config = SourceAdapterSupport.config(source);
        String feedUrl = config.getString("feedUrl");
        if (feedUrl == null || feedUrl.isBlank()) {
            throw new IllegalArgumentException("feedUrl missing");
        }
        try {
            HotspotHttpClient.HttpResult result = SourceAdapterSupport.fetchListing(
                    source, httpClient, feedUrl,
                    Map.of("Accept", "application/rss+xml, application/atom+xml, application/xml;q=0.9, */*;q=0.8"),
                    "rss", force);
            if (result.status() == 304 || result.notModified()) {
                return SourceFetchResult.builder()
                        .candidates(List.of())
                        .cursor(SourceAdapterSupport.nextCursor(source, "rss", result))
                        .notModified(true).build();
            }
            if (result.status() != 200) {
                throw new IOException("RSS HTTP " + result.status());
            }
            SyndFeed input = new SyndFeedInput().build(new XmlReader(new ByteArrayInputStream(result.body())));
            boolean summaryIsBody = config.getBooleanValue("summaryIsBody");
            List<SourceCandidate> out = new ArrayList<>();
            for (SyndEntry entry : input.getEntries()) {
                if (!categoryAllowed(entry, config)) {
                    continue;
                }
                String sourceUpdated = entry.getUri();
                String link = entry.getLink();
                if (link == null || link.isBlank()) {
                    link = sourceUpdated;
                }
                link = SourceAdapterSupport.absoluteUrl(link, result.finalUrl());
                if (link == null || !SourceAdapterSupport.allowedUrl(link, config)) {
                    continue;
                }
                String title = SourceAdapterSupport.text(entry.getTitle());
                if (title.isBlank()) {
                    continue;
                }
                String description = entry.getDescription() == null ? "" : entry.getDescription().getValue();
                String content = "";
                if (entry.getContents() != null && !entry.getContents().isEmpty()) {
                    SyndContent first = entry.getContents().get(0);
                    content = first == null || first.getValue() == null ? "" : first.getValue();
                }
                String rawHtml = !content.isBlank() ? content : description;
                String bodyHtml = rawHtml.isBlank() ? null : HtmlSanitizer.sanitize(rawHtml, link);
                String bodyText = bodyHtml == null ? "" : HtmlSanitizer.text(bodyHtml);
                String summaryText = SourceAdapterSupport.text(description);
                String excerpt = summaryText.isBlank() ? SourceAdapterSupport.truncate(bodyText, 2000)
                        : SourceAdapterSupport.truncate(summaryText, 2000);
                boolean bodyWhole = !bodyText.isBlank()
                        && (bodyText.length() > 280 || summaryIsBody);
                java.util.Date publishedDate = entry.getPublishedDate() == null ? entry.getUpdatedDate()
                        : entry.getPublishedDate();
                if (publishedDate == null && entry.getUpdatedDate() != null) {
                    publishedDate = entry.getUpdatedDate();
                }
                Instant published = publishedDate == null ? null : publishedDate.toInstant();
                List<MediaItem> media = media(entry, bodyHtml, link);
                out.add(SourceCandidate.builder()
                        .url(link)
                        .title(title)
                        .author(entry.getAuthor() == null ? null : entry.getAuthor().trim())
                        .publishedAt(published)
                        .publicationTime(published == null ? null : published.toString())
                        .excerpt(excerpt)
                        .bodyHtml(bodyWhole ? bodyHtml : null)
                        .bodyText(bodyWhole ? bodyText : null)
                        .bodyStatus(bodyWhole ? BodyStatus.OK : BodyStatus.PENDING)
                        .media(media)
                        .raw(entry.getUri())
                        .build());
            }
            return SourceFetchResult.builder()
                    .candidates(out)
                    .cursor(SourceAdapterSupport.nextCursor(source, "rss", result))
                    .etag(result.etag())
                    .lastModified(result.lastModified())
                    .build();
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("RSS 抓取失败: " + e.getMessage(), e);
        } catch (Exception e) {
            throw new IllegalStateException("RSS 解析失败: " + e.getMessage(), e);
        }
    }

    private static boolean categoryAllowed(SyndEntry entry, JSONObject config) {
        List<String> categories = new ArrayList<>();
        if (entry.getCategories() != null) {
            for (SyndCategory category : entry.getCategories()) {
                if (category != null && category.getName() != null) {
                    categories.add(category.getName().toLowerCase());
                }
            }
        }
        List<String> deny = config.getJSONArray("denyCategories") == null
                ? List.of() : config.getJSONArray("denyCategories").toJavaList(String.class);
        for (String word : deny) {
            if (categories.stream().anyMatch(c -> c.contains(word.toLowerCase()))) {
                return false;
            }
        }
        List<String> allow = config.getJSONArray("allowCategories") == null
                ? List.of() : config.getJSONArray("allowCategories").toJavaList(String.class);
        return allow.isEmpty() || categories.stream().anyMatch(c -> allow.stream()
                .anyMatch(word -> c.contains(word.toLowerCase())));
    }

    private static List<MediaItem> media(SyndEntry entry, String bodyHtml, String baseUrl) {
        List<MediaItem> out = new ArrayList<>();
        if (entry.getEnclosures() != null) {
            for (SyndEnclosure enclosure : entry.getEnclosures()) {
                if (enclosure.getType() != null && enclosure.getType().startsWith("image/")) {
                    String url = SourceAdapterSupport.absoluteUrl(enclosure.getUrl(), baseUrl);
                    if (url != null) {
                        out.add(MediaItem.builder().kind("image").url(url).build());
                    }
                }
            }
        }
        if (bodyHtml != null) {
            for (var image : Jsoup.parseBodyFragment(bodyHtml, baseUrl).select("img[src]")) {
                String url = SourceAdapterSupport.absoluteUrl(image.attr("src"), baseUrl);
                if (url != null && out.stream().noneMatch(item -> url.equals(item.getUrl()))) {
                    out.add(MediaItem.builder().kind("image").url(url).alt(image.attr("alt")).build());
                }
                if (out.size() >= 6) {
                    break;
                }
            }
        }
        return List.copyOf(out);
    }
}
