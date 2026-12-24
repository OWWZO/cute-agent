package org.wwz.ai.application.hotspot.job;

import org.springframework.stereotype.Component;
import org.wwz.ai.application.hotspot.editorial.HotspotAnalysisService;
import org.wwz.ai.domain.hotspot.model.Job;

@Component
public class AnalyzeJobHandler implements HotspotJobHandler {

    private final HotspotAnalysisService analysisService;

    public AnalyzeJobHandler(HotspotAnalysisService analysisService) {
        this.analysisService = analysisService;
    }

    @Override
    public String queue() {
        return HotspotQueues.CONTENT_ANALYZE;
    }

    @Override
    public void handle(Job job) {
        String articleId = HotspotJobPayload.string(job, "articleId");
        if (articleId == null || articleId.isBlank()) {
            throw new IllegalArgumentException("articleId missing");
        }
        analysisService.process(articleId);
    }
}
