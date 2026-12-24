package org.wwz.ai.application.hotspot.job;

import org.springframework.stereotype.Component;
import org.wwz.ai.application.hotspot.content.HotspotArticleUpsertService;
import org.wwz.ai.domain.hotspot.model.Job;

@Component
public class ExtractBodyJobHandler implements HotspotJobHandler {

    private final HotspotArticleUpsertService articleService;

    public ExtractBodyJobHandler(HotspotArticleUpsertService articleService) {
        this.articleService = articleService;
    }

    @Override
    public String queue() {
        return HotspotQueues.CONTENT_EXTRACT_BODY;
    }

    @Override
    public void handle(Job job) {
        String articleId = HotspotJobPayload.string(job, "articleId");
        if (articleId == null || articleId.isBlank()) {
            throw new IllegalArgumentException("articleId missing");
        }
        articleService.extractBody(articleId);
    }
}
