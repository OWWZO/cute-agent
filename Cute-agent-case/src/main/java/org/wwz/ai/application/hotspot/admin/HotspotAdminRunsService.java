package org.wwz.ai.application.hotspot.admin;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.application.hotspot.job.HotspotQueues;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminPort;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository;
import org.wwz.ai.domain.hotspot.content.HotspotContentRepository;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.Job;
import org.wwz.ai.types.hotspot.enums.GroupingStatus;
import org.wwz.ai.types.hotspot.enums.ProcessingState;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 运行总览与队列后台：心跳、运行时间线、积压、失败重试和批量重排队。
 */
@Service
public class HotspotAdminRunsService {

    private static final List<String> HEARTBEAT_ROLES = List.of("api", "worker", "scheduler");
    private static final Duration HEARTBEAT_TTL = Duration.ofMinutes(5);

    private final HotspotAdminRepository adminRepository;
    private final HotspotAdminPort adminPort;
    private final HotspotAuditService auditService;
    private final HotspotContentRepository contentRepository;
    private final HotspotJobQueuePort queue;

    public HotspotAdminRunsService(HotspotAdminRepository adminRepository,
                                   HotspotAdminPort adminPort,
                                   HotspotAuditService auditService,
                                   HotspotContentRepository contentRepository,
                                   HotspotJobQueuePort queue) {
        this.adminRepository = adminRepository;
        this.adminPort = adminPort;
        this.auditService = auditService;
        this.contentRepository = contentRepository;
        this.queue = queue;
    }

    public Map<String, Object> overview() {
        Instant now = Instant.now();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("checkedAt", now);
        out.put("processes", processes(now));
        out.put("jobs", adminRepository.jobStats());
        out.put("timeline", adminRepository.listJobRuns(null, 30));
        out.put("queues", adminRepository.queueBacklog());
        List<Job> failed = new ArrayList<>(adminRepository.searchJobs(
                new HotspotAdminRepository.JobFilter(null, "failed", 0, 10)));
        failed.addAll(adminRepository.searchJobs(
                new HotspotAdminRepository.JobFilter(null, "dead", 0, 10)));
        out.put("failedJobs", failed);
        out.put("grouping", adminRepository.groupingWaiting());
        out.put("lagging", adminRepository.laggingSources(now.minus(Duration.ofHours(2)), 20));
        out.put("receipts", adminRepository.receiptIssues());
        out.put("deliveries", adminRepository.deliveryIssues());
        out.put("errors", adminRepository.errorGroups(10));
        List<Job> pending = adminRepository.searchJobs(
                new HotspotAdminRepository.JobFilter(null, "pending", 0, 200));
        out.put("retrying", pending.stream().filter(job -> job.getAttempts() > 0).count());
        out.put("ingest", adminRepository.recentIngest(10));
        return out;
    }

    public List<Map<String, Object>> workers() {
        return processes(Instant.now());
    }

    public Map<String, Object> listJobs(Map<String, String> query) {
        int page = HotspotAdminParams.page(query);
        int pageSize = HotspotAdminParams.pageSize(query);
        HotspotAdminRepository.JobFilter filter = new HotspotAdminRepository.JobFilter(
                query.get("queue"), query.get("status"), (page - 1) * pageSize, pageSize);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("page", page);
        out.put("pageSize", pageSize);
        out.put("total", adminRepository.countJobs(filter));
        out.put("rows", adminRepository.searchJobs(filter));
        out.put("stats", adminRepository.jobStats());
        return out;
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Job retry(long id, Map<String, Object> body, String actor, String requestId) {
        String reason = HotspotAdminParams.requireReason(body);
        Job job = adminRepository.findJobById(id)
                .orElseThrow(() -> new HotspotException(HotspotErrorCode.NOT_FOUND, "任务不存在：" + id));
        String status = job.getStatus() == null ? "" : job.getStatus().value();
        if (!"failed".equals(status) && !"dead".equals(status)) {
            throw new HotspotException(HotspotErrorCode.CONFLICT, "仅失败或死信任务可以重试");
        }
        if (!adminRepository.retryJob(id)) {
            throw new HotspotException(HotspotErrorCode.CONFLICT, "任务状态已变化，请刷新后重试");
        }
        Job updated = adminRepository.findJobById(id).orElse(job);
        auditService.record(actor, "job.retry", "job:" + id, reason, job, updated, requestId);
        return updated;
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> requeueFailed(Map<String, Object> body, String actor, String requestId) {
        String reason = HotspotAdminParams.requireReason(body);
        String group = HotspotAdminParams.text(body, "group");
        List<String> ids = adminRepository.failedArticleIds(group, 200);
        int requeued = 0;
        for (String articleId : ids) {
            Article article = contentRepository.findArticleById(articleId).orElse(null);
            if (article == null) {
                continue;
            }
            boolean processFailed = article.getProcessingState() == ProcessingState.FAILED;
            boolean groupFailed = article.getGroupingStatus() == GroupingStatus.FAILED;
            Article updated = Article.builder()
                    .id(article.getId())
                    .sourceId(article.getSourceId())
                    .identityKey(article.getIdentityKey())
                    .url(article.getUrl())
                    .title(article.getTitle())
                    .author(article.getAuthor())
                    .language(article.getLanguage())
                    .publishedAt(article.getPublishedAt())
                    .publishedAtClaim(article.getPublishedAtClaim())
                    .publicationTime(article.getPublicationTime())
                    .discoveredAt(article.getDiscoveredAt())
                    .sourceUpdatedAt(article.getSourceUpdatedAt())
                    .timelineAt(article.getTimelineAt())
                    .backfill(article.isBackfill())
                    .backfillReason(article.getBackfillReason())
                    .revision(article.getRevision())
                    .contentHash(article.getContentHash())
                    .excerpt(article.getExcerpt())
                    .bodyText(article.getBodyText())
                    .bodyHtml(article.getBodyHtml())
                    .bodyStatus(article.getBodyStatus())
                    .media(article.getMedia())
                    .xPost(article.getXPost())
                    .xArticle(article.getXArticle())
                    .raw(article.getRaw())
                    .cover(article.getCover())
                    .groupedAt(article.getGroupedAt())
                    .processingState(processFailed ? ProcessingState.NEW : article.getProcessingState())
                    .processingError(processFailed ? null : article.getProcessingError())
                    .processingQueuedAt(processFailed ? Instant.now() : article.getProcessingQueuedAt())
                    .processingAttempts(processFailed ? 0 : article.getProcessingAttempts())
                    .processingRetryAt(processFailed ? null : article.getProcessingRetryAt())
                    .processingAttemptTag(article.getProcessingAttemptTag())
                    .groupingStatus(groupFailed ? GroupingStatus.PENDING : article.getGroupingStatus())
                    .groupingReceiptId(article.getGroupingReceiptId())
                    .groupingError(groupFailed ? null : article.getGroupingError())
                    .selectionAddsValue(article.getSelectionAddsValue())
                    .selectionValueReason(article.getSelectionValueReason())
                    .createdAt(article.getCreatedAt())
                    .updatedAt(Instant.now())
                    .build();
            contentRepository.updateArticle(updated);
            if (processFailed) {
                queue.enqueue(HotspotQueues.CONTENT_ANALYZE, "requeue:" + articleId,
                        Map.of("articleId", articleId), 0, 3, Instant.now());
            }
            if (groupFailed) {
                queue.enqueue(HotspotQueues.EVENTS_GROUP, "requeue:" + articleId,
                        Map.of("articleId", articleId), 0, 3, Instant.now());
            }
            requeued++;
        }
        auditService.record(actor, "jobs.requeue-failed", "jobs:failed", reason,
                Map.of("group", group == null ? "" : group), Map.of("requeued", requeued), requestId);
        return Map.of("requeued", requeued);
    }

    private List<Map<String, Object>> processes(Instant now) {
        List<Map<String, Object>> processes = new ArrayList<>();
        for (String role : HEARTBEAT_ROLES) {
            Instant last = adminPort.findSetting("heartbeat." + role)
                    .map(value -> parseInstant(String.valueOf(value)))
                    .orElse(null);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("role", role);
            row.put("host", "local");
            row.put("pid", ProcessHandle.current().pid());
            row.put("version", "1.0.0");
            row.put("lastHeartbeat", last);
            row.put("alive", last != null && Duration.between(last, now).abs().compareTo(HEARTBEAT_TTL) <= 0);
            processes.add(row);
        }
        return processes;
    }

    private static Instant parseInstant(String raw) {
        try {
            String value = raw.replace("\"", "");
            return Instant.parse(value);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
