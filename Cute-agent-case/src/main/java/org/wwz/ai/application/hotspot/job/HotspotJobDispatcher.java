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
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 队列注册与处理分发。业务处理器由各业务模块实现并注册到本分发器。
 */
@Slf4j
@Component
public class HotspotJobDispatcher {

    private final HotspotJobQueuePort queue;
    private final Map<String, HotspotJobHandler> handlers = new LinkedHashMap<>();
    private final List<String> orderedQueues;
    private final AtomicInteger cursor = new AtomicInteger();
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
        // 跨队列顺序由业务优先级定死，不依赖 Spring 注入顺序；未知队列排最后。
        this.orderedQueues = this.handlers.keySet().stream()
                .sorted(java.util.Comparator.comparingInt(queueName -> {
                    int index = HotspotQueues.PRIORITY_ORDER.indexOf(queueName);
                    return index < 0 ? Integer.MAX_VALUE : index;
                }))
                .toList();
    }

    public boolean dispatchOnce(String worker, Duration lease) {
        return dispatchOnce(worker, lease, () -> true);
    }

    public boolean dispatchOnce(String worker, Duration lease, BooleanSupplier keepRunning) {
        int size = orderedQueues.size();
        if (size == 0) {
            return false;
        }
        // 轮询游标：每次从上次服务队列的下一个开始扫，任何单队列积压都饿不死其他队列。
        int start = Math.floorMod(cursor.getAndIncrement(), size);
        for (int offset = 0; offset < size; offset++) {
            int index = (start + offset) % size;
            Optional<Job> claimed = queue.claimNext(orderedQueues.get(index), worker, lease);
            if (claimed.isPresent()) {
                cursor.set(index + 1);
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
        // 退避须跨过上游恢复窗口（回执未知 30 分钟放行、LLM 暂停）：30/60/120/240 秒递增。
        long seconds = Math.min(1800L, 30L * (1L << Math.min(Math.max(0, attempts - 1), 6)));
        return Duration.ofSeconds(seconds);
    }

    public void shutdown() {
        leaseWatchdog.shutdownNow();
    }
}
