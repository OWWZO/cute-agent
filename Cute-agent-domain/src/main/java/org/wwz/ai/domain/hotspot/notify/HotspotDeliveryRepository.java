package org.wwz.ai.domain.hotspot.notify;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 通知投递与短租约存储。
 */
public interface HotspotDeliveryRepository {

    List<Target> enabledTargets(String purpose);

    Optional<Target> findTarget(String key);

    Optional<Delivery> findDelivery(String targetKey, String dedupeKey);

    boolean insertPending(String targetKey, String subjectKind, String subjectId,
                          String dedupeKey, Object payload, Instant now);

    void markSending(long id, Instant now);

    void markResult(long id, String status, String response, Instant sentAt, Instant now);

    boolean acquireLease(String leaseKey, String holder, Duration lease, Instant now);

    void releaseLease(String leaseKey, String holder);

    int markStaleDeliveries(Instant cutoff, Instant now);

    record Target(String key, String purpose, String kind, boolean enabled,
                  Instant enabledAt, String configRef) {
    }

    record Delivery(long id, String targetKey, String subjectKind, String subjectId,
                    String dedupeKey, String status, int attempts, Object payload,
                    String response, Instant createdAt, Instant sentAt, Instant updatedAt) {
    }
}
