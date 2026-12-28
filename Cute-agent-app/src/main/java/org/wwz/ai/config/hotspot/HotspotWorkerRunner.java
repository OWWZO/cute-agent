package org.wwz.ai.config.hotspot;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.wwz.ai.application.hotspot.job.HotspotJobDispatcher;
import org.wwz.ai.application.hotspot.operations.HotspotWorkerLifecycle;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 单进程内的后台队列消费入口；多 worker 并发领取，队列间公平由分发器轮询保证。
 * 领取走 FOR UPDATE SKIP LOCKED，worker 之间不会重复领同一任务。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotWorkerRunner {

    private final HotspotJobDispatcher dispatcher;
    private final HotspotProperties properties;
    private final HotspotWorkerLifecycle lifecycle;
    private final String workerId = "hotspot-worker-" + UUID.randomUUID();
    private final int threads;
    private final ExecutorService pool;
    private final AtomicBoolean polling = new AtomicBoolean();

    public HotspotWorkerRunner(HotspotJobDispatcher dispatcher, HotspotProperties properties,
                               HotspotWorkerLifecycle lifecycle) {
        this.dispatcher = dispatcher;
        this.properties = properties;
        this.lifecycle = lifecycle;
        this.threads = Math.max(1, properties.getWorker().getThreads());
        AtomicInteger sequence = new AtomicInteger();
        this.pool = Executors.newFixedThreadPool(threads, runnable -> {
            Thread thread = new Thread(runnable, "hotspot-worker-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    @Scheduled(fixedDelayString = "${hotspot.worker.poll-interval-ms:1000}")
    public void poll() {
        if (!polling.compareAndSet(false, true)) {
            return;
        }
        AtomicInteger remaining = new AtomicInteger(threads);
        for (int i = 0; i < threads; i++) {
            String id = workerId + "-" + i;
            pool.execute(() -> {
                try {
                    runWorker(id);
                } finally {
                    if (remaining.decrementAndGet() == 0) {
                        polling.set(false);
                    }
                }
            });
        }
    }

    private void runWorker(String id) {
        if (!lifecycle.tryBeginWork()) {
            return;
        }
        try {
            int processed = dispatcher.dispatchAvailable(
                    id,
                    Duration.ofSeconds(properties.getWorker().getLeaseSeconds()),
                    properties.getWorker().getBatchSize(),
                    lifecycle::isRunning);
            if (processed > 0) {
                log.debug("Hotspot worker {} processed {} jobs", id, processed);
            }
        } catch (Exception e) {
            log.warn("Hotspot worker poll failed: {}", e.getMessage(), e);
        } finally {
            lifecycle.endWork();
        }
    }

    @PreDestroy
    public void shutdown() {
        pool.shutdownNow();
    }
}
