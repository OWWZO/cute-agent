package org.wwz.ai.config.hotspot;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.wwz.ai.application.hotspot.collect.HotspotSourceCollectService;
import org.wwz.ai.application.hotspot.events.HotspotHeatService;
import org.wwz.ai.application.hotspot.events.HotspotHotRankingService;
import org.wwz.ai.application.hotspot.operations.HotspotPrerenderJob;
import org.wwz.ai.application.hotspot.reports.HotspotReportScheduler;

import java.time.Instant;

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

    public HotspotWorkerSchedule(HotspotSourceCollectService sourceCollectService,
                                 HotspotHeatService heatService,
                                 HotspotHotRankingService hotRankingService,
                                 HotspotReportScheduler reportScheduler,
                                 HotspotPrerenderJob prerenderJob) {
        this.sourceCollectService = sourceCollectService;
        this.heatService = heatService;
        this.hotRankingService = hotRankingService;
        this.reportScheduler = reportScheduler;
        this.prerenderJob = prerenderJob;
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
}
