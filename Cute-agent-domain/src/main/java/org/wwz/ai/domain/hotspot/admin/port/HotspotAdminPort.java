package org.wwz.ai.domain.hotspot.admin.port;

import java.util.Optional;

public interface HotspotAdminPort {

    void saveAudit(String actor, String action, String subject, String reason,
                   Object before, Object after, String requestId);

    Optional<Object> findSetting(String key);

    void saveSetting(String key, Object value, String updatedBy);
}
