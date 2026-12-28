package org.wwz.ai.application.hotspot.editorial;

import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.job.HotspotQueues;
import org.wwz.ai.application.hotspot.publication.HotspotPublicationService;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.content.HotspotContentRepository;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.model.Analysis;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.source.port.HotspotSourceRepository;
import org.wwz.ai.types.hotspot.enums.AnalysisOrigin;
import org.wwz.ai.types.hotspot.enums.ProcessingState;
import org.wwz.ai.types.hotspot.enums.Relevance;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * 单篇资料处理编排：预筛 → 评分 → 结构化/写作 → 保存分析 → 重建公开投影 → 后台归组。
 */
@Service
public class HotspotAnalysisService {

    private final HotspotContentRepository contentRepository;
    private final HotspotSourceRepository sourceRepository;
    private final HotspotScoringService scoringService;
    private final HotspotWritingService writingService;
    private final HotspotPublicationService publicationService;
    private final HotspotJobQueuePort queue;
    private final HotspotIndustryPack industry;

    public HotspotAnalysisService(HotspotContentRepository contentRepository,
                                  HotspotSourceRepository sourceRepository,
                                  HotspotScoringService scoringService,
                                  HotspotWritingService writingService,
                                  HotspotPublicationService publicationService,
                                  HotspotJobQueuePort queue,
                                  HotspotIndustryPack industry) {
        this.contentRepository = contentRepository;
        this.sourceRepository = sourceRepository;
        this.scoringService = scoringService;
        this.writingService = writingService;
        this.publicationService = publicationService;
        this.queue = queue;
        this.industry = industry;
    }

    public Analysis process(String articleId) {
        Article article = contentRepository.findArticleById(articleId).orElse(null);
        if (article == null) {
            return null;
        }
        var latest = contentRepository.findLatestAnalysis(articleId);
        if (latest.isPresent() && latest.get().getInputRevision() == article.getRevision()
                && article.getProcessingState() != ProcessingState.NEW
                && article.getProcessingState() != ProcessingState.FAILED) {
            return latest.get();
        }
        Source source = sourceRepository.findById(article.getSourceId()).orElse(null);
        try {
            HotspotScoringService.PrefilterResult prefilter = scoringService.prefilter(article, source);
            if (prefilter.getRelevance() == Relevance.BLOCK) {
                List<Long> receipts = new ArrayList<>();
                if (prefilter.getReceiptId() != null) {
                    receipts.add(prefilter.getReceiptId());
                }
                Analysis analysis = Analysis.builder()
                        .articleId(articleId)
                        .inputRevision(article.getRevision())
                        .origin(AnalysisOrigin.MODEL)
                        .model(prefilter.getModel())
                        .promptVersion(industry.promptVersion("prefilter"))
                        .receiptIds(receipts)
                        .relevance(Relevance.BLOCK)
                        .tags(List.of())
                        .subjects(List.of())
                        .selected(false)
                        .output(Map.of("prefilter", Map.of("label", "BLOCK",
                                "reason", String.valueOf(prefilter.getReason()))))
                        .createdAt(Instant.now())
                        .build();
                contentRepository.insertAnalysis(analysis);
                markProcessed(article, ProcessingState.BLOCKED, null);
                publicationService.rebuild(articleId);
                return contentRepository.findLatestAnalysis(articleId).orElse(analysis);
            }

            HotspotScoringService.ScoreResult score = scoringService.score(
                    article, source, prefilter.getRelevance());
            boolean scoreSelected = score != null && score.isSelected();
            int displayScore = score == null ? 0 : score.getDisplayScore();
            HotspotWritingService.WritingResult writing = writingService.write(
                    article, source, scoreSelected, displayScore);
            Relevance analysisRelevance = writing.getTitleZh() != null && !writing.getTitleZh().isBlank()
                    && writing.getSummaryZh() != null && !writing.getSummaryZh().isBlank()
                    ? Relevance.PASS : Relevance.UNKNOWN;
            boolean selected = analysisRelevance == Relevance.PASS && scoreSelected;

            LinkedHashSet<Long> receipts = new LinkedHashSet<>();
            if (prefilter.getReceiptId() != null) {
                receipts.add(prefilter.getReceiptId());
            }
            if (score != null) {
                receipts.addAll(score.getReceiptIds());
            }
            if (writing.getReceiptIds() != null) {
                receipts.addAll(writing.getReceiptIds());
            }
            String model = writing.getModel() != null ? writing.getModel()
                    : score != null ? score.getModel() : prefilter.getModel();
            String promptVersion = industry.promptVersion("prefilter") + "+"
                    + (score == null ? "-" : industry.promptVersion("selection-score")) + "+"
                    + writing.getPromptVersion();
            Map<String, Object> output = new LinkedHashMap<>();
            output.put("scope", writing.getScope() == null ? "unknown" : writing.getScope());
            output.put("fact", writing.getFact());
            output.put("prefilter", Map.of("label", prefilter.getRelevance().name(),
                    "reason", String.valueOf(prefilter.getReason())));
            output.put("copy", writing.getOutput());
            Analysis analysis = Analysis.builder()
                    .articleId(articleId)
                    .inputRevision(article.getRevision())
                    .origin(AnalysisOrigin.MODEL)
                    .model(model)
                    .promptVersion(promptVersion)
                    .receiptIds(List.copyOf(receipts))
                    .relevance(analysisRelevance)
                    .category(writing.getCategory())
                    .tags(writing.getTags())
                    .subjects(writing.getSubjects())
                    .titleZh(writing.getTitleZh())
                    .summaryZh(writing.getSummaryZh())
                    .reasonZh(writing.getReasonZh())
                    .score(score == null ? null : BigDecimal.valueOf(displayScore))
                    .selected(selected)
                    .output(output)
                    .createdAt(Instant.now())
                    .build();
            contentRepository.insertAnalysis(analysis);
            markProcessed(article, ProcessingState.ANALYZED, null);
            publicationService.rebuild(articleId);
            JSONObject payload = new JSONObject();
            payload.put("articleId", articleId);
            queue.enqueue(HotspotQueues.EVENTS_GROUP,
                    "group:" + articleId + ":" + article.getRevision(),
                    payload, article.isBackfill() ? -10 : 0, 5, Instant.now());
            return contentRepository.findLatestAnalysis(articleId).orElse(analysis);
        } catch (RuntimeException e) {
            int attempts = article.getProcessingAttempts() + 1;
            long seconds = Math.min(3600L, 30L * (1L << Math.min(attempts, 7)));
            contentRepository.updateArticle(copy(article)
                    .processingState(ProcessingState.FAILED)
                    .processingError(HotspotJson.truncate(e.getMessage(), 2000))
                    .processingAttempts(attempts)
                    .processingRetryAt(Instant.now().plus(Duration.ofSeconds(seconds)))
                    .updatedAt(Instant.now())
                    .build());
            throw e;
        }
    }

    private void markProcessed(Article article, ProcessingState state, String error) {
        contentRepository.updateArticle(copy(article)
                .processingState(state)
                .processingError(error)
                .processingAttempts(article.getProcessingAttempts() + 1)
                .processingRetryAt(null)
                .updatedAt(Instant.now())
                .build());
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
                .updatedAt(article.getUpdatedAt());
    }
}
