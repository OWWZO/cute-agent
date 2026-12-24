package org.wwz.ai.infrastructure.hotspot.job;

import com.alibaba.fastjson.JSON;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.model.Job;
import org.wwz.ai.infrastructure.hotspot.dao.job.HotspotJobMapper;
import org.wwz.ai.infrastructure.hotspot.dao.job.HotspotJobPO;
import org.wwz.ai.types.hotspot.enums.JobStatus;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

/**
 * MySQL 任务队列：FOR UPDATE SKIP LOCKED 领取、租约与指数退避。
 */
@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotJobQueue implements HotspotJobQueuePort {

    private final HotspotJobMapper mapper;

    public HotspotJobQueue(HotspotJobMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void enqueue(String queue, String dedupeKey, Object payload, int priority,
                        int maxAttempts, Instant availableAt) {
        mapper.enqueue(queue, dedupeKey, JSON.toJSONString(payload), priority, maxAttempts,
                utc(availableAt == null ? Instant.now() : availableAt));
    }

    @Override
    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Optional<Job> claimNext(String queue, String worker, Duration lease) {
        HotspotJobPO po = mapper.selectNextPendingForUpdate(queue);
        if (po == null) {
            return Optional.empty();
        }
        Instant now = Instant.now();
        Instant leaseExpiresAt = now.plus(lease);
        mapper.markRunning(po.getId(), worker, utc(leaseExpiresAt));
        return Optional.of(Job.builder()
                .id(po.getId())
                .queue(po.getQueue())
                .dedupeKey(po.getDedupeKey())
                .payload(po.getPayload())
                .priority(po.getPriority() == null ? 0 : po.getPriority())
                .status(JobStatus.RUNNING)
                .attempts((po.getAttempts() == null ? 0 : po.getAttempts()) + 1)
                .maxAttempts(po.getMaxAttempts() == null ? 5 : po.getMaxAttempts())
                .availableAt(toInstant(po.getAvailableAt()))
                .lockedAt(now)
                .lockedBy(worker)
                .leaseExpiresAt(leaseExpiresAt)
                .lastError(po.getLastError())
                .createdAt(toInstant(po.getCreatedAt()))
                .updatedAt(now)
                .build());
    }

    @Override
    public boolean renewLease(Long jobId, String worker, int attempts, Duration lease) {
        return mapper.renewLease(jobId, worker, attempts, utc(Instant.now().plus(lease))) > 0;
    }

    @Override
    public boolean succeed(Long jobId, String worker, int attempts) {
        return mapper.markSucceeded(jobId, worker, attempts) > 0;
    }

    @Override
    public boolean fail(Long jobId, String worker, int attempts, int maxAttempts,
                        String error, Instant availableAt) {
        String nextStatus = attempts >= maxAttempts ? "dead" : "pending";
        return mapper.markFailedOrRetry(jobId, worker, nextStatus, attempts,
                utc(availableAt), error) > 0;
    }

    @Override
    public int recoverExpiredLeases() {
        return mapper.recoverExpiredLeases();
    }

    @Override
    public int deadLetterExpiredLeases() {
        return mapper.deadLetterExpiredLeases();
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant toInstant(LocalDateTime time) {
        return time == null ? null : time.toInstant(ZoneOffset.UTC);
    }
}
