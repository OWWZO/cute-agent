package org.wwz.ai.domain.hotspot.events;

import org.wwz.ai.domain.hotspot.model.Story;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.SourceClock;
import org.wwz.ai.domain.hotspot.reports.HotspotReportItem;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface HotspotEventRepository {

    void saveEmbedding(String kind, String refId, String model, String textHash,
                       byte[] vecI8, Instant createdAt);

    Optional<byte[]> findEmbedding(String kind, String refId, String model);

    List<EmbeddingRecord> listEmbeddingsSince(String kind, Instant since);

    List<FactRecord> listFactsSince(Instant since);

    Optional<FactRecord> findFact(long factId);

    long insertFact(FactRecord fact);

    void updateFact(FactRecord fact);

    List<FactArticleRecord> listFactArticlesForFacts(List<Long> factIds);

    List<FactArticleRecord> listFactArticlesByArticle(String articleId);

    List<Long> listFactIdsByStory(long storyId);

    Optional<FactArticleRecord> findManualMembership(String articleId);

    void insertFactArticle(FactArticleRecord membership);

    void deleteAutomaticMembership(String articleId);

    void deleteFactArticle(long factId, String articleId);

    Optional<Story> findStoryById(long storyId);

    Optional<Story> findStoryByPublicId(String publicId);

    Optional<Story> findStoryByFactId(long factId);

    List<Story> listActiveStories();

    List<HotspotReportItem> listStoryReports(long storyId);

    List<StoryRef> listStoryRefsByArticles(List<String> articleIds);

    long insertStory(Story story);

    void updateStory(Story story);

    boolean mergeStory(long oldStoryId, long newStoryId, String reason, boolean grouping);

    boolean mergeFactInto(long fromFactId, long intoFactId, String reason, boolean grouping);

    List<String> listStoryArticleIds(long storyId);

    List<String> listArticleIdsByFact(long factId);

    void saveStoryAlias(String publicId, long storyId);

    void saveStoryLink(long storyId, long otherId, String relation);

    List<StoryLinkRecord> listStoryLinks(long storyId);

    void clearStoryLinks(String relation);

    List<BridgeDecisionRecord> listBridgeDecisions(Instant since);

    boolean groupingEvidenceValid(String articleId);

    List<Long> listRoundupStartedStoryIds();

    Optional<GroupingOverrideRecord> findGroupingOverride(String articleId);

    void saveGroupingDecision(GroupingDecisionRecord decision);

    List<Long> listDecisionStoryIds(String articleId);

    int countStoryEvidence(long storyId);

    void saveGroupingOverride(String articleId, String mode, String reason, String actor);

    void deleteGroupingOverride(String articleId);

    void saveStorySignal(StorySignalRecord signal);

    void deleteStorySignalsByArticle(String articleId);

    void deleteStorySignalsByArticleExceptStory(String articleId, long storyId);

    List<StorySignalRecord> listStorySignalsSince(Instant since);

    List<SourceClock> listSourceClocks();

    List<String> listUnattachedSignalArticleIds(Instant since, int limit);

    List<String> listUnattachedSignalReplies(String tweetId, Instant since);

    Optional<RelatedFact> findRelatedByUrl(String url, String excludeArticleId);

    List<RelatedFact> findRelatedByIdentityKeys(List<String> identityKeys, String excludeArticleId);

    List<Long> listStorySignalIds(String articleId);

    List<SignalAttemptCount> listSignalAttemptCounts();

    List<SignalJudgement> listSignalJudgements(Instant since);

    List<SignalFactUpgrade> listSignalFactUpgrades(List<Long> factIds);

    Optional<StoryDigestRecord> findLatestStoryDigest(long storyId);

    void insertStoryDigest(StoryDigestRecord digest);

    void upsertStoryHeatHourly(long storyId, Instant hour, double heat, int participants,
                               String cohort, boolean complete);

    void insertHotRanking(Instant computedAt, String ruleVersion, Object entries,
                          Object evidence, boolean published);

    Optional<HotRankingRecord> findLatestHotRanking();

    void updatePublicationGrouping(String articleId, Long factId, Long storyId);

    record EmbeddingRecord(String kind, String refId, String model, String textHash,
                           byte[] vecI8, Instant createdAt) {
    }

    record FactRecord(long id, String publicId, Long storyId, String title, String subject,
                      String action, String object, String conditions, Instant occurredAt,
                      boolean manual, Instant createdAt, Instant updatedAt) {
    }

    record FactArticleRecord(long factId, String articleId, String role, Object evidence,
                             boolean manual, Instant createdAt) {
    }

    record GroupingOverrideRecord(String articleId, String mode, String reason,
                                  String actor, Instant createdAt) {
    }

    record GroupingDecisionRecord(String articleId, Long factId, Long storyId, String verdict,
                                  Object candidates, Long receiptId, Instant createdAt) {
    }

    record StorySignalRecord(long storyId, String articleId, String participantKey,
                             String sourceId, String kind, Instant observedAt,
                             Instant sourceSince) {
    }

    record StoryDigestRecord(long storyId, int version, String digest, Long receiptId,
                             Object articleIds, String inputsHash, Instant createdAt) {
    }

    record HotRankingRecord(long id, Instant computedAt, String ruleVersion, Object entries,
                            Object evidence) {
    }

    record StoryLinkRecord(long storyId, long otherId, String relation) {
    }

    record BridgeDecisionRecord(String articleId, Long factId, Long storyId, String verdict,
                                Object candidates, Instant createdAt) {
    }

    record StoryRef(String articleId, String factPublicId, Long storyId) {
    }

    record RelatedFact(long factId, long storyId, String articleId, String factTitle) {
    }

    record SignalAttemptCount(String articleId, int attempts) {
    }

    record SignalJudgement(String articleId, long factId, Instant judgedAt) {
    }

    record SignalFactUpgrade(long factId, Instant upgradedAt) {
    }
}
