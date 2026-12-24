package org.wwz.ai.application.hotspot.operations;

import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminPort;

import java.time.Instant;
import java.util.List;

/**
 * 单进程角色心跳：api、worker、scheduler 共用同一个 JVM，分别写入设置表供后台观测。
 */
@Slf4j
@Service
public class HotspotHeartbeatService {

    public static final List<String> ROLES = List.of("api", "worker", "scheduler");

    private final HotspotAdminPort adminPort;
    private volatile Instant lastBeatAt;

    public HotspotHeartbeatService(HotspotAdminPort adminPort) {
        this.adminPort = adminPort;
    }

    @Scheduled(fixedDelayString = "${hotspot.worker.heartbeat-interval-ms:30000}")
    public void beat() {
        beatNow();
    }

    public void beatNow() {
        Instant now = Instant.now();
        for (String role : ROLES) {
            try {
                adminPort.saveSetting("heartbeat." + role, now.toString(), "system");
            } catch (RuntimeException e) {
                log.warn("Hotspot heartbeat write failed role={}: {}", role, e.getMessage());
            }
        }
        lastBeatAt = now;
    }

    public Instant lastBeatAt() {
        return lastBeatAt;
    }
}
