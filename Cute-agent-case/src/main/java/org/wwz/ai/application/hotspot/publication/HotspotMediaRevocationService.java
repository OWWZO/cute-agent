package org.wwz.ai.application.hotspot.publication;

import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.publication.HotspotMediaDisplayRepository;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 记录公开页面实际展示的媒体；停止展示且无其他文章展示时写入撤回，重新展示时解除撤回。
 */
@Service
public class HotspotMediaRevocationService {

    private static final Duration REVOCATION_TTL = Duration.ofDays(60);

    private final HotspotMediaDisplayRepository repository;

    public HotspotMediaRevocationService(HotspotMediaDisplayRepository repository) {
        this.repository = repository;
    }

    public void recordShownMedia(String articleId, Article article, boolean showsMedia,
                                 boolean fullText, Object strippedImages, Instant now) {
        List<String> shown = List.of();
        if (showsMedia && article != null) {
            if (fullText) {
                List<String> translations =
                        repository.listTranslationBodyHtml(articleId, article.getRevision());
                shown = HotspotMediaUrls.articleRawMediaUrls(article, translations,
                        !HotspotMediaUrls.hasPicture(article.getBodyHtml()));
            } else {
                shown = HotspotMediaUrls.postRawMediaUrls(article);
            }
            shown = HotspotMediaUrls.filterStripped(shown, strippedImages);
        }
        replaceShownMedia(articleId, shown, now == null ? Instant.now() : now);
    }

    private void replaceShownMedia(String articleId, List<String> shown, Instant now) {
        Map<String, String> desired = new LinkedHashMap<>();
        for (String url : shown) {
            if (url != null && url.matches("(?i)^https?://.+")) {
                desired.putIfAbsent(HotspotJson.sha256(url), url);
            }
        }
        Map<String, String> before = repository.listDisplays(articleId);
        List<String> stopped = new ArrayList<>();
        for (String hash : before.keySet()) {
            if (!desired.containsKey(hash)) {
                stopped.add(hash);
            }
        }
        if (!stopped.isEmpty()) {
            repository.deleteDisplays(articleId, stopped);
            Set<String> elsewhere = repository.listDisplayedHashesElsewhere(stopped, articleId);
            List<String> unshown = stopped.stream()
                    .filter(hash -> !elsewhere.contains(hash))
                    .toList();
            if (!unshown.isEmpty()) {
                repository.revoke(unshown, now.plus(REVOCATION_TTL));
            }
        }
        Map<String, String> started = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : desired.entrySet()) {
            if (!before.containsKey(entry.getKey())) {
                started.put(entry.getKey(), entry.getValue());
            }
        }
        if (!started.isEmpty()) {
            repository.insertDisplays(articleId, started);
            repository.deleteRevocations(started.keySet());
        }
    }
}
