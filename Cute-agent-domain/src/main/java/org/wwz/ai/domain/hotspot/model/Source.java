package org.wwz.ai.domain.hotspot.model;

import lombok.Builder;
import lombok.Value;
import org.wwz.ai.types.hotspot.enums.ParticipationMode;
import org.wwz.ai.types.hotspot.enums.SourceHealth;
import org.wwz.ai.types.hotspot.enums.SourceKind;
import org.wwz.ai.types.hotspot.enums.Tier;

import java.time.Instant;

@Value
@Builder
public class Source {
    String id;
    String name;
    SourceKind kind;
    Object config;
    Object tags;
    String ownerEntityId;
    Tier tier;
    String selectionClass;
    ParticipationMode participationMode;
    String signalGroupId;
    Object uses;
    int intervalMinutes;
    boolean siteFulltext;
    boolean syndicateFulltext;
    boolean enabled;
    SourceHealth health;
    int failCount;
    Instant lastFetchAt;
    Instant lastOkAt;
    String lastError;
    Object cursor;
    Instant nextFetchAt;
    String iconUrl;
    Instant iconCheckedAt;
    Instant createdAt;
    Instant updatedAt;

    public String participantKey() {
        if (signalGroupId != null && !signalGroupId.isBlank()) {
            return "group:" + signalGroupId.trim();
        }
        if (ownerEntityId != null && !ownerEntityId.isBlank()) {
            return "owner:" + ownerEntityId.trim();
        }
        return "source:" + id;
    }
}
