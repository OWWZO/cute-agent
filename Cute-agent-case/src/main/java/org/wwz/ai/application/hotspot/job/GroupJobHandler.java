package org.wwz.ai.application.hotspot.job;

import org.springframework.stereotype.Component;
import org.wwz.ai.application.hotspot.events.HotspotDigestGate;
import org.wwz.ai.application.hotspot.events.HotspotGroupingService;
import org.wwz.ai.domain.hotspot.model.Job;

import java.time.Instant;

@Component
public class GroupJobHandler implements HotspotJobHandler {

    private final HotspotGroupingService groupingService;
    private final HotspotDigestGate digestGate;

    public GroupJobHandler(HotspotGroupingService groupingService, HotspotDigestGate digestGate) {
        this.groupingService = groupingService;
        this.digestGate = digestGate;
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
        }
    }
}
