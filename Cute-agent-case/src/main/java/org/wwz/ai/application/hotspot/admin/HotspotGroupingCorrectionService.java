package org.wwz.ai.application.hotspot.admin;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.application.hotspot.job.HotspotQueues;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository;
import org.wwz.ai.domain.hotspot.content.HotspotContentRepository;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.FactArticleRecord;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.FactRecord;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.Job;
import org.wwz.ai.domain.hotspot.model.Story;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;
import org.wwz.ai.types.hotspot.enums.GroupingStatus;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 人工归组纠正：保持独立、人工移动、显式重分组、事件合并与综述重写。
 */
@Service
public class HotspotGroupingCorrectionService {

    private final HotspotAdminRepository adminRepository;
    private final HotspotEventRepository eventRepository;
    private final HotspotContentRepository contentRepository;
    private final HotspotPublicationRepository publicationRepository;
    private final HotspotAuditService auditService;
    private final HotspotJobQueuePort queue;

    public HotspotGroupingCorrectionService(HotspotAdminRepository adminRepository,
                                            HotspotEventRepository eventRepository,
                                            HotspotContentRepository contentRepository,
                                            HotspotPublicationRepository publicationRepository,
                                            HotspotAuditService auditService,
                                            HotspotJobQueuePort queue) {
        this.adminRepository = adminRepository;
        this.eventRepository = eventRepository;
        this.contentRepository = contentRepository;
        this.publicationRepository = publicationRepository;
        this.auditService = auditService;
        this.queue = queue;
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> detach(String articleId, Map<String, Object> body,
                                      String actor, String requestId) {
        requireArticle(articleId);
        String reason = HotspotAdminParams.requireReason(body);
        eventRepository.saveGroupingOverride(articleId, "standalone", reason, actor);
        for (FactArticleRecord membership : eventRepository.listFactArticlesByArticle(articleId)) {
            eventRepository.deleteFactArticle(membership.factId(), articleId);
        }
        eventRepository.deleteStorySignalsByArticle(articleId);
        eventRepository.updatePublicationGrouping(articleId, null, null);
        bumpCaches();
        auditService.record(actor, "article.grouping.detach", "article:" + articleId, reason,
                null, Map.of("mode", "standalone"), requestId);
        return Map.of("articleId", articleId, "mode", "standalone");
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> move(String articleId, Map<String, Object> body,
                                    String actor, String requestId) {
        requireArticle(articleId);
        String reason = HotspotAdminParams.requireReason(body);
        String factPublicId = HotspotAdminParams.requireText(body, "factPublicId");
        long factId = adminRepository.findFactIdByPublicId(factPublicId)
                .orElseThrow(() -> new HotspotException(HotspotErrorCode.NOT_FOUND,
                        "事实不存在：" + factPublicId));
        FactRecord fact = eventRepository.findFact(factId)
                .orElseThrow(() -> new HotspotException(HotspotErrorCode.NOT_FOUND,
                        "事实不存在：" + factPublicId));
        eventRepository.deleteAutomaticMembership(articleId);
        eventRepository.insertFactArticle(new FactArticleRecord(
                factId, articleId, "primary", Map.of("manual", true, "reason", reason),
                true, Instant.now()));
        eventRepository.updatePublicationGrouping(articleId, factId, fact.storyId());
        bumpCaches();
        auditService.record(actor, "article.grouping.move", "article:" + articleId, reason,
                null, Map.of("factPublicId", factPublicId, "factId", factId,
                        "storyId", fact.storyId() == null ? -1 : fact.storyId()), requestId);
        return Map.of("articleId", articleId, "factId", factId,
                "storyId", fact.storyId() == null ? 0 : fact.storyId());
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> regroup(String articleId, Map<String, Object> body,
                                       String actor, String requestId) {
        Article article = requireArticle(articleId);
        String reason = HotspotAdminParams.requireReason(body);
        String idempotencyKey = HotspotAdminParams.text(body, "requestId", requestId);
        String dedupeKey = "regroup:" + articleId + ":" + idempotencyKey;
        Job existing = adminRepository.findJobByDedupe(HotspotQueues.EVENTS_GROUP, dedupeKey)
                .orElse(null);
        if (existing != null) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("articleId", articleId);
            out.put("jobId", existing.getId());
            out.put("status", existing.getStatus().value());
            out.put("reused", true);
            return out;
        }
        eventRepository.deleteGroupingOverride(articleId);
        eventRepository.deleteAutomaticMembership(articleId);
        contentRepository.updateArticle(withGrouping(article, GroupingStatus.PENDING, null));
        queue.enqueue(HotspotQueues.EVENTS_GROUP, dedupeKey, Map.of("articleId", articleId),
                2, 3, Instant.now());
        Job job = adminRepository.findJobByDedupe(HotspotQueues.EVENTS_GROUP, dedupeKey).orElse(null);
        auditService.record(actor, "article.grouping.regroup", "article:" + articleId, reason,
                null, Map.of("jobId", job == null ? -1 : job.getId()), requestId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("articleId", articleId);
        out.put("jobId", job == null ? null : job.getId());
        out.put("status", job == null ? null : job.getStatus().value());
        out.put("reused", false);
        return out;
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> merge(long storyId, Map<String, Object> body,
                                     String actor, String requestId) {
        String reason = HotspotAdminParams.requireReason(body);
        Long intoStoryId = HotspotAdminParams.longValue(body, "intoStoryId");
        if (intoStoryId == null) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "intoStoryId 不能为空");
        }
        if (intoStoryId == storyId) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST, "不能合并到自身");
        }
        Story source = requireStory(storyId);
        Story target = requireStory(intoStoryId);
        if (source.getMergedInto() != null || target.getMergedInto() != null) {
            throw new HotspotException(HotspotErrorCode.CONFLICT, "已合并的事件不能再次合并");
        }
        eventRepository.mergeStory(storyId, intoStoryId, reason);
        publicationRepository.incrementCacheVersion("all");
        publicationRepository.incrementCacheVersion("lists");
        publicationRepository.incrementCacheVersion("stories");
        auditService.record(actor, "story.merge", "story:" + storyId, reason,
                Map.of("storyId", storyId, "publicId", source.getPublicId()),
                Map.of("intoStoryId", intoStoryId, "intoPublicId", target.getPublicId()), requestId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("storyId", storyId);
        out.put("intoStoryId", intoStoryId);
        out.put("aliasPublicId", source.getPublicId());
        return out;
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> rewriteDigest(long storyId, Map<String, Object> body,
                                             String actor, String requestId) {
        String reason = HotspotAdminParams.requireReason(body);
        Story story = requireStory(storyId);
        if (story.getMergedInto() != null) {
            throw new HotspotException(HotspotErrorCode.CONFLICT, "已合并的事件不能重写综述");
        }
        String dedupeKey = "story-rewrite:" + storyId;
        queue.enqueue(HotspotQueues.EVENTS_DIGEST, dedupeKey,
                Map.of("storyId", storyId, "rewrite", true), 3, 3, Instant.now());
        Job job = adminRepository.findJobByDedupe(HotspotQueues.EVENTS_DIGEST, dedupeKey).orElse(null);
        auditService.record(actor, "story.digest.rewrite", "story:" + storyId, reason,
                Map.of("digestVersion", story.getDigestVersion()),
                Map.of("jobId", job == null ? -1 : job.getId()), requestId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("storyId", storyId);
        out.put("jobId", job == null ? null : job.getId());
        out.put("status", job == null ? null : job.getStatus().value());
        return out;
    }

    private Article requireArticle(String articleId) {
        return contentRepository.findArticleById(articleId)
                .orElseThrow(() -> new HotspotException(HotspotErrorCode.NOT_FOUND, "资料不存在：" + articleId));
    }

    private Story requireStory(long storyId) {
        return eventRepository.findStoryById(storyId)
                .orElseThrow(() -> new HotspotException(HotspotErrorCode.NOT_FOUND, "事件不存在：" + storyId));
    }

    private void bumpCaches() {
        publicationRepository.incrementCacheVersion("all");
        publicationRepository.incrementCacheVersion("lists");
        publicationRepository.incrementCacheVersion("stories");
    }

    private static Article withGrouping(Article article, GroupingStatus status, String error) {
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
                .groupingStatus(status)
                .groupingReceiptId(article.getGroupingReceiptId())
                .groupingError(error)
                .selectionAddsValue(article.getSelectionAddsValue())
                .selectionValueReason(article.getSelectionValueReason())
                .createdAt(article.getCreatedAt())
                .updatedAt(Instant.now())
                .build();
    }
}
