package org.wwz.ai.api.hotspot.v1;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * 公开 API v1 的稳定响应契约。
 */
public final class HotspotV1Dtos {

    private HotspotV1Dtos() {
    }

    public record V1ItemsResponse(int schemaVersion, Query query, List<Item> items, Page page) {
    }

    public record Query(String mode, String category, String window, String q,
                        String by, String ordering) {
    }

    public record Item(String id, String title, String originalTitle, String summary,
                       SourceName source, ItemLinks links, String publishedAt,
                       String discoveredAt, String category, Integer score,
                       boolean selected, String reason, Attribution attribution) {
    }

    public record SourceName(String name) {
    }

    public record StorySource(String id, String name, boolean firstParty) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ReportSource(String id, String name) {
    }

    public record ItemLinks(String aihot, String original) {
    }

    public record Attribution(String name, String url) {
    }

    public record Page(int count, boolean hasMore, String nextCursor) {
    }

    public record HotTopicsResponse(int schemaVersion, int count, List<HotTopic> items) {
    }

    public record HotTopic(int rank, String id, String storyPublicId, String title,
                           SourceName source, HotLinks links, int sourceCount,
                           int signalCount, int participantCount, List<String> sourceNames,
                           String latestAt) {
    }

    public record HotLinks(String aihot, String original, String story) {
    }

    public record StoryResponse(int schemaVersion, Story story) {
    }

    public record Story(String publicId, String title, String status, int sourceCount,
                        int reportCount, String firstReportAt, String latestAt,
                        String latest, String digest, String digestUpdatedAt,
                        StoryLinks links, List<StoryReport> reports,
                        List<StoryLink> storyline, List<StoryLink> related) {
    }

    public record StoryLinks(String aihot) {
    }

    public record StoryNeighborLinks(String aihot, String api) {
    }

    public record StoryReport(String id, String title, String summary,
                              StorySource source, String publishedAt, ItemLinks links) {
    }

    public record StoryLink(String publicId, String title, String relation,
                            StoryNeighborLinks links) {
    }

    public record DailiesResponse(int schemaVersion, int count, List<DailyIndexItem> items) {
    }

    public record DailyIndexItem(String date, String generatedAt, String leadTitle,
                                 String leadParagraph, ReportLinks links,
                                 Attribution attribution) {
    }

    public record ReportLinks(String aihot) {
    }

    public record DailyResponse(int schemaVersion, DailyReport report) {
    }

    public record DailyReport(String date, String generatedAt, String windowStart,
                              String windowEnd, ReportLinks links, Attribution attribution,
                              DailyLead lead, List<DailySection> sections,
                              List<DailyFlash> flashes, List<DailyItem> highlights) {
    }

    public record DailyLead(String title, String leadParagraph) {
    }

    public record DailySection(String label, List<DailyItem> items) {
    }

    public record DailyItem(String id, String title, String summary, ReportSource source,
                            ItemLinks links, Attribution attribution) {
    }

    public record DailyFlash(String id, String title, ReportSource source,
                             ItemLinks links, String publishedAt, Attribution attribution) {
    }

    public record PeriodIndexResponse(int schemaVersion, int count,
                                      List<PeriodIndexItem> items) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PeriodIndexItem(String week, String month, String periodStart,
                                  String periodEnd, String generatedAt, String headline,
                                  ReportLinks links, Attribution attribution) {
    }

    public record PeriodResponse(int schemaVersion, PeriodReport report) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PeriodReport(String week, String month, String periodStart,
                               String periodEnd, String generatedAt, String windowStart,
                               String windowEnd, ReportLinks links, Attribution attribution,
                               String headline, String overview,
                               List<PeriodSection> sections) {
    }

    public record PeriodSection(String label, String summary, List<PeriodItem> items) {
    }

    public record PeriodItem(String id, String title, String summary, ReportSource source,
                             ItemLinks links, String publishedAt, Attribution attribution) {
    }

    public record SelectedSnapshotResponse(int schemaVersion, String asOf, String fields,
                                           String cursor, int count, boolean hasMore,
                                           String nextPage, List<SelectedItem> items) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SelectedItem(String id, String title, String originalTitle, String summary,
                               SourceName source, SelectedLinks links, String publishedAt,
                               String discoveredAt, String category, Integer score,
                               boolean selected, String reason, Attribution attribution) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SelectedLinks(String aihot, String original) {
    }

    public record SelectedChangesResponse(int schemaVersion, String fields, String cursor,
                                          int count, boolean hasMore,
                                          List<SelectedChange> changes) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SelectedChange(String op, String changedAt, SelectedItem item, String id) {
    }
}
