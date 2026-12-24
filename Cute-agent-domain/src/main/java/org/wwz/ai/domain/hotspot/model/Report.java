package org.wwz.ai.domain.hotspot.model;

import lombok.Builder;
import lombok.Value;
import org.wwz.ai.types.hotspot.enums.ReportKind;

import java.time.Instant;

@Value
@Builder
public class Report {
    Long id;
    ReportKind kind;
    String key;
    Instant windowStart;
    Instant windowEnd;
    Object content;
    Instant generatedAt;
    Integer issueNumber;
    int revision;
    Instant createdAt;
    Instant updatedAt;
}
