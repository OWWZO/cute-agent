package org.wwz.ai.application.hotspot.admin;

import org.springframework.stereotype.Service;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminPort;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;

import java.util.Optional;

@Service
public class HotspotSettingService {

    private final HotspotAdminPort adminPort;
    private final HotspotPublicationRepository publicationRepository;

    public HotspotSettingService(HotspotAdminPort adminPort,
                                 HotspotPublicationRepository publicationRepository) {
        this.adminPort = adminPort;
        this.publicationRepository = publicationRepository;
    }

    public Optional<Object> get(String key) {
        return adminPort.findSetting(key);
    }

    public void put(String key, Object value, String updatedBy) {
        adminPort.saveSetting(key, value, updatedBy);
        publicationRepository.incrementCacheVersion("settings");
    }
}
