package org.wwz.ai.application.hotspot.content;

import com.alibaba.fastjson.JSONObject;
import lombok.Builder;
import lombok.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.application.hotspot.job.HotspotQueues;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.content.ArticleContentFetchPort;
import org.wwz.ai.domain.hotspot.content.ArticleIdentity;
import org.wwz.ai.domain.hotspot.content.ExtractedContent;
import org.wwz.ai.domain.hotspot.content.HotspotContentRepository;
import org.wwz.ai.domain.hotspot.content.XArticleFetchPort;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.policy.ArticleTimePolicy;
import org.wwz.ai.domain.hotspot.source.SourceCandidate;
import org.wwz.ai.domain.hotspot.source.port.HotspotSourceRepository;
import org.wwz.ai.types.hotspot.enums.BodyStatus;
import org.wwz.ai.types.hotspot.enums.GroupingStatus;
import org.wwz.ai.types.hotspot.enums.ParticipationMode;
import org.wwz.ai.types.hotspot.enums.ProcessingState;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 所有信源、外部推送和导入共用的资料入口：身份、修订、时间线与处理队列只在这里决定。
 */
@Service
public class HotspotArticleUpsertService {

    private static final Pattern X_ARTICLE_LINK = Pattern.compile(
            "https?://(?:www\\.)?(?:x|twitter)\\.com/i/article/\\d+", Pattern.CASE_INSENSITIVE);

    private final HotspotContentRepository contentRepository;
    private final HotspotSourceRepository sourceRepository;
    private final HotspotJobQueuePort queue;
    private final ArticleContentFetchPort contentFetchPort;
    private final XArticleFetchPort xArticleFetchPort;

    public HotspotArticleUpsertService(HotspotContentRepository contentRepository,
                                       HotspotSourceRepository sourceRepository,
                                       HotspotJobQueuePort queue,
                                       ArticleContentFetchPort contentFetchPort,
                                       XArticleFetchPort xArticleFetchPort) {
        this.contentRepository = contentRepository;
        this.sourceRepository = sourceRepository;
        this.queue = queue;
        this.contentFetchPort = contentFetchPort;
        this.xArticleFetchPort = xArticleFetchPort;
    }

    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public UpsertResult upsert(Source source, SourceCandidate candidate, String via) {
        Instant discoveredAt = Instant.now();
        String title = HotspotJson.collapse(candidate.getTitle());
        if (title.isEmpty()) {
            title = source.getName() == null || source.getName().isBlank()
                    ? candidate.getUrl() : source.getName();
        }
        JSONObject xPost = candidate.getXPost() == null ? null : HotspotJson.payload(candidate.getXPost());
        String xTweetId = xPost == null ? null : xPost.getString("tweetId");
        String identityKey = ArticleIdentity.identityKey(
                candidate.getUrl(), candidate.getIdentityKey(), xTweetId, source.getId(), title);
        Instant claim = candidate.getPublishedAt();
        Instant publishedAt = ArticleTimePolicy.trustedPublishedAt(claim, discoveredAt);
        String backfillReason = candidate.getBackfillReason();
        if (backfillReason == null || backfillReason.isBlank()) {
            if (claim != null && publishedAt == null) {
                backfillReason = "unknown-publication-time";
            } else if (publishedAt == null) {
                backfillReason = "unknown-publication-time";
            } else if (ArticleTimePolicy.isBackfill(publishedAt, discoveredAt)) {
                backfillReason = "stale-on-discovery";
            }
        }
        boolean backfill = backfillReason != null && !backfillReason.isBlank();
        Instant timelineAt = ArticleTimePolicy.timelineAt(publishedAt, discoveredAt, backfill);
        String bodyText = candidate.getBodyText();
        if (bodyText == null || bodyText.isBlank()) {
            bodyText = null;
        }
        String excerpt = candidate.getExcerpt();
        String contentHash = ArticleIdentity.contentHash(title, bodyText, excerpt);
        BodyStatus bodyStatus = candidate.getBodyStatus() == null
                ? (bodyText == null ? BodyStatus.PENDING : BodyStatus.OK) : candidate.getBodyStatus();
        Object media = candidate.getMedia() == null ? List.of() : candidate.getMedia();
        String publicationTime = candidate.getPublicationTime() != null
                && !candidate.getPublicationTime().isBlank()
                ? candidate.getPublicationTime()
                : publishedAt == null ? null : publishedAt.toString();

        var existingOpt = contentRepository.findArticleByIdentityKey(identityKey);
        if (existingOpt.isEmpty()) {
            String articleId = UUID.randomUUID().toString();
            Article article = Article.builder()
                    .id(articleId)
                    .sourceId(source.getId())
                    .identityKey(identityKey)
                    .url(candidate.getUrl())
                    .title(HotspotJson.truncate(title, 1024))
                    .author(HotspotJson.truncate(candidate.getAuthor(), 255))
                    .language(candidate.getLanguage())
                    .publishedAt(publishedAt)
                    .publishedAtClaim(claim)
                    .publicationTime(publicationTime)
                    .discoveredAt(discoveredAt)
                    .sourceUpdatedAt(null)
                    .timelineAt(timelineAt)
                    .backfill(backfill)
                    .backfillReason(backfillReason)
                    .revision(1)
                    .contentHash(contentHash)
                    .excerpt(excerpt)
                    .bodyText(bodyText)
                    .bodyHtml(candidate.getBodyHtml())
                    .bodyStatus(bodyStatus)
                    .media(media)
                    .xPost(xPost)
                    .raw(candidate.getRaw())
                    .processingState(ProcessingState.NEW)
                    .processingQueuedAt(discoveredAt)
                    .processingAttempts(0)
                    .groupingStatus(GroupingStatus.PENDING)
                    .createdAt(discoveredAt)
                    .updatedAt(discoveredAt)
                    .build();
            contentRepository.insertArticle(article);
            contentRepository.insertArticleRevision(articleId, 1, contentHash, article.getTitle(),
                    bodyText, discoveredAt);
            contentRepository.addArticleDiscovery(articleId, source.getId(), via, discoveredAt);
            enqueueProcessing(article);
            return UpsertResult.builder()
                    .articleId(articleId)
                    .created(true)
                    .revised(false)
                    .backfill(backfill)
                    .build();
        }

        Article existing = existingOpt.get();
        contentRepository.addArticleDiscovery(existing.getId(), source.getId(), via, discoveredAt);
        int revision = ArticleIdentity.nextRevision(existing.getRevision(), existing.getContentHash(), contentHash);
        boolean revised = revision != existing.getRevision();
        String nextPublicationTime = existing.getPublishedAt() == null
                ? publicationTime
                : existing.getPublicationTime();
        if (publicationTime != null && publishedAt != null
                && publishedAt.equals(existing.getPublishedAt())
                && (nextPublicationTime == null
                || (nextPublicationTime.length() == 10 && publicationTime.length() > 10))) {
            nextPublicationTime = publicationTime;
        }
        Article updated = copy(existing)
                .url(candidate.getUrl() != null && !candidate.getUrl().isBlank()
                        ? candidate.getUrl() : existing.getUrl())
                .title(revised ? HotspotJson.truncate(title, 1024) : existing.getTitle())
                .author(candidate.getAuthor() == null ? existing.getAuthor()
                        : HotspotJson.truncate(candidate.getAuthor(), 255))
                .language(candidate.getLanguage() == null ? existing.getLanguage() : candidate.getLanguage())
                .revision(revision)
                .contentHash(contentHash)
                .excerpt(revised ? excerpt : existing.getExcerpt())
                .bodyText(revised ? bodyText : existing.getBodyText())
                .bodyHtml(revised ? candidate.getBodyHtml() : existing.getBodyHtml())
                .bodyStatus(revised ? bodyStatus : existing.getBodyStatus())
                .media(revised && candidate.getMedia() != null ? media : existing.getMedia())
                .xPost(xPost != null ? xPost : existing.getXPost())
                .raw(candidate.getRaw() != null ? candidate.getRaw() : existing.getRaw())
                .publishedAt(existing.getPublishedAt() == null ? publishedAt : existing.getPublishedAt())
                .publishedAtClaim(claim == null ? existing.getPublishedAtClaim() : claim)
                .publicationTime(nextPublicationTime)
                .timelineAt(existing.getPublishedAt() == null ? timelineAt : existing.getTimelineAt())
                .backfill(existing.getPublishedAt() == null ? backfill : existing.isBackfill())
                .backfillReason(existing.getPublishedAt() == null ? backfillReason : existing.getBackfillReason())
                .processingState(revised ? ProcessingState.NEW : existing.getProcessingState())
                .processingError(revised ? null : existing.getProcessingError())
                .processingQueuedAt(revised ? discoveredAt : existing.getProcessingQueuedAt())
                .processingRetryAt(revised ? null : existing.getProcessingRetryAt())
                .groupingStatus(revised ? GroupingStatus.PENDING : existing.getGroupingStatus())
                .groupedAt(revised ? null : existing.getGroupedAt())
                .selectionAddsValue(revised ? null : existing.getSelectionAddsValue())
                .selectionValueReason(revised ? null : existing.getSelectionValueReason())
                .updatedAt(discoveredAt)
                .build();
        contentRepository.updateArticle(updated);
        if (revised) {
            contentRepository.insertArticleRevision(existing.getId(), revision, contentHash,
                    updated.getTitle(), bodyText, discoveredAt);
            enqueueProcessing(updated);
        }
        return UpsertResult.builder()
                .articleId(existing.getId())
                .created(false)
                .revised(revised)
                .backfill(updated.isBackfill())
                .build();
    }

    public void extractBody(String articleId) {
        Article article = contentRepository.findArticleById(articleId).orElse(null);
        if (article == null) {
            return;
        }
        if (article.getBodyStatus() == BodyStatus.OK && article.getBodyText() != null
                && !article.getBodyText().isBlank()) {
            enqueueAnalysis(article);
            return;
        }
        JSONObject xPost = HotspotJson.object(article.getXPost());
        String tweetId = xPost == null ? null : xPost.getString("tweetId");
        if (tweetId != null && !tweetId.isBlank() && xArticleFetchPort != null) {
            Optional<XArticleFetchPort.XArticle> articleBody =
                    xArticleFetchPort.fetch(tweetId, article.getId());
            if (articleBody.isPresent()) {
                applyXArticle(article, xPost, articleBody.get());
                return;
            }
            markUnconfirmed(article);
            return;
        }
        Source source = sourceRepository.findById(article.getSourceId()).orElse(null);
        ExtractedContent extracted = contentFetchPort.fetch(article.getUrl(),
                source == null ? null : source.getConfig());
        if (extracted == null || !extracted.isOk() || extracted.getBodyText() == null
                || extracted.getBodyText().isBlank()) {
            markUnconfirmed(article);
            return;
        }
        String title = article.getTitle() == null || article.getTitle().isBlank()
                ? extracted.getTitle() : article.getTitle();
        if (title == null || title.isBlank()) {
            title = article.getUrl();
        }
        String contentHash = ArticleIdentity.contentHash(title, extracted.getBodyText(), extracted.getExcerpt());
        boolean changed = ArticleIdentity.contentChanged(article.getContentHash(), contentHash);
        int revision = ArticleIdentity.nextRevision(article.getRevision(), article.getContentHash(), contentHash);
        Instant now = Instant.now();
        Article updated = copy(article)
                .title(HotspotJson.truncate(title, 1024))
                .bodyHtml(extracted.getBodyHtml())
                .bodyText(extracted.getBodyText())
                .excerpt(extracted.getExcerpt())
                .bodyStatus(BodyStatus.OK)
                .media(extracted.getMedia() == null ? List.of() : extracted.getMedia())
                .cover(extracted.getCover())
                .contentHash(contentHash)
                .revision(revision)
                .processingState(ProcessingState.NEW)
                .processingError(null)
                .processingQueuedAt(changed ? now : article.getProcessingQueuedAt())
                .processingRetryAt(null)
                .groupingStatus(GroupingStatus.PENDING)
                .groupedAt(changed ? null : article.getGroupedAt())
                .selectionAddsValue(changed ? null : article.getSelectionAddsValue())
                .selectionValueReason(changed ? null : article.getSelectionValueReason())
                .updatedAt(now)
                .build();
        contentRepository.updateArticle(updated);
        if (changed) {
            contentRepository.insertArticleRevision(articleId, revision, contentHash, updated.getTitle(),
                    updated.getBodyText(), now);
        }
        enqueueAnalysis(updated);
    }

    private void markUnconfirmed(Article article) {
        Article failed = copy(article).bodyStatus(BodyStatus.UNCONFIRMED)
                .processingError("body extraction unavailable")
                .updatedAt(Instant.now()).build();
        contentRepository.updateArticle(failed);
        enqueueAnalysis(failed);
    }

    private void applyXArticle(Article article, JSONObject xPost,
                               XArticleFetchPort.XArticle got) {
        JSONObject previous = HotspotJson.object(article.getXArticle());
        String previousBlock = xArticleBlock(previous);
        String base = article.getBodyText() == null ? "" : article.getBodyText();
        if (!previousBlock.isEmpty() && base.endsWith(previousBlock)) {
            base = base.substring(0, base.length() - previousBlock.length()).stripTrailing();
        }
        String postText = xPost.getString("text");
        String title = got.title() != null && !got.title().isBlank()
                && onlyXArticleLink(postText) ? got.title() : article.getTitle();
        String block = xArticleBlock(got);
        String bodyText = base.isBlank() ? block
                : block.isBlank() ? base : base + "\n\n" + block;
        String contentHash = ArticleIdentity.contentHash(title, bodyText, article.getExcerpt());
        boolean changed = ArticleIdentity.contentChanged(article.getContentHash(), contentHash);
        int revision = ArticleIdentity.nextRevision(article.getRevision(), article.getContentHash(), contentHash);
        Instant now = Instant.now();
        JSONObject stored = new JSONObject(true);
        stored.put("title", got.title() == null ? "" : got.title());
        stored.put("text", got.text());
        if (got.html() != null && !got.html().isBlank()) {
            stored.put("html", got.html());
        }
        Article updated = copy(article)
                .title(HotspotJson.truncate(title == null || title.isBlank() ? article.getUrl() : title, 1024))
                .bodyText(bodyText)
                .xArticle(stored)
                .bodyStatus(BodyStatus.OK)
                .contentHash(contentHash)
                .revision(revision)
                .processingState(ProcessingState.NEW)
                .processingError(null)
                .processingQueuedAt(changed ? now : article.getProcessingQueuedAt())
                .processingRetryAt(null)
                .groupingStatus(GroupingStatus.PENDING)
                .groupedAt(changed ? null : article.getGroupedAt())
                .selectionAddsValue(changed ? null : article.getSelectionAddsValue())
                .selectionValueReason(changed ? null : article.getSelectionValueReason())
                .updatedAt(now)
                .build();
        contentRepository.updateArticle(updated);
        if (changed) {
            contentRepository.insertArticleRevision(article.getId(), revision, contentHash,
                    updated.getTitle(), updated.getBodyText(), now);
        }
        enqueueAnalysis(updated);
    }

    private static String xArticleBlock(XArticleFetchPort.XArticle article) {
        if (article == null || article.text() == null || article.text().isBlank()) {
            return "";
        }
        return article.title() == null || article.title().isBlank()
                ? article.text().trim()
                : "# " + article.title().trim() + "\n\n" + article.text().trim();
    }

    private static String xArticleBlock(JSONObject article) {
        if (article == null) {
            return "";
        }
        String text = article.getString("text");
        if (text == null || text.isBlank()) {
            return "";
        }
        String title = article.getString("title");
        return title == null || title.isBlank()
                ? text.trim()
                : "# " + title.trim() + "\n\n" + text.trim();
    }

    static boolean onlyXArticleLink(String text) {
        if (text == null) {
            return false;
        }
        if (!X_ARTICLE_LINK.matcher(text).find()) {
            return false;
        }
        String remaining = X_ARTICLE_LINK.matcher(text).replaceAll("").trim();
        return remaining.length() < 30;
    }

    public void requeue(Article article) {
        Instant now = Instant.now();
        Article queued = copy(article)
                .processingQueuedAt(now)
                .updatedAt(now)
                .build();
        contentRepository.updateArticle(queued);
        enqueueProcessing(queued);
    }

    private void enqueueProcessing(Article article) {
        if (article.getBodyStatus() == BodyStatus.PENDING
                && (article.getBodyText() == null || article.getBodyText().isBlank())
                && article.getUrl() != null
                && (article.getUrl().startsWith("http://") || article.getUrl().startsWith("https://"))) {
            queue.enqueue(HotspotQueues.CONTENT_EXTRACT_BODY, dedupe(article, "extract"),
                    payload(article), article.isBackfill() ? -10 : 0, 3, Instant.now());
        } else {
            enqueueAnalysis(article);
        }
    }

    private void enqueueAnalysis(Article article) {
        Source source = sourceRepository.findById(article.getSourceId()).orElse(null);
        if (source != null && source.getParticipationMode() != ParticipationMode.EDITORIAL) {
            // 信号类文章不走分析，置 SKIPPED 终态；否则永远停在 new 被 sweep 反复捞起。
            contentRepository.updateArticle(copy(article)
                    .processingState(ProcessingState.SKIPPED)
                    .updatedAt(Instant.now())
                    .build());
            queue.enqueue(HotspotQueues.EVENTS_GROUP_SIGNAL, dedupe(article, "group-signal"),
                    payload(article), 1, 5, Instant.now());
            return;
        }
        // 历史回填文章低优先级，实时新闻先行，不与存量积压抢同一条流水线。
        queue.enqueue(HotspotQueues.CONTENT_ANALYZE, dedupe(article, "analyze"),
                payload(article), article.isBackfill() ? -10 : 0, 5, Instant.now());
    }

    private static JSONObject payload(Article article) {
        JSONObject payload = new JSONObject();
        payload.put("articleId", article.getId());
        return payload;
    }

    private static String dedupe(Article article, String step) {
        return "article:" + article.getId() + ":" + article.getRevision() + ":" + step;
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

    @Value
    @Builder
    public static class UpsertResult {
        String articleId;
        boolean created;
        boolean revised;
        boolean backfill;
    }
}
