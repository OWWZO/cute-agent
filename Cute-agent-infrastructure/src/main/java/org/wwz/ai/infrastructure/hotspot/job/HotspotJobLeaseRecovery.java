package org.wwz.ai.infrastructure.hotspot.job;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;

@Slf4j
@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotJobLeaseRecovery {

    private final HotspotJobQueuePort queue;

    public HotspotJobLeaseRecovery(HotspotJobQueuePort queue) {
        this.queue = queue;
    }

    @Scheduled(fixedDelayString = "${hotspot.worker.lease-recovery-interval-ms:15000}")
    public void recover() {
        int recovered = queue.recoverExpiredLeases();
        int dead = queue.deadLetterExpiredLeases();
        if (recovered > 0 || dead > 0) {
            log.info("Hotspot job lease recovery: recovered={}, dead={}", recovered, dead);
        }
    }
}
