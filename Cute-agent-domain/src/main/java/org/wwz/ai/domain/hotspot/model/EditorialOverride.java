package org.wwz.ai.domain.hotspot.model;

import lombok.Builder;
import lombok.Value;
import org.wwz.ai.types.hotspot.enums.Visibility;

import java.time.Instant;

@Value
@Builder
public class EditorialOverride {
    String articleId;
    Object fields;
    Visibility visibility;
    String reason;
    int version;
    String updatedBy;
    Instant updatedAt;
}
