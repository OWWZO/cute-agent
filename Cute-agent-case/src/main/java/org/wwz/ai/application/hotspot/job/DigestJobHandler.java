package org.wwz.ai.application.hotspot.job;

import org.springframework.stereotype.Component;
import org.wwz.ai.application.hotspot.events.HotspotDigestService;
import org.wwz.ai.application.hotspot.events.HotspotRelatedStoryService;
import org.wwz.ai.domain.hotspot.model.Job;

import java.time.Instant;

@Component
public class DigestJobHandler implements HotspotJobHandler {

    private final HotspotDigestService digestService;
    private final HotspotRelatedStoryService relatedService;

    public DigestJobHandler(HotspotDigestService digestService,
                            HotspotRelatedStoryService relatedService) {
        this.digestService = digestService;
        this.relatedService = relatedService;
    }

    @Override
    public String queue() {
        return HotspotQueues.EVENTS_DIGEST;
    }

    @Override
    public void handle(Job job) {
        Long storyId = HotspotJobPayload.longValue(job, "storyId");
        if (storyId == null) {
            throw new IllegalArgumentException("storyId missing");
        }
        digestService.process(storyId, HotspotJobPayload.bool(job, "rewrite"));
        relatedService.reconcile(Instant.now());
    }
}
