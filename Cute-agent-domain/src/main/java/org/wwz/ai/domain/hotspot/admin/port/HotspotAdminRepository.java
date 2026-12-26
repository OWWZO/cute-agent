package org.wwz.ai.domain.hotspot.admin.port;

import org.wwz.ai.domain.hotspot.model.Budget;
import org.wwz.ai.domain.hotspot.model.Job;
import org.wwz.ai.domain.hotspot.model.Source;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 后台管理聚合仓储：信源、运行态、内容全链路、预算/通知/模型用量、评测与反馈。
 */
public interface HotspotAdminRepository {

    // ---- 信源 ----

    List<Source> searchSources(SourceFilter filter);

    long countSources(SourceFilter filter);

    SourceStats sourceStats();

    List<FetchRun> listFetchRuns(String sourceId, int limit);

    List<Map<String, Object>> listRecentArticlesBySource(String sourceId, int limit);

    long countArticlesBySource(String sourceId);

    boolean deleteSource(String sourceId);

    boolean updateSource(Source source, Instant expectedUpdatedAt);

    // ---- 运行与任务 ----

    JobStats jobStats();

    List<Job> searchJobs(JobFilter filter);

    long countJobs(JobFilter filter);

    Optional<Job> findJobById(long id);

    Optional<Job> findJobByDedupe(String queue, String dedupeKey);

    boolean retryJob(long id);

    List<JobRun> listJobRuns(String job, int limit);

    List<QueueBacklog> queueBacklog();

    GroupingWaiting groupingWaiting();

    List<LaggingSource> laggingSources(Instant before, int limit);

    CollectionHealth collectionHealth(Instant fetchOkSince);

    List<CountByKey> receiptIssues();

    List<CountByKey> deliveryIssues();

    List<ErrorGroup> errorGroups(int limit);

    List<IngestEvent> recentIngest(int limit);

    List<String> failedArticleIds(String group, int limit);

    // ---- 内容 ----

    List<ContentRow> searchContent(ContentFilter filter);

    long countContent(ContentFilter filter);

    Optional<ContentRow> findContent(String articleId);

    Map<String, Object> contentChain(String articleId);

    boolean upsertOverride(String articleId, Object fields, String visibility, String reason,
                           String updatedBy, int expectedVersion, Instant now);

    void updatePublicationSeo(String articleId, boolean indexable, Instant now);

    Optional<Long> findFactIdByPublicId(String factPublicId);

    Optional<Long> findStoryIdByPublicId(String publicId);

    // ---- 设置、预算与通知 ----

    List<Budget> listBudgets();

    List<NotifyTarget> listNotifyTargets();

    void upsertNotifyTarget(String key, String purpose, String kind, boolean enabled,
                            Instant enabledAt, String configRef, String note);

    List<ModelUsageRow> modelUsageRows(Instant since);

    // ---- 评测 ----

    long insertSelectbenchRun(String label, String split, Integer sampleSize, Long seed,
                              String promptVersion, Object models, Object summary, String importedBy);

    void insertSelectbenchResults(long runId, List<SelectBenchResult> results);

    List<SelectBenchRun> listSelectbenchRuns();

    Optional<SelectBenchRun> findSelectbenchRun(long id);

    List<SelectBenchResult> listSelectbenchResults(long runId);

    // ---- 反馈 ----

    List<FeedbackRow> searchFeedback(FeedbackFilter filter);

    long countFeedback(FeedbackFilter filter);

    Optional<FeedbackRow> findFeedback(long id);

    boolean updateFeedback(long id, String status, String kind, String note, Instant expectedUpdatedAt);

    void upsertBan(String sourceHash, String reason, String createdBy, Instant expiresAt);

    boolean deleteBan(String sourceHash);

    boolean deleteFeedback(long id);

    List<AuditRow> listAudit(String subjectPrefix, int limit);

    record SourceFilter(String q, String kind, String health, String tier,
                        String participationMode, Boolean enabled, int offset, int limit) {
    }

    record SourceStats(long total, long enabled, long degraded, long failing) {
    }

    record FetchRun(long id, String sourceId, Instant startedAt, Instant finishedAt,
                    String status, int foundCount, int newCount, String error, Object detail) {
    }

    record JobFilter(String queue, String status, int offset, int limit) {
    }

    record JobStats(long pending, long running, long succeeded, long failed, long dead) {
    }

    record JobRun(long id, String job, Instant startedAt, Instant finishedAt,
                  String status, Object detail, String error) {
    }

    record QueueBacklog(String queue, String status, long count, Instant oldestAvailableAt) {
    }

    record GroupingWaiting(long pending, long failed, Instant oldest) {
    }

    record LaggingSource(String id, String name, String health, int failCount,
                         Instant lastFetchAt, Instant lastOkAt, String lastError) {
    }

    record CollectionHealth(Instant lastDiscoveredAt, boolean fetching, boolean hasEditorialSource,
                            long enabledSources, long failingSources) {
    }

    record CountByKey(String key, long count) {
    }

    record ErrorGroup(String queue, String lastError, long count) {
    }

    record IngestEvent(long id, String client, String kind, String status,
                       Object summary, String error, Instant createdAt) {
    }

    record ContentFilter(String q, String state, Boolean selected, String visibility,
                         int offset, int limit) {
    }

    record ContentRow(String id, String title, String publicTitle, String url, String sourceId,
                      Instant discoveredAt, Instant publishedAt, String processingState,
                      String processingError, String groupingStatus, String visibility,
                      boolean selected, BigDecimal score, boolean indexable, Instant updatedAt) {
    }

    record NotifyTarget(String key, String purpose, String kind, boolean enabled,
                        Instant enabledAt, String configRef, String note, Instant updatedAt,
                        long recentDeliveries, Instant lastDeliveryAt) {
    }

    record ModelUsageRow(String model, String purpose, String status, Integer latencyMs, Object usage) {
    }

    record SelectBenchRun(long id, String label, String split, Integer sampleSize, Long seed,
                          String promptVersion, Object models, Object summary,
                          Instant createdAt, String importedBy) {
    }

    record SelectBenchResult(String model, String caseId, String title, String stratum, String gold,
                             String decision, BigDecimal score, String relevance, String category,
                             String reason, Long receiptId, String error) {
    }

    record FeedbackFilter(String status, String kind, String q, int offset, int limit) {
    }

    record FeedbackRow(long id, String content, String email, String pageUrl, String surfaceId,
                       String kind, String idea, String screenshotKey, String sourceHash,
                       String status, String note, Instant createdAt, Instant updatedAt) {
    }

    record AuditRow(long id, String actor, String action, String subject, String reason,
                    Object before, Object after, String requestId, Instant createdAt) {
    }
}
