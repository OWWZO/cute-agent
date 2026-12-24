package org.wwz.ai.application.hotspot.operations;

import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.admin.HotspotAdminParams;
import org.wwz.ai.application.hotspot.admin.HotspotAuditService;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminPort;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 后台运维聚合：备份、清理、告警/心跳/队列状态和搜索引擎推送开关。
 */
@Service
public class HotspotAdminOperationsService {

    private final HotspotBackupService backupService;
    private final HotspotCleanupService cleanupService;
    private final HotspotAlertService alertService;
    private final HotspotDiscoveryPushService pushService;
    private final HotspotAdminPort adminPort;
    private final HotspotAdminRepository adminRepository;
    private final HotspotAuditService auditService;

    public HotspotAdminOperationsService(HotspotBackupService backupService,
                                         HotspotCleanupService cleanupService,
                                         HotspotAlertService alertService,
                                         HotspotDiscoveryPushService pushService,
                                         HotspotAdminPort adminPort,
                                         HotspotAdminRepository adminRepository,
                                         HotspotAuditService auditService) {
        this.backupService = backupService;
        this.cleanupService = cleanupService;
        this.alertService = alertService;
        this.pushService = pushService;
        this.adminPort = adminPort;
        this.adminRepository = adminRepository;
        this.auditService = auditService;
    }

    public Map<String, Object> overview() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("backup", backupService.lastBackup().orElse(null));
        out.put("cleanup", adminPort.findSetting(HotspotCleanupService.LAST_KEY).orElse(null));
        out.put("alerts", alertService.collect(Instant.now()));
        Map<String, Object> heartbeats = new LinkedHashMap<>();
        for (String role : HotspotHeartbeatService.ROLES) {
            heartbeats.put(role, adminPort.findSetting("heartbeat." + role).orElse(null));
        }
        out.put("heartbeats", heartbeats);
        out.put("jobs", adminRepository.jobStats());
        out.put("queue", adminRepository.queueBacklog());
        out.put("push", pushService.status());
        return out;
    }

    public Map<String, Object> runBackup(Map<String, Object> body, String actor,
                                         String requestId) {
        String reason = HotspotAdminParams.requireReason(body);
        Map<String, Object> summary;
        try {
            summary = backupService.runBackup(Instant.now());
        } catch (IOException | RuntimeException e) {
            throw new HotspotException(HotspotErrorCode.INTERNAL_ERROR,
                    "备份失败：" + e.getMessage(), e);
        }
        auditService.record(actor, "operations.backup", "operations:backup", reason,
                null, summary, requestId);
        return summary;
    }

    public Map<String, Integer> runCleanup(Map<String, Object> body, String actor,
                                           String requestId) {
        String reason = HotspotAdminParams.requireReason(body);
        Map<String, Integer> result = cleanupService.cleanup();
        auditService.record(actor, "operations.cleanup", "operations:cleanup", reason,
                null, result, requestId);
        return result;
    }

    public Map<String, Object> patchPush(Map<String, Object> body, String actor,
                                         String requestId) {
        String reason = HotspotAdminParams.requireReason(body);
        Boolean indexNow = HotspotAdminParams.bool(body, "indexNowEnabled");
        Boolean baidu = HotspotAdminParams.bool(body, "baiduPushEnabled");
        if (indexNow == null && baidu == null) {
            throw new HotspotException(HotspotErrorCode.INVALID_REQUEST,
                    "indexNowEnabled 与 baiduPushEnabled 至少提供一个");
        }
        Map<String, Object> before = pushService.status();
        if (indexNow != null) {
            adminPort.saveSetting(HotspotDiscoveryPushService.INDEXNOW_ENABLED_KEY,
                    indexNow, actor);
        }
        if (baidu != null) {
            adminPort.saveSetting(HotspotDiscoveryPushService.BAIDU_ENABLED_KEY,
                    baidu, actor);
        }
        Map<String, Object> after = pushService.status();
        auditService.record(actor, "operations.push.update", "operations:push", reason,
                Map.of("indexNowEnabled", before.get("indexNowEnabled"),
                        "baiduPushEnabled", before.get("baiduPushEnabled")),
                Map.of("indexNowEnabled", after.get("indexNowEnabled"),
                        "baiduPushEnabled", after.get("baiduPushEnabled")),
                requestId);
        return after;
    }

    public HotspotDiscoveryPushService.PushResult triggerIndexNow(Map<String, Object> body,
                                                                  String actor,
                                                                  String requestId) {
        String reason = HotspotAdminParams.requireReason(body);
        HotspotDiscoveryPushService.PushResult result = pushService.submitIndexNow(Instant.now());
        auditService.record(actor, "operations.push.indexnow", "operations:push", reason,
                null, result, requestId);
        return result;
    }

    public HotspotDiscoveryPushService.PushResult triggerBaidu(Map<String, Object> body,
                                                               String actor,
                                                               String requestId) {
        String reason = HotspotAdminParams.requireReason(body);
        HotspotDiscoveryPushService.PushResult result = pushService.submitBaiduPush(Instant.now());
        auditService.record(actor, "operations.push.baidu", "operations:push", reason,
                null, result, requestId);
        return result;
    }
}
