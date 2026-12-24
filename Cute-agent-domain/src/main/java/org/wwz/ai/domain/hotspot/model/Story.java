package org.wwz.ai.domain.hotspot.model;

import lombok.Builder;
import lombok.Value;
import org.wwz.ai.types.hotspot.enums.StoryOrigin;

import java.time.Instant;

@Value
@Builder
public class Story {
    Long id;
    String publicId;
    String title;
    Instant firstReportAt;
    Instant latestAt;
    String digest;
    Instant digestUpdatedAt;
    int digestVersion;
    String summary;
    Long mergedInto;
    int version;
    StoryOrigin origin;
    Instant createdAt;
    Instant updatedAt;
}
