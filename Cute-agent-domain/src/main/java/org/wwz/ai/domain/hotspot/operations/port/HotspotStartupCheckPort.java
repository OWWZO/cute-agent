package org.wwz.ai.domain.hotspot.operations.port;

import java.util.Set;

public interface HotspotStartupCheckPort {

    Set<String> existingTables();

    boolean hasNgramFulltextOnSearchDocument();
}
