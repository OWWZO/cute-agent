package org.wwz.ai.application.hotspot.admin;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.application.hotspot.job.HotspotQueues;
import org.wwz.ai.application.hotspot.publication.HotspotPublicationService;
import org.wwz.ai.application.hotspot.reports.HotspotReportClassificationCorrector;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository;
import org.wwz.ai.domain.hotspot.content.HotspotContentRepository;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.EditorialOverride;
import org.wwz.ai.domain.hotspot.model.Job;
import org.wwz.ai.domain.hotspot.model.Publication;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;
import org.wwz.ai.types.hotspot.enums.BodyStatus;
import org.wwz.ai.types.hotspot.enums.GroupingStatus;
import org.wwz.ai.types.hotspot.enums.ProcessingState;
import org.wwz.ai.types.hotspot.enums.Visibility;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 内容诊断与人工纠正：全链路、人工字段覆盖、可见性、SEO 与幂等重跑。
 */
@Service
public class HotspotAdminContentService {

    private static final Set<String> EDITABLE_FIELDS = Set.of(
            "title", "summary", "reason", "category", "tags", "score",
            "selected", "silent", "suppressOriginal");
    private static final Set<String> RERUN_STEPS = Set.of(
            "extract", "analyze", "group", "presentation");

    private final HotspotAdminRepository adminRepository;
    private final HotspotContentRepository contentRepository;
    private final HotspotPublicationRepository publicationRepository;
    private final HotspotPublicationService publicationService;
    private final HotspotAuditService auditService;
    private final HotspotJobQueuePort queue;
    private HotspotReportClassificationCorrector reportClassificationCorrector;

    public HotspotAdminContentService(HotspotAdminRepository adminRepository,
                                      HotspotContentRepository contentRepository,
                                      HotspotPublicationRepository publicationRepository,
                                      HotspotPublicationService publicationService,
                                      HotspotAuditService auditService,
                                      HotspotJobQueuePort queue) {
        this.adminRepository = adminRepository;
        this.contentRepository = contentRepository;
        this.publicationRepository = publicationRepository;
        this.publicationService = publicationService;
        this.auditService = auditService;
        this.queue = queue;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setReportClassificationCorrector(
            HotspotReportClassificationCorrector reportClassificationCorrector) {
        this.reportClassificationCorrector = reportClassificationCorrector;
    }

    public Map<String, Object> search(Map<String, String> query) {
        int page = HotspotAdminParams.page(query);
        int pageSize = HotspotAdminParams.pageSize(query);
        String selectedRaw = query.get("selected");
        Boolean selected = selectedRaw == null || selectedRaw.isBlank()
                ? null : Boolean.parseBoolean(selectedRaw);
        HotspotAdminRepository.ContentFilter filter = new HotspotAdminRepository.ContentFilter(
                query.get("q"), query.get("state"), selected, query.get("visibility"),
                (page - 1) * pageSize, pageSize);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("page", page);
        out.put("pageSize", pageSize);
        out.put("total", adminRepository.countContent(filter));
        out.put("rows", adminRepository.searchContent(filter));
        return out;
    }

    public Map<String, Object> chain(String articleId) {
        if (adminRepository.findContent(articleId).isEmpty()) {
            throw new HotspotException(HotspotErrorCode.NOT_FOUND, "资料不存在：" + articleId);
        }
        return adminRepository.contentChain(articleId);
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> override(String articleId, Map<String, Object> body,
                                        String actor, String requestId) {
        Article article = lockArticle(articleId);
        String reason = HotspotAdminParams.requireReason(body);
        int expectedVersion = HotspotAdminParams.integer(body, "version", -1);
        if (expectedVersion < 0) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "version 不能为空");
        }
        EditorialOverride existing = publicationRepository.findOverride(articleId).orElse(null);
        int currentVersion = existing == null ? 0 : existing.getVersion();
        if (expectedVersion != currentVersion) {
            throw new HotspotException(HotspotErrorCode.VERSION_CONFLICT, "人工覆盖已被修改，请刷新后重试");
        }
        JSONObject fields = existingFields(existing);
        Set<String> changedFields = new LinkedHashSet<>();
        Object rawFields = body.get("fields");
        if (rawFields != null) {
            if (!(rawFields instanceof Map<?, ?> incoming)) {
                throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "fields 必须是对象");
            }
            for (Map.Entry<?, ?> entry : incoming.entrySet()) {
                String key = String.valueOf(entry.getKey());
                if (!EDITABLE_FIELDS.contains(key)) {
                    throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "不允许覆盖字段：" + key);
                }
                validateField(key, entry.getValue());
                changedFields.add(key);
                if (entry.getValue() == null) {
                    fields.put(key, null);
                } else {
                    fields.put(key, entry.getValue());
                }
            }
        }
        Object rawClear = body.get("clear");
        if (rawClear != null) {
            if (!(rawClear instanceof List<?> clearList)) {
                throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "clear 必须是数组");
            }
            for (Object item : clearList) {
                String key = String.valueOf(item);
                if (!EDITABLE_FIELDS.contains(key)) {
                    throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "不允许清除字段：" + key);
                }
                changedFields.add(key);
                fields.remove(key);
            }
        }
        Publication before = publicationRepository.findPublication(articleId).orElse(null);
        String visibility = existing == null || existing.getVisibility() == null
                ? null : existing.getVisibility().value();
        boolean saved = adminRepository.upsertOverride(articleId, fields, visibility, reason,
                actor, currentVersion, Instant.now());
        if (!saved) {
            throw new HotspotException(HotspotErrorCode.VERSION_CONFLICT, "人工覆盖已被修改，请刷新后重试");
        }
        Publication after = publicationService.rebuild(articleId);
        boolean projectionChanged = before == null
                ? after != null : after != null && before.getRevision() != after.getRevision();
        if (projectionChanged && reportClassificationCorrector != null
                && (changedFields.contains("category") || changedFields.contains("tags"))) {
            reportClassificationCorrector.correct(articleId, reason);
        }
        if (projectionChanged && changedFields.stream()
                .anyMatch(key -> !"category".equals(key) && !"tags".equals(key))) {
            enqueueDigest(after);
        }
        EditorialOverride updated = publicationRepository.findOverride(articleId).orElse(null);
        auditService.record(actor, "article.override", "article:" + articleId, reason,
                existing, updated, requestId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("override", updated);
        out.put("publication", publicationRepository.findPublication(articleId).orElse(null));
        out.put("article", article.getId());
        return out;
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> visibility(String articleId, Map<String, Object> body,
                                          String actor, String requestId) {
        lockArticle(articleId);
        String reason = HotspotAdminParams.requireReason(body);
        Visibility visibility = parseVisibility(HotspotAdminParams.requireText(body, "visibility"));
        int expectedVersion = HotspotAdminParams.integer(body, "version", -1);
        if (expectedVersion < 0) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "version 不能为空");
        }
        EditorialOverride existing = publicationRepository.findOverride(articleId).orElse(null);
        int currentVersion = existing == null ? 0 : existing.getVersion();
        if (expectedVersion != currentVersion) {
            throw new HotspotException(HotspotErrorCode.VERSION_CONFLICT, "可见性已被修改，请刷新后重试");
        }
        JSONObject fields = existingFields(existing);
        Visibility previousVisibility = existing == null ? null : existing.getVisibility();
        boolean saved = adminRepository.upsertOverride(articleId, fields, visibility.value(), reason,
                actor, currentVersion, Instant.now());
        if (!saved) {
            throw new HotspotException(HotspotErrorCode.VERSION_CONFLICT, "可见性已被修改，请刷新后重试");
        }
        Publication before = publicationRepository.findPublication(articleId).orElse(null);
        Publication after = publicationService.rebuild(articleId);
        Visibility effectivePrevious = previousVisibility == null ? Visibility.PUBLIC : previousVisibility;
        boolean changed = (before == null ? after != null : after != null
                && before.getRevision() != after.getRevision()) || effectivePrevious != visibility;
        if (changed) {
            enqueueDigest(after);
        }
        EditorialOverride updated = publicationRepository.findOverride(articleId).orElse(null);
        auditService.record(actor, "article.visibility", "article:" + articleId, reason,
                existing, updated, requestId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("override", updated);
        out.put("publication", publicationRepository.findPublication(articleId).orElse(null));
        return out;
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> seo(String articleId, Map<String, Object> body,
                                   String actor, String requestId) {
        lockArticle(articleId);
        String reason = HotspotAdminParams.requireReason(body);
        Boolean indexed = HotspotAdminParams.bool(body, "indexed");
        if (indexed == null) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "indexed 不能为空");
        }
        if (publicationRepository.findPublication(articleId).isEmpty()) {
            throw new HotspotException(HotspotErrorCode.NOT_FOUND, "资料尚未发布，无法设置 SEO");
        }
        Instant now = Instant.now();
        adminRepository.updatePublicationSeo(articleId, indexed, now);
        Publication publication = publicationService.rebuild(articleId);
        auditService.record(actor, "article.seo", "article:" + articleId, reason,
                null, Map.of("indexed", indexed), requestId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("indexed", indexed);
        out.put("publication", publication);
        return out;
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> rerun(String articleId, Map<String, Object> body,
                                     String actor, String requestId) {
        Article article = requireArticle(articleId);
        String reason = HotspotAdminParams.requireReason(body);
        String step = HotspotAdminParams.requireText(body, "step").toLowerCase();
        if (!RERUN_STEPS.contains(step)) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "未知重跑步骤：" + step);
        }
        String idempotencyKey = HotspotAdminParams.text(body, "requestId", requestId);
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            idempotencyKey = requestId;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("step", step);
        out.put("articleId", articleId);
        if ("presentation".equals(step)) {
            publicationService.rebuild(articleId);
            out.put("applied", true);
            auditService.record(actor, "article.rerun", "article:" + articleId, reason,
                    Map.of("step", step), Map.of("applied", true), requestId);
            return out;
        }
        String queueName;
        String dedupeKey = "rerun:" + step + ":" + articleId + ":" + idempotencyKey;
        Map<String, Object> payload = Map.of("articleId", articleId);
        if ("extract".equals(step)) {
            queueName = HotspotQueues.CONTENT_EXTRACT_BODY;
        } else if ("analyze".equals(step)) {
            queueName = HotspotQueues.CONTENT_ANALYZE;
        } else {
            queueName = HotspotQueues.EVENTS_GROUP;
        }
        Job existing = adminRepository.findJobByDedupe(queueName, dedupeKey).orElse(null);
        if (existing != null) {
            out.put("jobId", existing.getId());
            out.put("status", existing.getStatus().value());
            out.put("reused", true);
            return out;
        }
        if ("extract".equals(step)) {
            contentRepository.updateArticle(copy(article).bodyStatus(BodyStatus.PENDING).build());
        } else if ("analyze".equals(step)) {
            contentRepository.updateArticle(copy(article)
                    .processingState(ProcessingState.NEW)
                    .processingError(null)
                    .processingAttempts(0)
                    .processingRetryAt(null)
                    .processingQueuedAt(Instant.now())
                    .build());
        } else {
            contentRepository.updateArticle(copy(article)
                    .groupingStatus(GroupingStatus.PENDING)
                    .groupingError(null)
                    .build());
        }
        queue.enqueue(queueName, dedupeKey, payload, 2, 3, Instant.now());
        Job job = adminRepository.findJobByDedupe(queueName, dedupeKey).orElse(null);
        out.put("jobId", job == null ? null : job.getId());
        out.put("status", job == null ? null : job.getStatus().value());
        out.put("reused", false);
        auditService.record(actor, "article.rerun", "article:" + articleId, reason,
                Map.of("step", step), Map.of("queue", queueName,
                        "jobId", job == null ? -1 : job.getId()), requestId);
        return out;
    }

    private Article requireArticle(String articleId) {
        return contentRepository.findArticleById(articleId)
                .orElseThrow(() -> new HotspotException(HotspotErrorCode.NOT_FOUND, "资料不存在：" + articleId));
    }

    private Article lockArticle(String articleId) {
        return publicationRepository.findArticleForUpdate(articleId)
                .orElseThrow(() -> new HotspotException(HotspotErrorCode.NOT_FOUND, "资料不存在：" + articleId));
    }

    private static JSONObject existingFields(EditorialOverride override) {
        if (override == null || override.getFields() == null) {
            return new JSONObject();
        }
        Object fields = override.getFields();
        if (fields instanceof JSONObject json) {
            return new JSONObject(json);
        }
        if (fields instanceof Map<?, ?> map) {
            JSONObject object = new JSONObject();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                object.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            return object;
        }
        return JSON.parseObject(String.valueOf(fields));
    }

    private static void validateField(String key, Object value) {
        if (value == null) {
            if (!"score".equals(key)) {
                throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, key + " 不能为空");
            }
            return;
        }
        switch (key) {
            case "title", "summary", "reason", "category" -> {
                if (!(value instanceof String)) {
                    throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, key + " 必须是字符串");
                }
                String text = (String) value;
                int max = switch (key) {
                    case "title" -> 300;
                    case "summary" -> 2000;
                    case "reason" -> 1000;
                    default -> Integer.MAX_VALUE;
                };
                if ("title".equals(key) && text.isBlank()) {
                    throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "title 不能为空");
                }
                if (text.length() > max) {
                    throw new HotspotException(HotspotErrorCode.INVALID_REQUEST,
                            key + " 最多 " + max + " 字");
                }
            }
            case "tags" -> {
                if (!(value instanceof List<?> list)
                        || list.size() > 20
                        || list.stream().anyMatch(item -> !(item instanceof String)
                                || ((String) item).length() > 60)) {
                    throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "tags 必须是字符串数组");
                }
            }
            case "score" -> {
                if (!(value instanceof Number number) || number.doubleValue() < 0
                        || number.doubleValue() > 100) {
                    throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "score 必须是 0~100 的数字");
                }
            }
            case "selected", "silent", "suppressOriginal" -> {
                if (!(value instanceof Boolean)) {
                    throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, key + " 必须是布尔值");
                }
            }
            default -> throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "不允许覆盖字段：" + key);
        }
    }

    private static Visibility parseVisibility(String raw) {
        for (Visibility visibility : Visibility.values()) {
            if (visibility.value().equalsIgnoreCase(raw) || visibility.name().equalsIgnoreCase(raw)) {
                return visibility;
            }
        }
        throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "未知可见性：" + raw);
    }

    private void enqueueDigest(Publication publication) {
        if (queue == null || publication == null || publication.getStoryId() == null) {
            return;
        }
        long storyId = publication.getStoryId();
        queue.enqueue(HotspotQueues.EVENTS_DIGEST, "story:" + storyId,
                Map.of("storyId", storyId), 0, 5, Instant.now());
    }

    private static Article.ArticleBuilder copy(Article article) {
        return Article.builder()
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
                .processingState(article.getProcessingState())
                .processingError(article.getProcessingError())
                .processingQueuedAt(article.getProcessingQueuedAt())
                .processingAttempts(article.getProcessingAttempts())
                .processingRetryAt(article.getProcessingRetryAt())
                .processingAttemptTag(article.getProcessingAttemptTag())
                .groupingStatus(article.getGroupingStatus())
                .groupingReceiptId(article.getGroupingReceiptId())
                .groupingError(article.getGroupingError())
                .selectionAddsValue(article.getSelectionAddsValue())
                .selectionValueReason(article.getSelectionValueReason())
                .createdAt(article.getCreatedAt())
                .updatedAt(Instant.now());
    }
}
