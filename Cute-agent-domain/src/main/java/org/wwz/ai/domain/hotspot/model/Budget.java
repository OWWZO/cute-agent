package org.wwz.ai.domain.hotspot.model;

import lombok.Builder;
import lombok.Value;

import java.time.Instant;

@Value
@Builder
public class Budget {
    String service;
    int perMinute;
    int perHour;
    int perDay;
    String note;
    Instant updatedAt;
}
