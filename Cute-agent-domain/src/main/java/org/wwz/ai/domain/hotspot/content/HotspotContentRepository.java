package org.wwz.ai.domain.hotspot.content;

import org.wwz.ai.domain.hotspot.model.Analysis;
import org.wwz.ai.domain.hotspot.model.Article;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface HotspotContentRepository {

    Optional<Article> findArticleByIdentityKey(String identityKey);

    Optional<Article> findArticleById(String articleId);

    void insertArticle(Article article);

    void updateArticle(Article article);

    void insertArticleRevision(String articleId, int revision, String contentHash,
                               String title, String bodyText, Instant createdAt);

    void addArticleDiscovery(String articleId, String sourceId, String via, Instant discoveredAt);

    Optional<Analysis> findLatestAnalysis(String articleId);

    void insertAnalysis(Analysis analysis);

    int countJudgedBetween(Instant start, Instant end);

    List<PendingGrouping> listPendingGrouping(Instant createdBefore, int limit);

    List<String> listUnpublishedAnalyzedEditorial(Instant updatedBefore, int limit);

    List<String> listUnprocessedIds(Instant createdBefore, Instant now,
                                    Instant queuedStaleBefore, int limit);

    List<String> listSelectedArticleIdsNeedingTranslation(int limit);

    record PendingGrouping(String articleId, boolean signal, int revision) {
    }
}
