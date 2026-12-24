package org.wwz.ai.application.hotspot.operations;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.job.HotspotJobDispatcher;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 单进程 worker 生命周期：停机时停止领取新任务，并等待已领取任务在宽限期内收尾。
 */
@Slf4j
@Service
public class HotspotWorkerLifecycle {

    private final HotspotHeartbeatService heartbeatService;
    private final HotspotJobDispatcher dispatcher;
    private final Duration gracefulShutdown;
    private final AtomicBoolean accepting = new AtomicBoolean(true);
    private final AtomicBoolean shutdownStarted = new AtomicBoolean(false);
    private final AtomicInteger inFlight = new AtomicInteger();
    private final Object idleMonitor = new Object();

    public HotspotWorkerLifecycle(HotspotHeartbeatService heartbeatService,
                                  HotspotProperties properties,
                                  HotspotJobDispatcher dispatcher) {
        this.heartbeatService = heartbeatService;
        this.dispatcher = dispatcher;
        this.gracefulShutdown = Duration.ofSeconds(
                Math.max(1, properties.getWorker().getGracefulShutdownSeconds()));
    }

    public boolean tryBeginWork() {
        if (!accepting.get()) {
            return false;
        }
        inFlight.incrementAndGet();
        if (!accepting.get()) {
            endWork();
            return false;
        }
        return true;
    }

    public void endWork() {
        int remaining = inFlight.decrementAndGet();
        if (remaining <= 0) {
            synchronized (idleMonitor) {
                idleMonitor.notifyAll();
            }
        }
    }

    public boolean isRunning() {
        return accepting.get();
    }

    public boolean isDraining() {
        return !accepting.get() && inFlight.get() > 0;
    }

    public int inFlight() {
        return inFlight.get();
    }

    @EventListener(ContextClosedEvent.class)
    public void onContextClosed() {
        accepting.set(false);
    }

    public boolean awaitIdle(Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        synchronized (idleMonitor) {
            while (inFlight.get() > 0) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return false;
                }
                try {
                    idleMonitor.wait(Math.max(1L, Duration.ofNanos(remaining).toMillis()));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return true;
        }
    }

    @PreDestroy
    public void shutdown() {
        if (!shutdownStarted.compareAndSet(false, true)) {
            return;
        }
        accepting.set(false);
        heartbeatService.beatNow();
        boolean drained = awaitIdle(gracefulShutdown);
        if (drained) {
            log.info("Hotspot worker drained before shutdown");
        } else {
            log.warn("Hotspot worker shutdown grace expired with {} job(s) still running", inFlight.get());
        }
        dispatcher.shutdown();
    }
}
