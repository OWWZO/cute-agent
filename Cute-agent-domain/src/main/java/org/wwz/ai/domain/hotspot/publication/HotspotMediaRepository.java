package org.wwz.ai.domain.hotspot.publication;

import java.time.Instant;

public interface HotspotMediaRepository {

    boolean isRevoked(String urlHash, Instant now);
}
