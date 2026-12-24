package org.wwz.ai.application.hotspot.job;

import lombok.extern.slf4j.Slf4j;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.model.Job;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 队列注册与处理分发。业务处理器由各业务模块实现并注册到本分发器。
 */
@Slf4j
@Component
public class HotspotJobDispatcher {

    private final HotspotJobQueuePort queue;
    private final Map<String, HotspotJobHandler> handlers = new LinkedHashMap<>();
    private final ScheduledExecutorService leaseWatchdog = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "hotspot-job-lease-watchdog");
        thread.setDaemon(true);
        return thread;
    });

    public HotspotJobDispatcher(HotspotJobQueuePort queue, List<HotspotJobHandler> handlers) {
        this.queue = queue;
        if (handlers != null) {
            for (HotspotJobHandler handler : handlers) {
                if (this.handlers.putIfAbsent(handler.queue(), handler) != null) {
                    throw new IllegalStateException("Duplicate hotspot job handler for queue " + handler.queue());
                }
            }
        }
    }

    public boolean dispatchOnce(String worker, Duration lease) {
        return dispatchOnce(worker, lease, () -> true);
    }

    public boolean dispatchOnce(String worker, Duration lease, BooleanSupplier keepRunning) {
        for (String queueName : handlers.keySet()) {
            Optional<Job> claimed = queue.claimNext(queueName, worker, lease);
            if (claimed.isPresent()) {
                execute(claimed.get(), worker, lease);
                return true;
            }
        }
        return false;
    }

    public int dispatchAvailable(String worker, Duration lease, int maxJobs) {
        return dispatchAvailable(worker, lease, maxJobs, () -> true);
    }

    public int dispatchAvailable(String worker, Duration lease, int maxJobs,
                                 BooleanSupplier keepRunning) {
        int processed = 0;
        while (processed < maxJobs && keepRunning.getAsBoolean()) {
            if (!dispatchOnce(worker, lease, keepRunning)) {
                break;
            }
            processed++;
        }
        return processed;
    }

    private void execute(Job job, String worker, Duration lease) {
        HotspotJobHandler handler = handlers.get(job.getQueue());
        if (handler == null) {
            queue.fail(job.getId(), worker, job.getAttempts(), job.getMaxAttempts(),
                    "no handler registered for queue " + job.getQueue(), Instant.now());
            return;
        }
        long renewMillis = Math.max(1_000L, lease.toMillis() / 3);
        ScheduledFuture<?> renewal = leaseWatchdog.scheduleAtFixedRate(() -> {
            try {
                if (!queue.renewLease(job.getId(), worker, job.getAttempts(), lease)) {
                    log.warn("Hotspot job {} lease renewal lost ownership", job.getId());
                }
            } catch (RuntimeException e) {
                log.warn("Hotspot job {} lease renewal failed: {}", job.getId(), e.getMessage());
            }
        }, renewMillis, renewMillis, TimeUnit.MILLISECONDS);
        try {
            handler.handle(job);
            if (!queue.succeed(job.getId(), worker, job.getAttempts())) {
                log.warn("Hotspot job {} completed after losing lease ownership", job.getId());
            }
        } catch (Exception e) {
            log.warn("Hotspot job {} failed: {}", job.getId(), e.getMessage(), e);
            int attempts = job.getAttempts();
            boolean dead = attempts >= job.getMaxAttempts();
            Instant availableAt = dead ? Instant.now() : Instant.now().plus(backoff(attempts));
            if (!queue.fail(job.getId(), worker, attempts, job.getMaxAttempts(),
                    e.getMessage(), availableAt)) {
                log.warn("Hotspot job {} failure discarded after losing lease ownership", job.getId());
            }
        } finally {
            renewal.cancel(false);
        }
    }

    private Duration backoff(int attempts) {
        long seconds = Math.min(3600L, 5L * (1L << Math.min(attempts, 10)));
        return Duration.ofSeconds(seconds);
    }

    public void shutdown() {
        leaseWatchdog.shutdownNow();
    }
}
