package org.wwz.ai.config.hotspot;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.wwz.ai.application.hotspot.collect.HotspotSourceCollectService;
import org.wwz.ai.application.hotspot.content.HotspotArticleUpsertService;
import org.wwz.ai.application.hotspot.content.HotspotEnglishCopyService;
import org.wwz.ai.application.hotspot.content.HotspotTranslationService;
import org.wwz.ai.application.hotspot.feedback.HotspotFeedbackForwardService;
import org.wwz.ai.application.hotspot.events.HotspotRelatedStoryService;
import org.wwz.ai.application.hotspot.events.HotspotHeatService;
import org.wwz.ai.application.hotspot.events.HotspotHotRankingService;
import org.wwz.ai.application.hotspot.job.HotspotQueues;
import org.wwz.ai.application.hotspot.notify.HotspotReportNotifyService;
import org.wwz.ai.application.hotspot.operations.HotspotDiscoveryPushService;
import org.wwz.ai.application.hotspot.operations.HotspotOpsDigestService;
import org.wwz.ai.application.hotspot.operations.HotspotPrerenderJob;
import org.wwz.ai.application.hotspot.operations.HotspotSourceHealthReportService;
import org.wwz.ai.application.hotspot.operations.HotspotXAccountRenameService;
import org.wwz.ai.application.hotspot.publication.HotspotPublicationService;
import org.wwz.ai.application.hotspot.reports.HotspotReportScheduler;
import org.wwz.ai.domain.hotspot.content.HotspotContentRepository;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.operations.port.SchedulerJobRunPort;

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
    private final HotspotTranslationService translationService;
    private final HotspotArticleUpsertService articleUpsertService;
    private final HotspotReportNotifyService reportNotifyService;
    private final HotspotOpsDigestService opsDigestService;
    private final HotspotFeedbackForwardService feedbackForwardService;
    private final HotspotSourceHealthReportService sourceHealthReportService;
    private final HotspotXAccountRenameService xAccountRenameService;
    private final HotspotEnglishCopyService englishCopyService;
    private SchedulerJobRunPort jobRunPort;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setJobRunPort(SchedulerJobRunPort jobRunPort) {
        this.jobRunPort = jobRunPort;
    }

    public HotspotWorkerSchedule(HotspotSourceCollectService sourceCollectService,
                                 HotspotHeatService heatService,
                                 HotspotHotRankingService hotRankingService,
                                 HotspotReportScheduler reportScheduler,
                                 HotspotPrerenderJob prerenderJob,
                                 HotspotContentRepository contentRepository,
                                 HotspotJobQueuePort queue,
                                 HotspotPublicationService publicationService,
                                 HotspotRelatedStoryService relatedStoryService,
                                 HotspotDiscoveryPushService discoveryPushService,
                                 HotspotTranslationService translationService,
                                 HotspotArticleUpsertService articleUpsertService,
                                 HotspotReportNotifyService reportNotifyService,
                                 HotspotOpsDigestService opsDigestService,
                                 HotspotFeedbackForwardService feedbackForwardService,
                                 HotspotSourceHealthReportService sourceHealthReportService,
                                 HotspotXAccountRenameService xAccountRenameService,
                                 HotspotEnglishCopyService englishCopyService) {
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
        this.translationService = translationService;
        this.articleUpsertService = articleUpsertService;
        this.reportNotifyService = reportNotifyService;
        this.opsDigestService = opsDigestService;
        this.feedbackForwardService = feedbackForwardService;
        this.sourceHealthReportService = sourceHealthReportService;
        this.xAccountRenameService = xAccountRenameService;
        this.englishCopyService = englishCopyService;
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

    @Scheduled(cron = "0 25 4 * * *", zone = "Asia/Shanghai")
    public void adaptSourceIntervals() {
        try {
            int updated = sourceCollectService.adaptIntervals(Instant.now());
            if (updated > 0) {
                log.info("Hotspot source intervals adapted={}", updated);
            }
        } catch (RuntimeException e) {
            log.warn("Hotspot source interval adaptation failed: {}", e.getMessage(), e);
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
        Instant startedAt = Instant.now();
        try {
            HotspotReportScheduler.DueResult result = reportScheduler.runScheduled(Instant.now());
            if (!result.getGenerated().isEmpty() || !result.getFailed().isEmpty()) {
                log.info("Hotspot reports generated={}, failed={}",
                        result.getGenerated(), result.getFailed());
            }
            recordJobRun(result.getFailed().isEmpty() ? "completed" : "failed", startedAt,
                    "{\"generated\":" + jsonArray(result.getGenerated())
                            + ",\"failed\":" + jsonArray(result.getFailed()) + "}", null);
        } catch (RuntimeException e) {
            log.warn("Hotspot report schedule failed: {}", e.getMessage(), e);
            recordJobRun("failed", startedAt, "{}", e.getMessage());
        }
    }

    private void recordJobRun(String status, Instant startedAt, String detail, String error) {
        if (jobRunPort == null) {
            return;
        }
        try {
            jobRunPort.record("report_compose", status, startedAt, Instant.now(), detail, error);
        } catch (RuntimeException e) {
            log.warn("record report_compose job run failed: {}", e.getMessage());
        }
    }

    private static String jsonArray(List<String> values) {
        StringBuilder out = new StringBuilder("[");
        for (String value : values) {
            if (out.length() > 1) {
                out.append(',');
            }
            out.append('"').append(value.replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
        }
        return out.append(']').toString();
    }

    @Scheduled(cron = "0 */5 * * * *", zone = "Asia/Shanghai")
    public void pushDueReports() {
        try {
            Map<String, String> pushed = reportNotifyService.pushDue(Instant.now());
            if (!pushed.isEmpty()) {
                log.info("Hotspot reports pushed={}", pushed);
            }
        } catch (RuntimeException e) {
            log.warn("Hotspot report push failed: {}", e.getMessage(), e);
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
                // dedupe key 必须与正常入队一致，否则 sweep 会造出重复归组任务。
                String dedupeKey = pending.signal()
                        ? "article:" + articleId + ":" + pending.revision() + ":group-signal"
                        : "group:" + articleId + ":" + pending.revision();
                queue.enqueue(pending.signal() ? HotspotQueues.EVENTS_GROUP_SIGNAL
                                : HotspotQueues.EVENTS_GROUP,
                        dedupeKey, payload, 0, 5, now);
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
            int reprocessed = 0;
            List<String> unprocessed = contentRepository.listUnprocessedIds(
                    now.minus(Duration.ofMinutes(3)), now,
                    now.minus(Duration.ofMinutes(30)), 500);
            for (String articleId : unprocessed) {
                Article article = contentRepository.findArticleById(articleId).orElse(null);
                if (article == null) {
                    continue;
                }
                articleUpsertService.requeue(article);
                reprocessed++;
            }
            if (enqueued > 0 || published > 0 || reprocessed > 0) {
                log.info("Hotspot sweep groupingEnqueued={}, published={}, processingRequeued={}",
                        enqueued, published, reprocessed);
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

    /**
     * 为已精选的非中文报道补全中文正文翻译；失败按翻译服务的 3 次上限重试。
     */
    @Scheduled(cron = "0 */5 * * * *", zone = "Asia/Shanghai")
    public void translatePending() {
        try {
            Instant now = Instant.now();
            int translated = 0;
            for (String articleId : contentRepository.listSelectedArticleIdsNeedingTranslation(20)) {
                Article article = contentRepository.findArticleById(articleId).orElse(null);
                if (article == null) {
                    continue;
                }
                HotspotTranslationService.Result result = translationService.translate(article);
                if (result != null && result.bodyHtml() != null) {
                    translated++;
                }
            }
            int quotes = translationService.translatePendingQuotes(now, 30);
            if (translated > 0 || quotes > 0) {
                log.info("Hotspot translations stored={}, quotes={}", translated, quotes);
            }
        } catch (RuntimeException e) {
            log.warn("Hotspot translation sweep failed: {}", e.getMessage(), e);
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

    @Scheduled(cron = "0 0 9 * * *", zone = "Asia/Shanghai")
    public void sendOpsDigest() {
        try {
            HotspotOpsDigestService.DigestResult result = opsDigestService.run(Instant.now());
            if (result.items() > 0) {
                log.info("Hotspot ops digest items={}, sent={}", result.items(), result.sent());
            }
        } catch (RuntimeException e) {
            log.warn("Hotspot ops digest failed: {}", e.getMessage(), e);
        }
    }

    @Scheduled(cron = "0 */10 * * * *", zone = "Asia/Shanghai")
    public void forwardPendingFeedback() {
        try {
            HotspotFeedbackForwardService.ForwardResult result =
                    feedbackForwardService.forwardPending(Instant.now());
            if (result.sent() > 0 || result.failed() > 0) {
                log.info("Hotspot feedback forwarded={}, failed={}", result.sent(), result.failed());
            }
        } catch (RuntimeException e) {
            log.warn("Hotspot feedback forward failed: {}", e.getMessage(), e);
        }
    }

    @Scheduled(cron = "0 0 9 * * MON", zone = "Asia/Shanghai")
    public void sendSourceHealthWeekly() {
        try {
            HotspotSourceHealthReportService.ReportResult result =
                    sourceHealthReportService.run(Instant.now());
            log.info("Hotspot source health report failing={}, sent={}",
                    result.failing(), result.sent());
        } catch (RuntimeException e) {
            log.warn("Hotspot source health report failed: {}", e.getMessage(), e);
        }
    }

    @Scheduled(cron = "0 55 4 * * MON", zone = "Asia/Shanghai")
    public void syncXAccountRenames() {
        try {
            HotspotXAccountRenameService.RenameResult result =
                    xAccountRenameService.run(Instant.now());
            if (!result.renamed().isEmpty()) {
                log.info("Hotspot X renames checked={}, renamed={}",
                        result.checked(), result.renamed().size());
            }
        } catch (RuntimeException e) {
            log.warn("Hotspot X rename sync failed: {}", e.getMessage(), e);
        }
    }

    @Scheduled(cron = "0 2/5 * * * *", zone = "Asia/Shanghai")
    public void translateEnglishCopy() {
        try {
            int saved = englishCopyService.translatePending(60);
            if (saved > 0) {
                log.info("Hotspot English copy saved={}", saved);
            }
        } catch (RuntimeException e) {
            log.warn("Hotspot English copy translation failed: {}", e.getMessage(), e);
        }
    }
}
