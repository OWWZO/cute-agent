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

    List<PublicItem> listIndexableItems(int limit);

    Optional<StoryLookup> resolveStory(String publicId);

    Optional<Story> findStory(long storyId);

    List<PublicItem> listStoryReports(long storyId);

    List<StoryLinkRecord> listStoryLinks(long storyId);

    List<PublicItem> listFactReports(List<Long> factIds, ItemQuery query);

    Optional<Long> resolveFactId(String publicFactId);

    List<PublicItem> findItemsByIds(List<String> articleIds);

    List<StoryArchiveRow> listPublicStories(int limit, int offset);

    long countPublicStories();

    long countEnabledSources();

    Map<String, Integer> countEnabledSourcesByKind();

    List<SourceSummary> listEnabledSources(int limit);

    long countDailies();

    List<Report> listReports(ReportKind kind, int limit);

    Optional<Report> findReport(ReportKind kind, String key);

    Optional<Report> findLatestReport(ReportKind kind);

    Optional<HotRankingRecord> findLatestHotRanking();

    List<PublicItem> listSelectedItems(int limit, String afterArticleId, Instant now);

    long maxSelectedLedgerSeq();

    List<SelectedLedgerRow> listSelectedLedgerAfter(long seq, int limit);

    Optional<SelectedStateRow> findSelectedState(String articleId);

    long appendSelectedLedger(String articleId, String op, String payload, Instant changedAt);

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
        boolean eligible;
        String visibility;
        String bodyMode;
        boolean suppressOriginal;
        boolean syndicate;
        boolean indexable;
        String sourceId;
        String sourceName;
        String sourceKind;
        String sourceTier;
        String participationMode;
        String channel;
        boolean firstParty;
        String url;
        Instant publishedAt;
        Instant discoveredAt;
        Instant timelineAt;
        Instant sortAt;
        Instant visibleAfter;
        String articleTitle;
        String author;
        String language;
        String bodyText;
        String bodyHtml;
        String cover;
        Object media;
        String storyPublicId;
        String storyTitle;
        Long storyId;
        Long factId;
        String factPublicId;
        int revision;
        String searchText;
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
}
