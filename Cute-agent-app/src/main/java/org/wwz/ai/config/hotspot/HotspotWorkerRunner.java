package org.wwz.ai.config.hotspot;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.wwz.ai.application.hotspot.job.HotspotJobDispatcher;
import org.wwz.ai.application.hotspot.operations.HotspotWorkerLifecycle;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.time.Duration;
import java.util.UUID;

/**
 * 单进程内的后台队列消费入口；随热点数据源一起装配，由调度线程轮询。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotWorkerRunner {

    private final HotspotJobDispatcher dispatcher;
    private final HotspotProperties properties;
    private final HotspotWorkerLifecycle lifecycle;
    private final String workerId = "hotspot-worker-" + UUID.randomUUID();

    public HotspotWorkerRunner(HotspotJobDispatcher dispatcher, HotspotProperties properties,
                               HotspotWorkerLifecycle lifecycle) {
        this.dispatcher = dispatcher;
        this.properties = properties;
        this.lifecycle = lifecycle;
    }

    @Scheduled(fixedDelayString = "${hotspot.worker.poll-interval-ms:1000}")
    public void poll() {
        if (!lifecycle.tryBeginWork()) {
            return;
        }
        try {
            int processed = dispatcher.dispatchAvailable(
                    workerId,
                    Duration.ofSeconds(properties.getWorker().getLeaseSeconds()),
                    properties.getWorker().getBatchSize(),
                    lifecycle::isRunning);
            if (processed > 0) {
                log.debug("Hotspot worker {} processed {} jobs", workerId, processed);
            }
        } catch (Exception e) {
            log.warn("Hotspot worker poll failed: {}", e.getMessage(), e);
        } finally {
            lifecycle.endWork();
        }
    }
}
