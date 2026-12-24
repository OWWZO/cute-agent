package org.wwz.ai.application.hotspot.job;

import org.springframework.stereotype.Component;
import org.wwz.ai.application.hotspot.collect.HotspotSourceCollectService;
import org.wwz.ai.domain.hotspot.model.Job;
import org.wwz.ai.types.hotspot.enums.FetchRunStatus;

@Component
public class SourceFetchXJobHandler implements HotspotJobHandler {

    private final HotspotSourceCollectService collectService;

    public SourceFetchXJobHandler(HotspotSourceCollectService collectService) {
        this.collectService = collectService;
    }

    @Override
    public String queue() {
        return HotspotQueues.SOURCES_FETCH_X;
    }

    @Override
    public void handle(Job job) {
        String sourceId = HotspotJobPayload.string(job, "sourceId");
        if (sourceId == null || sourceId.isBlank()) {
            throw new IllegalArgumentException("sourceId missing");
        }
        HotspotSourceCollectService.CollectResult result =
                collectService.collect(sourceId, HotspotJobPayload.bool(job, "force"));
        if (result.getStatus() == FetchRunStatus.FAILED) {
            throw new IllegalStateException(result.getError() == null ? "source fetch failed" : result.getError());
        }
    }
}
