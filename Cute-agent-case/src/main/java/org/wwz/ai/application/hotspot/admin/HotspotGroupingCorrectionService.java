package org.wwz.ai.application.hotspot.admin;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.wwz.ai.application.hotspot.job.HotspotQueues;
import org.wwz.ai.application.hotspot.events.HotspotGroupingService;
import org.wwz.ai.application.hotspot.publication.HotspotPublicationService;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository;
import org.wwz.ai.domain.hotspot.content.HotspotContentRepository;
import org.wwz.ai.domain.hotspot.events.HotspotEditorialIndexPort;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.FactArticleRecord;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.FactRecord;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.StorySignalRecord;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.Job;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.model.Story;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;
import org.wwz.ai.types.hotspot.enums.GroupingStatus;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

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
    private final HotspotPublicationService publicationService;
    private final HotspotEditorialIndexPort index;
    private final HotspotGroupingService groupingService;

    public HotspotGroupingCorrectionService(HotspotAdminRepository adminRepository,
                                            HotspotEventRepository eventRepository,
                                            HotspotContentRepository contentRepository,
                                            HotspotPublicationRepository publicationRepository,
                                            HotspotAuditService auditService,
                                            HotspotJobQueuePort queue,
                                            HotspotPublicationService publicationService,
                                            HotspotEditorialIndexPort index,
                                            HotspotGroupingService groupingService) {
        this.adminRepository = adminRepository;
        this.eventRepository = eventRepository;
        this.contentRepository = contentRepository;
        this.publicationRepository = publicationRepository;
        this.auditService = auditService;
        this.queue = queue;
        this.publicationService = publicationService;
        this.index = index;
        this.groupingService = groupingService;
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> detach(String articleId, Map<String, Object> body,
                                      String actor, String requestId) {
        Article article = requireArticle(articleId);
        String reason = HotspotAdminParams.requireReason(body);
        Set<Long> factIds = new LinkedHashSet<>();
        Set<Long> storyIds = new LinkedHashSet<>(eventRepository.listDecisionStoryIds(articleId));
        for (FactArticleRecord membership : eventRepository.listFactArticlesByArticle(articleId)) {
            factIds.add(membership.factId());
            eventRepository.findFact(membership.factId())
                    .map(FactRecord::storyId)
                    .filter(id -> id != null)
                    .ifPresent(storyIds::add);
            eventRepository.deleteFactArticle(membership.factId(), articleId);
        }
        eventRepository.saveGroupingOverride(articleId, "standalone", reason, actor);
        eventRepository.deleteStorySignalsByArticle(articleId);
        contentRepository.updateArticle(withGrouping(article, GroupingStatus.COMPLETE, null, true));
        forgetWaiting(articleId);
        publicationService.rebuild(articleId);
        for (Long factId : factIds) {
            for (String other : otherFactMembers(factId, articleId)) {
                publicationService.rebuild(other);
            }
            invalidateFact(factId);
        }
        for (Long storyId : storyIds) {
            invalidateStory(storyId);
            enqueueDigest(storyId);
        }
        bumpCaches();
        auditService.record(actor, "article.grouping.detach", "article:" + articleId, reason,
                null, Map.of("mode", "standalone"), requestId);
        return Map.of("articleId", articleId, "mode", "standalone");
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Map<String, Object> move(String articleId, Map<String, Object> body,
                                    String actor, String requestId) {
        Article article = requireArticle(articleId);
        String reason = HotspotAdminParams.requireReason(body);
        String factPublicId = HotspotAdminParams.requireText(body, "factPublicId");
        long factId = adminRepository.findFactIdByPublicId(factPublicId)
                .orElseThrow(() -> new HotspotException(HotspotErrorCode.NOT_FOUND,
                        "事实不存在：" + factPublicId));
        FactRecord fact = eventRepository.findFact(factId)
                .orElseThrow(() -> new HotspotException(HotspotErrorCode.NOT_FOUND,
                        "事实不存在：" + factPublicId));
        Long targetStoryId = fact.storyId();
        Story targetStory = targetStoryId == null ? null
                : eventRepository.findStoryById(targetStoryId).orElse(null);
        if (targetStory == null || targetStory.getMergedInto() != null) {
            throw new HotspotException(HotspotErrorCode.CONFLICT,
                    "目标事实不存在，或它所在的事件已被合并");
        }
        Set<Long> oldFactIds = new LinkedHashSet<>();
        Object evidence = null;
        for (FactArticleRecord membership : eventRepository.listFactArticlesByArticle(articleId)) {
            boolean removable = "primary".equalsIgnoreCase(membership.role())
                    || "report".equalsIgnoreCase(membership.role())
                    || membership.factId() == factId;
            if (!removable) {
                continue;
            }
            if (membership.factId() != factId) {
                oldFactIds.add(membership.factId());
            }
            if (evidence == null && membership.evidence() != null) {
                evidence = membership.evidence();
            }
            eventRepository.deleteFactArticle(membership.factId(), articleId);
        }
        Set<Long> oldStoryIds = new LinkedHashSet<>();
        for (Long oldFactId : oldFactIds) {
            eventRepository.findFact(oldFactId).ifPresent(old -> {
                if (old.storyId() != null && !old.storyId().equals(targetStoryId)) {
                    oldStoryIds.add(old.storyId());
                }
            });
        }
        eventRepository.deleteGroupingOverride(articleId);
        Instant articleAt = article.getPublishedAt() != null
                ? article.getPublishedAt()
                : article.getDiscoveredAt() != null ? article.getDiscoveredAt() : Instant.now();
        eventRepository.insertFactArticle(new FactArticleRecord(
                factId, articleId, "report", evidence, true, articleAt));
        eventRepository.deleteStorySignalsByArticleExceptStory(articleId, targetStoryId);
        forgetWaiting(articleId);
        Source source = publicationRepository.findSource(article.getSourceId()).orElse(null);
        if (source != null) {
            eventRepository.saveStorySignal(new StorySignalRecord(targetStoryId, articleId,
                    source.participantKey(), source.getId(), "editorial", articleAt,
                    source.getCreatedAt()));
        }
        contentRepository.updateArticle(withGrouping(article, GroupingStatus.COMPLETE, null, true));
        publicationService.rebuild(articleId);
        Set<String> affectedArticles = new LinkedHashSet<>();
        for (Long oldFactId : oldFactIds) {
            affectedArticles.addAll(otherFactMembers(oldFactId, articleId));
        }
        for (String other : affectedArticles) {
            publicationService.rebuild(other);
        }
        for (Long oldStoryId : oldStoryIds) {
            boolean merged = false;
            if (!hasStoryReport(oldStoryId)) {
                if (eventRepository.mergeStory(oldStoryId, targetStoryId,
                        "报道已全部移走，旧地址跳到报道所在事件（最后一篇 " + articleId + "）", false)) {
                    merged = true;
                    for (String id : eventRepository.listStoryArticleIds(targetStoryId)) {
                        publicationService.rebuild(id);
                    }
                }
            }
            invalidateStory(oldStoryId);
            if (!merged) {
                enqueueDigest(oldStoryId);
            }
        }
        invalidateFact(factId);
        for (Long oldFactId : oldFactIds) {
            invalidateFact(oldFactId);
        }
        invalidateStory(targetStoryId);
        enqueueDigest(targetStoryId);
        bumpCaches();
        auditService.record(actor, "article.grouping.move", "article:" + articleId, reason,
                null, Map.of("factPublicId", factPublicId, "factId", factId,
                        "storyId", targetStoryId), requestId);
        return Map.of("articleId", articleId, "factId", factId,
                "storyId", targetStoryId);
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
        eventRepository.deleteStorySignalsByArticle(articleId);
        Set<Long> previousStories = new LinkedHashSet<>(eventRepository.listDecisionStoryIds(articleId));
        publicationRepository.findMembership(articleId)
                .map(HotspotPublicationRepository.Membership::storyId)
                .filter(id -> id != null)
                .ifPresent(previousStories::add);
        forgetWaiting(articleId);
        contentRepository.updateArticle(withGrouping(article, GroupingStatus.PENDING, null, false));
        publicationService.rebuild(articleId);
        for (Long storyId : previousStories) {
            invalidateStory(storyId);
        }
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
        if (!eventRepository.mergeStory(storyId, intoStoryId, reason, false)) {
            throw new HotspotException(HotspotErrorCode.CONFLICT, "两个事件都必须是未合并的事件");
        }
        invalidateStory(storyId);
        invalidateStory(intoStoryId);
        for (String articleId : eventRepository.listStoryArticleIds(intoStoryId)) {
            publicationService.rebuild(articleId);
        }
        enqueueDigest(intoStoryId);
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

    private void forgetWaiting(String articleId) {
        if (groupingService != null) {
            groupingService.forgetWaiting(articleId);
        }
    }

    private void enqueueDigest(long storyId) {
        if (storyId <= 0) {
            return;
        }
        queue.enqueue(HotspotQueues.EVENTS_DIGEST, "story:" + storyId,
                Map.of("storyId", storyId), 1, 3, Instant.now());
    }

    private void invalidateFact(long factId) {
        if (index == null) {
            return;
        }
        runAfterCommit(() -> index.invalidateFact(factId));
    }

    private void invalidateStory(long storyId) {
        if (index == null) {
            return;
        }
        runAfterCommit(() -> index.invalidateStory(storyId));
    }

    private static void runAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    private Set<String> otherFactMembers(long factId, String excludedArticleId) {
        Set<String> result = new LinkedHashSet<>();
        for (FactArticleRecord member : eventRepository.listFactArticlesForFacts(java.util.List.of(factId))) {
            if (!member.articleId().equals(excludedArticleId)) {
                result.add(member.articleId());
            }
        }
        return result;
    }

    private boolean hasStoryReport(long storyId) {
        java.util.List<Long> factIds = eventRepository.listFactIdsByStory(storyId);
        for (FactArticleRecord member : eventRepository.listFactArticlesForFacts(factIds)) {
            if ("primary".equalsIgnoreCase(member.role()) || "report".equalsIgnoreCase(member.role())) {
                return true;
            }
        }
        return false;
    }

    private static Article withGrouping(Article article, GroupingStatus status, String error,
                                        boolean grouped) {
        Instant now = Instant.now();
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
                .groupedAt(grouped ? now : null)
                .processingState(article.getProcessingState())
                .processingError(article.getProcessingError())
                .processingQueuedAt(article.getProcessingQueuedAt())
                .processingAttempts(article.getProcessingAttempts())
                .processingRetryAt(article.getProcessingRetryAt())
                .processingAttemptTag(article.getProcessingAttemptTag())
                .groupingStatus(status)
                .groupingReceiptId(null)
                .groupingError(error)
                .selectionAddsValue(grouped ? Boolean.TRUE : null)
                .selectionValueReason(null)
                .createdAt(article.getCreatedAt())
                .updatedAt(now)
                .build();
    }
}
