package org.wwz.ai.application.hotspot.job;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.application.hotspot.events.HotspotDigestGate;
import org.wwz.ai.application.hotspot.events.HotspotGroupingService;
import org.wwz.ai.domain.hotspot.content.HotspotContentRepository;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.Job;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@Component
public class GroupJobHandler implements HotspotJobHandler {

    private final HotspotGroupingService groupingService;
    private final HotspotDigestGate digestGate;
    private HotspotJobQueuePort queue;
    private HotspotContentRepository content;

    public GroupJobHandler(HotspotGroupingService groupingService, HotspotDigestGate digestGate) {
        this.groupingService = groupingService;
        this.digestGate = digestGate;
    }

    @Autowired(required = false)
    public void setQueue(HotspotJobQueuePort queue) {
        this.queue = queue;
    }

    @Autowired(required = false)
    public void setContent(HotspotContentRepository content) {
        this.content = content;
    }

    @Override
    public String queue() {
        return HotspotQueues.EVENTS_GROUP;
    }

    @Override
    public void handle(Job job) {
        String articleId = HotspotJobPayload.string(job, "articleId");
        if (articleId == null || articleId.isBlank()) {
            throw new IllegalArgumentException("articleId missing");
        }
        HotspotGroupingService.ProcessResult result = groupingService.process(articleId);
        if (result.storyId() != null && (result.verdict() == null
                || !result.verdict().startsWith("signal"))) {
            digestGate.enqueueIfNeeded(result.storyId(), Instant.now());
            if (queue != null && result.factId() != null) {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("articleId", articleId);
                payload.put("factId", result.factId());
                payload.put("storyId", result.storyId());
                if (content != null) {
                    Article article = content.findArticleById(articleId).orElse(null);
                    if (article != null && article.getXPost() != null) {
                        String tweetId = HotspotJson.payload(article.getXPost()).getString("tweetId");
                        if (tweetId != null && !tweetId.isBlank()) {
                            payload.put("tweetId", tweetId);
                        }
                    }
                }
                queue.enqueue(HotspotQueues.EVENTS_REMATCH,
                        "rematch:" + result.factId() + ":" + articleId,
                        payload, 1, 3, Instant.now().plusSeconds(5));
            }
        }
    }
}
