package org.wwz.ai.application.hotspot.job;

import org.springframework.stereotype.Component;
import org.wwz.ai.application.hotspot.events.HotspotGroupingService;
import org.wwz.ai.domain.hotspot.model.Job;

/**
 * 事实新增或证据升级后：唤醒回复/引用它的讨论帖，并重跑 48 小时内相近的未挂接讨论帖。
 */
@Component
public class EventsRematchJobHandler implements HotspotJobHandler {

    private final HotspotGroupingService groupingService;

    public EventsRematchJobHandler(HotspotGroupingService groupingService) {
        this.groupingService = groupingService;
    }

    @Override
    public String queue() {
        return HotspotQueues.EVENTS_REMATCH;
    }

    @Override
    public void handle(Job job) {
        String articleId = HotspotJobPayload.string(job, "articleId");
        String tweetId = HotspotJobPayload.string(job, "tweetId");
        Long factId = HotspotJobPayload.longValue(job, "factId");
        if (tweetId != null && !tweetId.isBlank()) {
            groupingService.reclaimSignalReplies(tweetId, articleId);
        }
        if (factId != null) {
            groupingService.rematchSignals(factId, articleId);
        }
    }
}
