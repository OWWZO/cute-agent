package org.wwz.ai.application.hotspot.operations;

import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminPort;
import org.wwz.ai.domain.hotspot.operations.HotspotRetentionRepository;
import org.wwz.ai.domain.hotspot.operations.port.SchedulerJobRunPort;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 每日保留策略清理：按 data-model.md 第 6 节清理历史数据与派生缓存。
 */
@Slf4j
@Service
public class HotspotCleanupService {

    public static final String LAST_KEY = "cleanup.last";
    public static final int JOB_NORMAL_DAYS = 30;
    public static final int JOB_FAILED_DAYS = 90;
    public static final int FETCH_DAYS = 30;
    public static final int INGEST_DAYS = 90;
    public static final int HEAT_DAYS = 30;
    public static final int GROUPING_DAYS = 90;
    public static final int EMBEDDING_DAYS = 65;
    public static final int DELIVERY_PAYLOAD_DAYS = 60;
    public static final int RECEIPT_DAYS = 30;
    public static final int RECEIPT_COLLECTION_DAYS = 3;
    public static final int FEEDBACK_SCREENSHOT_DAYS = 8;
    public static final int DERIVED_CACHE_DAYS = 7;
    public static final long DERIVED_CACHE_MAX_BYTES = 4L * 1024 * 1024 * 1024;

    private SchedulerJobRunPort jobRunPort;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setJobRunPort(SchedulerJobRunPort jobRunPort) {
        this.jobRunPort = jobRunPort;
    }

    private final HotspotRetentionRepository repository;
    private final HotspotAdminPort adminPort;
    private final HotspotProperties properties;

    public HotspotCleanupService(HotspotRetentionRepository repository,
                                 HotspotAdminPort adminPort,
                                 HotspotProperties properties) {
        this.repository = repository;
        this.adminPort = adminPort;
        this.properties = properties;
    }

    @Scheduled(cron = "${hotspot.cleanup.cron:0 15 3 * * *}")
    public void scheduledCleanup() {
        Instant startedAt = Instant.now();
        try {
            Map<String, Integer> result = cleanup();
            log.info("Hotspot daily cleanup finished: {}", result);
            recordJobRun("completed", startedAt, result, null);
        } catch (RuntimeException e) {
            log.error("Hotspot daily cleanup failed: {}", e.getMessage(), e);
            recordJobRun("failed", startedAt, null, e.getMessage());
        }
    }

    private void recordJobRun(String status, Instant startedAt,
                              Map<String, Integer> result, String error) {
        if (jobRunPort == null) {
            return;
        }
        try {
            StringBuilder detail = new StringBuilder("{");
            if (result != null) {
                result.forEach((key, value) -> {
                    if (detail.length() > 1) {
                        detail.append(',');
                    }
                    detail.append('"').append(key).append("\":").append(value);
                });
            }
            detail.append('}');
            jobRunPort.record("hotspot_cleanup", status, startedAt, Instant.now(),
                    detail.toString(), error);
        } catch (RuntimeException e) {
            log.warn("record hotspot_cleanup job run failed: {}", e.getMessage());
        }
    }

    public Map<String, Integer> cleanup() {
        return cleanup(Instant.now());
    }

    public Map<String, Integer> cleanup(Instant now) {
        Path mediaDir = Path.of(properties.getMedia().getCacheDir());
        Map<String, Integer> result = new LinkedHashMap<>();
        result.put("deletedJobRuns", repository.deleteJobRuns(
                now.minus(Duration.ofDays(JOB_NORMAL_DAYS)),
                now.minus(Duration.ofDays(JOB_FAILED_DAYS))));
        result.put("deletedFetchRuns", repository.deleteFetchRuns(
                now.minus(Duration.ofDays(FETCH_DAYS))));
        result.put("deletedIngestEvents", repository.deleteIngestEvents(
                now.minus(Duration.ofDays(INGEST_DAYS))));
        result.put("deletedStoryHeat", repository.deleteStoryHeat(
                now.minus(Duration.ofDays(HEAT_DAYS))));
        result.put("deletedGroupingDecisions", repository.deleteGroupingDecisions(
                now.minus(Duration.ofDays(GROUPING_DAYS))));
        result.put("deletedEmbeddings", repository.deleteEmbeddings(
                now.minus(Duration.ofDays(EMBEDDING_DAYS))));
        result.put("compactedDeliveryPayloads", repository.compactDeliveryPayloads(
                now.minus(Duration.ofDays(DELIVERY_PAYLOAD_DAYS))));
        result.put("deletedDeliveryLeases", repository.deleteExpiredDeliveryLeases(now));
        result.put("deletedFeedbackBans", repository.deleteExpiredFeedbackBans(now));
        result.put("deletedFeedbackStates", repository.deleteExpiredFeedbackSubmissionStates(now));
        result.put("deletedMediaRevocations", repository.deleteExpiredMediaRevocations(now));
        result.put("compactedReceiptResponses", repository.compactReceiptResponses(
                now.minus(Duration.ofDays(RECEIPT_DAYS)),
                now.minus(Duration.ofDays(RECEIPT_COLLECTION_DAYS))));
        result.put("prunedDerivedCache", repository.pruneDerivedCache(
                List.of(mediaDir, mediaDir.resolve("og")),
                now.minus(Duration.ofDays(DERIVED_CACHE_DAYS)), DERIVED_CACHE_MAX_BYTES));
        result.put("prunedFeedbackScreenshots", repository.pruneFeedbackScreenshots(
                now.minus(Duration.ofDays(FEEDBACK_SCREENSHOT_DAYS)),
                mediaDir.resolve("feedback")));
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("at", now.toString());
        summary.put("result", result);
        adminPort.saveSetting(LAST_KEY, summary, "cleanup");
        return result;
    }
}
