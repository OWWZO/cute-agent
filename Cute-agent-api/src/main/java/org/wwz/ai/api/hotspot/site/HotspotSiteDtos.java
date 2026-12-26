package org.wwz.ai.api.hotspot.site;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;

/**
 * 公开站点的 HTTP 响应契约：与站点页面同源，全部来自公开读取层。
 */
public final class HotspotSiteDtos {

    private HotspotSiteDtos() {
    }

    public record SiteMetaResponse(String changelogVersion) {
    }

    public record SiteContactResponse(String wechatQr, String feishuQr, String makerAvatar) {
    }

    public record ChangelogResponse(String latestVersion, List<ChangelogRelease> releases) {
    }

    public record ChangelogRelease(String id, String date, String time, String kind,
                                   String title, List<String> body, boolean urgent) {
    }

    public record SiteStatsResponse(int sources, Map<String, Integer> sourceKinds, long items,
                                    long selected, long dailies, DayStats day,
                                    List<SampleSource> sampleSources,
                                    List<LatestSelected> latest) {
    }

    public record DayStats(long collected, long selected) {
    }

    public record SampleSource(String name, String kind, boolean heatOnly) {
    }

    public record LatestSelected(String id, String title, String source) {
    }

    public record TimelineFilters(String channel, String category, String tag) {
    }

    public record PoolFilters(String channel, String category, String tag, String q, String tab) {
    }

    public record SourceRef(String id, String name) {
    }

    public record ItemLinks(String original, String aihot) {
    }

    public record StoryRef(String publicId, String title, Boolean indexable) {
    }

    public record SameEvent(String id, String title) {
    }

    public record FeedItemSummary(String id, String title, String summary, String reason,
                                  SourceRef source, String publishedAt, String timelineAt,
                                  String category, List<String> tags, Integer score,
                                  boolean selected, String channel, Object x,
                                  SameEvent sameEvent, GroupInfo group,
                                  List<GroupReport> developments) {
    }

    public record GroupInfo(String factId, List<String> alsoFactIds,
                            int additionalSourceCount, int reportCount,
                            List<String> memberIds) {
    }

    public record GroupReport(String id, String title, SourceRef source, String timelineAt,
                              String originalUrl) {
    }

    public record TimelineCard(String key, String anchorAt, FeedItemSummary item,
                               GroupInfo group, List<GroupReport> developments) {
    }

    public record HotParticipant(String sourceId, String name, String kind, String iconUrl,
                                 @JsonInclude(JsonInclude.Include.NON_NULL) String iconSrcSet) {
    }

    public record HotStripEntry(int rank, String title, double heat, String trend,
                                String storyPublicId, String itemId,
                                List<HotParticipant> participants, int participantCount) {
    }

    public record HotCover(String url,
                           @JsonInclude(JsonInclude.Include.NON_NULL) String srcSet,
                           Integer width, Integer height) {
    }

    public record HotEntryView(int rank, StoryRef story, double heat, String trend,
                               Double trendPct, List<String> badges,
                               int participantCount, int sourceCount,
                               List<String> sourceNames, List<HotParticipant> participants,
                               List<Double> spark, String summary, String latest,
                               HotCover cover) {
    }

    public record HotResponse(String computedAt, int windowHours,
                              List<HotEntryView> entries) {
    }

    public record TimelineResponse(TimelineFilters filters, List<TimelineCard> cards,
                                   String nextCursor, List<HotStripEntry> hot,
                                   Map<String, Integer> dayCounts) {
    }

    public record PoolResponse(PoolFilters filters, List<FeedItemSummary> items,
                               Map<String, String> tagTopics, int page, int pageCount,
                               int total, int todayCount, String freshness) {
    }

    public record ItemBody(String zh, String original, String zhKind, boolean complete) {
    }

    public record OutlineEntry(String id, String text, int level) {
    }

    public record TopicLink(String slug, String name) {
    }

    public record DailyRef(String key, boolean lead) {
    }

    public record MentionTarget(String href, List<String> names) {
    }

    public record StoryFollowup(String factId, StoryReportRef representative) {
    }

    public record StoryReportRef(String id, String title, SourceRef source, String timelineAt) {
    }

    public record StoryFollowupsResponse(List<StoryFollowup> items, boolean more) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SiteItemDetail(String id, String title, String originalTitle, String summary,
                                 String reason, SourceRef source, ItemLinks links,
                                 String publishedAt, String publishedDay,
                                 String discoveredAt, String timelineAt, String category,
                                 List<String> tags, Integer score, boolean selected,
                                 String channel, StoryRef story, Object x,
                                 SameEvent sameEvent, String readingMode, String author,
                                 ItemBody body, List<OutlineEntry> outline,
                                 List<StoryRef> relatedStories, List<TopicLink> topics,
                                 Map<String, String> tagTopics, DailyRef daily,
                                 boolean indexable, boolean googleNoindex,
                                 boolean markdownAvailable, GroupInfo group,
                                 List<GroupReport> developments,
                                 StoryFollowupsResponse followups, boolean hasTranslation,
                                 String bodyLanguage, List<MentionTarget> mentions) {
    }

    public record GroupReportsResponse(String factId, List<GroupReport> reports) {
    }

    public record ItemAvailability(String status, String sourceName, String title,
                                   String summary) {
    }

    public record StoryReportView(String id, String title, String summary, StorySource source,
                                  String publishedAt, boolean selected) {
    }

    public record StorySource(String id, String name, boolean firstParty) {
    }

    public record StoryFactView(String factId, String title, String firstReportAt,
                                int reportCount, StoryReportView representative) {
    }

    public record StoryExcerpt(String itemId, String text, String sourceId, String sourceName) {
    }

    public record StoryWhyHot(int participants48h, int newParticipants6h,
                              int recentReports24h, boolean observationComplete,
                              Integer rank) {
    }

    public record HeatPoint(String hour, double heat, int participants) {
    }

    public record RelatedStory(String publicId, String title, String relation) {
    }

    public record StoryDetail(String publicId, String title, String status, int reportCount,
                              int sourceCount, String firstReportAt, String latestAt,
                              String digest, String digestUpdatedAt, String summary,
                              StoryExcerpt excerpt, String latest, String latestReportId,
                              StoryWhyHot whyHot, List<StoryFactView> developments,
                              List<StoryReportView> officialReports,
                              List<StoryReportView> timeline, List<HeatPoint> heat,
                              List<RelatedStory> related, List<TopicLink> topics,
                              List<MentionTarget> mentions) {
    }

    public record StoryArchiveEntry(String publicId, String title, String summary,
                                    String status, int sourceCount, int reportCount,
                                    String firstReportAt, String latestAt,
                                    List<TopicLink> topics) {
    }

    public record StoriesArchiveResponse(List<StoryArchiveEntry> entries, int page,
                                         int pageCount, int pageSize, int total,
                                         String latestAt) {
    }

    public record TopicGroup(String key, String name, String blurb) {
    }

    public record Brand(String src, String monogram, boolean raster, boolean fill) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TopicSummary(String slug, String name, String group, String definition,
                               Brand brand, int total, int recent, boolean indexable,
                               LatestTopicItem latest, String groupName, Integer poolTotal) {
    }

    public record LatestTopicItem(String id, String title, String at) {
    }

    public record TopicsResponse(List<TopicGroup> groups, List<TopicSummary> topics) {
    }

    public record TopicPageRow(String anchorAt, GroupInfo group,
                               List<GroupReport> developments) {
    }

    public record TopicPage(TopicSummary topic, Map<String, Object> modules,
                            List<FeedItemSummary> items, List<TopicPageRow> rows,
                            Map<String, String> tagTopics, int page, int pageCount,
                            int pageSize) {
    }

    public record SearchSuggestions(List<TopicSuggestion> topics, List<HotSuggestion> hot) {
    }

    public record TopicSuggestion(String slug, String name, String group) {
    }

    public record HotSuggestion(int rank, String title, String to) {
    }

    public record ReportIndexEntry(String key, int issueNumber, String title, int count) {
    }

    public record ReportIndexResponse(String kind, List<ReportIndexEntry> items) {
    }

    public record ReportNavigationEntry(String key, int issueNumber, String title, Integer count) {
    }

    public record ReportNavigationResponse(List<ReportNavigationEntry> items) {
    }

    public record ReportLatestPage(List<ReportNavigationEntry> index, ReportDetail report) {
    }

    public record ReportCitation(String itemId, String title, String summary, String sourceId,
                                 String sourceName, String sourceUrl, String sourceIconUrl,
                                 @JsonInclude(JsonInclude.Include.NON_NULL) String sourceIconSrcSet,
                                 boolean firstParty, String publishedAt, boolean available,
                                 @JsonInclude(JsonInclude.Include.NON_NULL) Integer otherSources,
                                 @JsonInclude(JsonInclude.Include.NON_NULL) String storyId,
                                 @JsonInclude(JsonInclude.Include.NON_NULL)
                                 List<ReportCitation> related,
                                 @JsonInclude(JsonInclude.Include.NON_NULL) String followUp) {
    }

    public record ReportSection(String key, String label, String summary,
                                List<ReportCitation> items) {
    }

    public record ReportLead(String title, String leadParagraph) {
    }

    public record ReportCover(String url,
                              @JsonInclude(JsonInclude.Include.NON_NULL) String srcSet,
                              Integer width, Integer height, String caption) {
    }

    public record ReportDetail(String kind, String key, int issueNumber, String title,
                               String generatedAt, String windowStart, String windowEnd,
                               ReportLead lead, String leadItemId, String overview,
                               List<ReportCitation> highlights, List<ReportSection> sections,
                               List<ReportCitation> flashes, ReportCover cover,
                               Map<String, Integer> metrics, int readingMinutes,
                               String prev, String next, List<MentionTarget> mentions) {
    }

    public record FeedbackResponse(long id) {
    }
}
