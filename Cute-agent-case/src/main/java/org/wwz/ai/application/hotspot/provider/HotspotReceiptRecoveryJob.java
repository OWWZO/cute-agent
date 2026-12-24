package org.wwz.ai.application.hotspot.provider;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 结果不明回执恢复：长时间 pending 收敛为 unknown，unknown 满 30 分钟只自动放行一次。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotReceiptRecoveryJob {

    private final HotspotReceiptService receiptService;

    public HotspotReceiptRecoveryJob(HotspotReceiptService receiptService) {
        this.receiptService = receiptService;
    }

    @Scheduled(fixedDelayString = "${hotspot.recovery.interval-ms:600000}")
    public RecoveryResult runScheduled() {
        return runOnce();
    }

    public RecoveryResult runOnce() {
        int stale = receiptService.markStalePending();
        int released = receiptService.autoReleaseUnknown();
        if (stale > 0 || released > 0) {
            log.info("Hotspot receipt recovery: stalePending={}, autoReleased={}", stale, released);
        }
        return new RecoveryResult(stale, released);
    }

    public record RecoveryResult(int stalePending, int autoReleased) {
    }
}
