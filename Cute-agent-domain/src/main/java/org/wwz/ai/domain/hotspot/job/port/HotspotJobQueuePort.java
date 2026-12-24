package org.wwz.ai.domain.hotspot.job.port;

import org.wwz.ai.domain.hotspot.model.Job;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

public interface HotspotJobQueuePort {

    void enqueue(String queue, String dedupeKey, Object payload, int priority,
                 int maxAttempts, Instant availableAt);

    Optional<Job> claimNext(String queue, String worker, Duration lease);

    boolean renewLease(Long jobId, String worker, int attempts, Duration lease);

    boolean succeed(Long jobId, String worker, int attempts);

    boolean fail(Long jobId, String worker, int attempts, int maxAttempts,
                 String error, Instant availableAt);

    int recoverExpiredLeases();

    int deadLetterExpiredLeases();
}
