package org.wwz.ai.domain.hotspot.model;

import lombok.Builder;
import lombok.Value;
import org.wwz.ai.types.hotspot.enums.BodyStatus;
import org.wwz.ai.types.hotspot.enums.GroupingStatus;
import org.wwz.ai.types.hotspot.enums.ProcessingState;

import java.time.Instant;

@Value
@Builder
public class Article {
    String id;
    String sourceId;
    String identityKey;
    String url;
    String title;
    String author;
    String language;
    Instant publishedAt;
    Instant publishedAtClaim;
    Instant publicationTime;
    Instant discoveredAt;
    Instant sourceUpdatedAt;
    Instant timelineAt;
    boolean backfill;
    String backfillReason;
    int revision;
    String contentHash;
    String excerpt;
    String bodyText;
    String bodyHtml;
    BodyStatus bodyStatus;
    Object media;
    Object xPost;
    Object xArticle;
    Object raw;
    Object cover;
    Instant groupedAt;
    ProcessingState processingState;
    String processingError;
    Instant processingQueuedAt;
    int processingAttempts;
    Instant processingRetryAt;
    String processingAttemptTag;
    GroupingStatus groupingStatus;
    Long groupingReceiptId;
    String groupingError;
    Boolean selectionAddsValue;
    String selectionValueReason;
    Instant createdAt;
    Instant updatedAt;
}
