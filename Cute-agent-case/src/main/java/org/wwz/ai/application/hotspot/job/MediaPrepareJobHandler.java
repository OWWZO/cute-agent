package org.wwz.ai.application.hotspot.job;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Component;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.Job;
import org.wwz.ai.domain.hotspot.model.Publication;
import org.wwz.ai.domain.hotspot.publication.HotspotImageProxyPort;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;
import org.wwz.ai.types.hotspot.enums.Visibility;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 精选条目落定后预热卡片图与首图，读者打开页面时不再同步等待上游抓图。
 */
@Component
public class MediaPrepareJobHandler implements HotspotJobHandler {

    private final HotspotPublicationRepository publications;
    private final HotspotImageProxyPort imageProxy;

    public MediaPrepareJobHandler(HotspotPublicationRepository publications,
                                  HotspotImageProxyPort imageProxy) {
        this.publications = publications;
        this.imageProxy = imageProxy;
    }

    @Override
    public String queue() {
        return HotspotQueues.MEDIA_PREPARE;
    }

    @Override
    public void handle(Job job) {
        String url = HotspotJobPayload.string(job, "url");
        String mode = HotspotJobPayload.string(job, "mode");
        Instant now = Instant.now();
        if (url != null && !url.isBlank()) {
            imageProxy.prepare(url, mode == null || mode.isBlank() ? "card" : mode, now);
            return;
        }
        String articleId = HotspotJobPayload.string(job, "articleId");
        if (articleId == null || articleId.isBlank()) {
            throw new IllegalArgumentException("articleId or url missing");
        }
        Publication publication = publications.findPublication(articleId).orElse(null);
        if (publication == null || publication.isSuppressOriginal()
                || publication.getVisibility() == Visibility.WITHDRAWN) {
            return;
        }
        Article article = publications.findArticle(articleId).orElse(null);
        if (article == null) {
            return;
        }
        List<String> urls = collectImageUrls(article);
        for (int i = 0; i < urls.size(); i++) {
            imageProxy.prepare(urls.get(i), i == 0 ? "reading" : "card", now);
        }
    }

    private static List<String> collectImageUrls(Article article) {
        Set<String> urls = new LinkedHashSet<>();
        collectFromMedia(article.getMedia(), urls);
        if (article.getXPost() != null) {
            JSONObject post = HotspotJson.payload(article.getXPost());
            collectFromMedia(post.get("media"), urls);
            JSONObject quoted = post.getJSONObject("quoted");
            if (quoted != null) {
                collectFromMedia(quoted.get("media"), urls);
            }
        }
        if (article.getCover() != null) {
            JSONObject cover = HotspotJson.payload(article.getCover());
            String url = firstUrl(cover);
            if (url != null) {
                urls.add(url);
            }
        }
        return new ArrayList<>(urls);
    }

    private static void collectFromMedia(Object media, Set<String> urls) {
        if (media == null) {
            return;
        }
        JSONArray items;
        if (media instanceof JSONArray array) {
            items = array;
        } else if (media instanceof List<?> list) {
            items = new JSONArray(new ArrayList<>(list));
        } else {
            return;
        }
        for (Object item : items) {
            if (item instanceof String text) {
                if (text.startsWith("http")) {
                    urls.add(text);
                }
            } else if (item instanceof JSONObject object) {
                String url = firstUrl(object);
                if (url != null) {
                    urls.add(url);
                }
            }
        }
    }

    private static String firstUrl(JSONObject object) {
        if (object == null) {
            return null;
        }
        for (String key : List.of("url", "mediaUrl", "media_url", "previewImageUrl", "preview_image_url")) {
            String value = object.getString(key);
            if (value != null && value.startsWith("http")) {
                return value;
            }
        }
        return null;
    }
}
