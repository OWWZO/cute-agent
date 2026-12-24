package org.wwz.ai.domain.hotspot.model;

import lombok.Builder;
import lombok.Value;
import org.wwz.ai.types.hotspot.enums.JobStatus;

import java.time.Instant;

@Value
@Builder
public class Job {
    Long id;
    String queue;
    String dedupeKey;
    Object payload;
    int priority;
    JobStatus status;
    int attempts;
    int maxAttempts;
    Instant availableAt;
    Instant lockedAt;
    String lockedBy;
    Instant leaseExpiresAt;
    String lastError;
    Instant createdAt;
    Instant updatedAt;
    Instant finishedAt;
}
