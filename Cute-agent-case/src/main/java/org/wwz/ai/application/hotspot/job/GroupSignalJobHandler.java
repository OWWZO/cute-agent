package org.wwz.ai.application.hotspot.job;

import org.springframework.stereotype.Component;
import org.wwz.ai.application.hotspot.events.HotspotGroupingService;
import org.wwz.ai.domain.hotspot.model.Job;

@Component
public class GroupSignalJobHandler implements HotspotJobHandler {

    private final HotspotGroupingService groupingService;

    public GroupSignalJobHandler(HotspotGroupingService groupingService) {
        this.groupingService = groupingService;
    }

    @Override
    public String queue() {
        return HotspotQueues.EVENTS_GROUP_SIGNAL;
    }

    @Override
    public void handle(Job job) {
        String articleId = HotspotJobPayload.string(job, "articleId");
        if (articleId == null || articleId.isBlank()) {
            throw new IllegalArgumentException("articleId missing");
        }
        groupingService.process(articleId);
    }
}
