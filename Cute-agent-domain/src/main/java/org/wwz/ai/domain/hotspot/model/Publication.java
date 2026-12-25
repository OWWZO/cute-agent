package org.wwz.ai.domain.hotspot.model;

import lombok.Builder;
import lombok.Value;
import org.wwz.ai.types.hotspot.enums.BodyMode;
import org.wwz.ai.types.hotspot.enums.PublicationChannel;
import org.wwz.ai.types.hotspot.enums.Visibility;

import java.math.BigDecimal;
import java.time.Instant;

@Value
@Builder(toBuilder = true)
public class Publication {
    String articleId;
    Long analysisId;
    int revision;
    Visibility visibility;
    boolean eligible;
    boolean selected;
    boolean seat;
    boolean selectionCandidate;
    String title;
    String originalTitle;
    String summary;
    String reason;
    String category;
    Object tags;
    BigDecimal score;
    String sourceId;
    PublicationChannel channel;
    boolean firstParty;
    String url;
    Instant publishedAt;
    Instant discoveredAt;
    Instant timelineAt;
    Instant sortAt;
    boolean backfill;
    Instant selectedReadyAt;
    Instant visibleAfter;
    BodyMode bodyMode;
    boolean suppressOriginal;
    Object strippedImages;
    boolean syndicate;
    boolean indexable;
    Instant seoIndexedAt;
    Instant seoExcludedAt;
    Long storyId;
    Long factId;
    String searchText;
    Instant updatedAt;
}
