package org.wwz.ai.application.hotspot.admin;

import org.springframework.stereotype.Service;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminPort;

@Service
public class HotspotAuditService {

    private final HotspotAdminPort adminPort;

    public HotspotAuditService(HotspotAdminPort adminPort) {
        this.adminPort = adminPort;
    }

    public void record(String actor, String action, String subject, String reason,
                       Object before, Object after, String requestId) {
        adminPort.saveAudit(actor, action, subject, reason, before, after, requestId);
    }
}
