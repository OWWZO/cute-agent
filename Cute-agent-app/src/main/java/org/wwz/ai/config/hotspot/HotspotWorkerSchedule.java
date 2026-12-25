package org.wwz.ai.config.hotspot;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.wwz.ai.application.hotspot.collect.HotspotSourceCollectService;
import org.wwz.ai.application.hotspot.events.HotspotRelatedStoryService;
import org.wwz.ai.application.hotspot.events.HotspotHeatService;
import org.wwz.ai.application.hotspot.events.HotspotHotRankingService;
import org.wwz.ai.application.hotspot.job.HotspotQueues;
import org.wwz.ai.application.hotspot.operations.HotspotDiscoveryPushService;
import org.wwz.ai.application.hotspot.operations.HotspotPrerenderJob;
import org.wwz.ai.application.hotspot.publication.HotspotPublicationService;
import org.wwz.ai.application.hotspot.reports.HotspotReportScheduler;
import org.wwz.ai.domain.hotspot.content.HotspotContentRepository;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 单进程内的后台周期任务：入队到期信源、刷新热度快照与热榜、补齐到期日报/周报/月报。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotWorkerSchedule {

    private final HotspotSourceCollectService sourceCollectService;
    private final HotspotHeatService heatService;
    private final HotspotHotRankingService hotRankingService;
    private final HotspotReportScheduler reportScheduler;
    private final HotspotPrerenderJob prerenderJob;
    private final HotspotContentRepository contentRepository;
    private final HotspotJobQueuePort queue;
    private final HotspotPublicationService publicationService;
    private final HotspotRelatedStoryService relatedStoryService;
    private final HotspotDiscoveryPushService discoveryPushService;

    public HotspotWorkerSchedule(HotspotSourceCollectService sourceCollectService,
                                 HotspotHeatService heatService,
                                 HotspotHotRankingService hotRankingService,
                                 HotspotReportScheduler reportScheduler,
                                 HotspotPrerenderJob prerenderJob,
                                 HotspotContentRepository contentRepository,
                                 HotspotJobQueuePort queue,
                                 HotspotPublicationService publicationService,
                                 HotspotRelatedStoryService relatedStoryService,
                                 HotspotDiscoveryPushService discoveryPushService) {
        this.sourceCollectService = sourceCollectService;
        this.heatService = heatService;
        this.hotRankingService = hotRankingService;
        this.reportScheduler = reportScheduler;
        this.prerenderJob = prerenderJob;
        this.contentRepository = contentRepository;
        this.queue = queue;
        this.publicationService = publicationService;
        this.relatedStoryService = relatedStoryService;
        this.discoveryPushService = discoveryPushService;
    }

    @Scheduled(cron = "0 * * * * *", zone = "Asia/Shanghai")
    public void enqueueDueSources() {
        try {
            int queued = sourceCollectService.enqueueDue(Instant.now());
            if (queued > 0) {
                log.info("Hotspot enqueued {} due sources", queued);
            }
        } catch (RuntimeException e) {
            log.warn("Hotspot enqueue due sources failed: {}", e.getMessage(), e);
        }
    }

    @Scheduled(cron = "0 */10 * * * *", zone = "Asia/Shanghai")
    public void refreshHeatAndRanking() {
        try {
            Instant now = Instant.now();
            int snapshots = heatService.snapshotHourly(now);
            HotspotHotRankingService.RankingResult ranking = hotRankingService.compute(now);
            if (snapshots > 0 || ranking.isChanged()) {
                log.info("Hotspot heat snapshots={}, ranking entries={}, changed={}",
                        snapshots, ranking.getEntries(), ranking.isChanged());
            }
        } catch (RuntimeException e) {
            log.warn("Hotspot heat refresh failed: {}", e.getMessage(), e);
        }
    }

    @Scheduled(cron = "0 */30 * * * *", zone = "Asia/Shanghai")
    public void composeDueReports() {
        try {
            HotspotReportScheduler.DueResult result = reportScheduler.runScheduled(Instant.now());
            if (!result.getGenerated().isEmpty() || !result.getFailed().isEmpty()) {
                log.info("Hotspot reports generated={}, failed={}",
                        result.getGenerated(), result.getFailed());
            }
        } catch (RuntimeException e) {
            log.warn("Hotspot report schedule failed: {}", e.getMessage(), e);
        }
    }

    @Scheduled(cron = "0 15 * * * *", zone = "Asia/Shanghai")
    public void prerenderPublicPages() {
        prerenderJob.runScheduled();
    }

    /**
     * 补齐丢失或卡住的归组任务，并为已分析但归组尚未完成、超过 2 分钟没有公开投影的报道兜底发布。
     */
    @Scheduled(cron = "0 */5 * * * *", zone = "Asia/Shanghai")
    public void sweepUngrouped() {
        try {
            Instant now = Instant.now();
            int enqueued = 0;
            for (HotspotContentRepository.PendingGrouping pending
                    : contentRepository.listPendingGrouping(now.minus(Duration.ofMinutes(3)), 100)) {
                String articleId = pending.articleId();
                Map<String, Object> payload = pending.signal()
                        ? Map.of("articleId", articleId, "signalOnly", true)
                        : Map.of("articleId", articleId);
                queue.enqueue(pending.signal() ? HotspotQueues.EVENTS_GROUP_SIGNAL
                                : HotspotQueues.EVENTS_GROUP,
                        articleId, payload, 0, 5, now);
                enqueued++;
            }
            int published = 0;
            List<String> unpublished = contentRepository.listUnpublishedAnalyzedEditorial(
                    now.minus(Duration.ofMinutes(2)), 100);
            for (String articleId : unpublished) {
                if (publicationService.rebuild(articleId) != null) {
                    published++;
                }
            }
            if (enqueued > 0 || published > 0) {
                log.info("Hotspot sweep enqueued={}, published={}", enqueued, published);
            }
        } catch (RuntimeException e) {
            log.warn("Hotspot sweep failed: {}", e.getMessage(), e);
        }
    }

    @Scheduled(cron = "0 12 * * * *", zone = "Asia/Shanghai")
    public void reconcileRelatedStories() {
        try {
            HotspotRelatedStoryService.ReconcileResult result =
                    relatedStoryService.reconcile(Instant.now());
            if (result.linkedPairs() > 0) {
                log.info("Hotspot related stories linked={}", result.linkedPairs());
            }
        } catch (RuntimeException e) {
            log.warn("Hotspot related stories failed: {}", e.getMessage(), e);
        }
    }

    @Scheduled(cron = "0 50 * * * *", zone = "Asia/Shanghai")
    public void pushDiscoveryIndexNow() {
        try {
            discoveryPushService.submitIndexNow(Instant.now());
        } catch (RuntimeException e) {
            log.warn("Hotspot IndexNow push failed: {}", e.getMessage());
        }
    }

    @Scheduled(cron = "0 55 * * * *", zone = "Asia/Shanghai")
    public void pushDiscoveryBaidu() {
        try {
            discoveryPushService.submitBaiduPush(Instant.now());
        } catch (RuntimeException e) {
            log.warn("Hotspot Baidu push failed: {}", e.getMessage());
        }
    }
}
