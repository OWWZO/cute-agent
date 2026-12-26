package org.wwz.ai.domain.hotspot.publication;

import lombok.Builder;
import lombok.AllArgsConstructor;
import lombok.Value;
import org.wwz.ai.domain.hotspot.model.Report;
import org.wwz.ai.domain.hotspot.model.Story;
import org.wwz.ai.types.hotspot.enums.ReportKind;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 公开出口唯一的读取端口。网页、API v1、RSS、Agent、MCP、sitemap 和媒体都必须经过这里。
 */
public interface HotspotPublicQueryRepository {

    List<PublicItem> listPublicItems(ItemQuery query);

    List<PublicItem> searchPublicItems(ItemQuery query);

    long countPublicItems(ItemQuery query);

    long countTodayPublicItems(ItemQuery query);

    Instant maxPublicUpdatedAt();

    Optional<PublicItem> findPublicItem(String articleId);

    Optional<PublicItem> findItem(String articleId);

    List<PublicItem> listSelectedItemsByIds(List<String> articleIds, ItemQuery query);

    List<TimelineGroup> listTimelineGroups(ItemQuery query);

    List<PublicItem> listTimelineEvidence(List<Long> factIds, ItemQuery query);

    List<GroupPoolRow> listTimelinePoolReports(List<Long> factIds, ItemQuery query);

    List<PublicItem> listIndexableItems(int limit);

    Optional<StoryLookup> resolveStory(String publicId);

    Optional<Story> findStory(long storyId);

    List<PublicItem> listStoryReports(long storyId);

    List<PublicItem> listStoryCoverCandidates(long storyId, String leadArticleId, Instant now);

    List<PublicItem> listStoryFollowupReports(long storyId, Instant now);

    List<StoryLinkRecord> listStoryLinks(long storyId);

    List<StoryLinkRecord> listVisibleStoryLinks(long storyId, Instant now);

    List<StorySignalRow> listStorySignals(long storyId, Instant now);

    List<StoryHeatRow> listStoryHeatHours(long storyId, Instant from, Instant to);

    List<SourceClock> listSourceClocks();

    List<StoryParticipantFace> listStoryParticipantFaces(List<Long> storyIds);

    Optional<StoryDigestSnapshot> findStoryDigest(long storyId, int digestVersion);

    List<PublicItem> listFactReports(List<Long> factIds, ItemQuery query);

    Optional<Long> resolveFactId(String publicFactId);

    List<PublicItem> findItemsByIds(List<String> articleIds);

    List<StoryArchiveRow> listPublicStories(int limit, int offset);

    long countPublicStories();

    List<HotRankingEvidence> listHotRankingEvidence(List<String> storyPublicIds,
                                                    List<String> representativeItemIds,
                                                    Instant now);

    Map<Long, SeatHolder> findSeatHolders(List<Long> factIds, Instant now);

    List<ItemRelatedStory> listItemRelatedStories(String articleId);

    long countEnabledSources();

    Map<String, Integer> countEnabledSourcesByKind();

    List<SourceSummary> listEnabledSources(int limit);

    long countDailies();

    List<Report> listReports(ReportKind kind, int limit);

    List<Report> listReportsAscending(ReportKind kind);

    Optional<Report> findReport(ReportKind kind, String key);

    long countReportsUpTo(ReportKind kind, String key);

    ReportNeighbors findReportNeighbors(ReportKind kind, String key);

    Optional<Report> findLatestReport(ReportKind kind);

    Optional<HotRankingRecord> findLatestHotRanking();

    List<PublicItem> listSelectedItems(int limit, String afterArticleId, Instant now);

    List<SelectedSnapshotRow> listSelectedSnapshotRows(long watermark, String afterArticleId,
                                                       int limit, Instant now);

    Optional<String> findCurrentSelectedPayload(String articleId, Instant now);

    long maxSelectedLedgerSeq();

    String selectedLedgerEpoch();

    List<SelectedLedgerRow> listSelectedLedgerAfter(long seq, int limit);

    Optional<SelectedStateRow> findSelectedState(String articleId);

    long appendSelectedLedger(String articleId, String op, String payload, Instant changedAt);

    void redactSelectedLedgerPayloads(String articleId, String payload, long beforeSeq);

    void upsertSelectedState(String articleId, boolean inSet, String payloadHash, long lastSeq);

    long currentCacheVersion(String scope);

    @Value
    @Builder
    class ItemQuery {
        String mode;
        String window;
        String by;
        String category;
        String q;
        String channel;
        String tag;
        String tab;
        Instant windowStart;
        Instant now;
        Instant afterSortAt;
        String afterArticleId;
        int offset;
        int limit;
        boolean sitePool;
    }

    @Value
    @Builder
    class PublicItem {
        String articleId;
        String title;
        String originalTitle;
        String summary;
        String reason;
        String category;
        List<String> tags;
        BigDecimal score;
        boolean selected;
        boolean seat;
        boolean backfill;
        boolean eligible;
        String visibility;
        String bodyMode;
        boolean suppressOriginal;
        Object strippedImages;
        boolean syndicate;
        boolean indexable;
        String sourceId;
        String sourceName;
        String sourceIcon;
        String authorAvatarUrl;
        String sourceKind;
        String sourceTier;
        String participationMode;
        String channel;
        boolean firstParty;
        String url;
        Instant publishedAt;
        String publicationTime;
        String publishedDay;
        Instant discoveredAt;
        Instant timelineAt;
        Instant sortAt;
        Instant visibleAfter;
        String articleTitle;
        String author;
        String language;
        int articleRevision;
        String bodyText;
        String bodyHtml;
        String bodyStatus;
        String xArticleHtml;
        Object xPost;
        Object xArticle;
        Object cover;
        Object media;
        String storyPublicId;
        String storyTitle;
        Long storyId;
        Long factId;
        String factPublicId;
        int revision;
        String searchText;
        Long analysisId;
        boolean hasWithdrawnOverride;
        Instant seoIndexedAt;
        boolean storyIndexable;
        String publisherRole;
        String ownerEntityId;
        String factSubject;
        String factAction;
        String factObject;
        String factConditions;
        Object factEvidence;
        Object factStructured;
        String factRole;
    }

    @Value
    @Builder
    @AllArgsConstructor
    class StoryLookup {
        Kind kind;
        Long storyId;
        String publicId;
        String targetPublicId;

        public enum Kind {
            FOUND, MERGED, NOT_FOUND
        }
    }

    record StoryLinkRecord(long otherId, String otherPublicId, String otherTitle, String relation) {
    }

    record TimelineGroup(String gk, Instant anchorAt, List<Long> factIds, List<String> digestIds) {
    }

    record GroupPoolRow(long factId, String articleId, String sourceId, Instant timelineAt) {
    }

    record StoryArchiveRow(long id, String publicId, String title, String summary, String digest,
                           Instant firstReportAt, Instant latestAt, int reportCount,
                           int sourceCount) {
    }

    record SourceSummary(String id, String name, String kind, String tier,
                         String participationMode) {
    }

    record HotRankingRecord(long id, Instant computedAt, String ruleVersion, Object entries, Object evidence) {
    }

    record SelectedLedgerRow(long seq, String articleId, String op, Instant changedAt, String payload) {
    }

    record SelectedStateRow(String articleId, boolean inSet, String payloadHash, long lastSeq) {
    }

    record SelectedSnapshotRow(String articleId, String payload) {
    }

    record HotRankingEvidence(String storyPublicId, String articleId, String storyTitle,
                              String url, String sourceName, Instant latestAt) {
    }

    record SeatHolder(String id, String title) {
    }

    record ItemRelatedStory(String publicId, String title) {
    }

    record StorySignalRow(String participantKey, String kind, String sourceId, Instant observedAt,
                          Instant sourceSince) {
    }

    record StoryHeatRow(Instant hour, double heat, int participants) {
    }

    record SourceClock(String id, Instant lastOkAt, int intervalMinutes) {
    }

    record StoryParticipantFace(long storyId, String sourceId, String name, String icon) {
    }

    record StoryDigestSnapshot(int version, String digest, List<String> articleIds,
                               String inputsHash) {
    }

    record ReportNeighbors(String prev, String next) {
    }
}
