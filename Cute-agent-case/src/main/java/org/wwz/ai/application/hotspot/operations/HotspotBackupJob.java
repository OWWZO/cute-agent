package org.wwz.ai.application.hotspot.operations;

import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.time.Instant;
import java.util.Map;

/**
 * 每日备份调度：默认关闭，开启后按 cron 执行。
 */
@Slf4j
@Service
public class HotspotBackupJob {

    private final HotspotProperties properties;
    private final HotspotBackupService backupService;

    public HotspotBackupJob(HotspotProperties properties, HotspotBackupService backupService) {
        this.properties = properties;
        this.backupService = backupService;
    }

    @Scheduled(cron = "${hotspot.backup.cron:0 30 3 * * *}")
    public void runDaily() {
        if (!properties.getBackup().isEnabled()) {
            return;
        }
        try {
            Map<String, Object> summary = backupService.runBackup(Instant.now());
            log.info("Hotspot backup completed dump={} files={}",
                    summary.get("dump"), summary.get("files"));
        } catch (Exception e) {
            log.error("Hotspot backup failed: {}", e.getMessage(), e);
        }
    }
}
