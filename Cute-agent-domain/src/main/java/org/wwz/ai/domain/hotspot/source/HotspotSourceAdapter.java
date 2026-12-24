package org.wwz.ai.domain.hotspot.source;

import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.types.hotspot.enums.SourceKind;

public interface HotspotSourceAdapter {

    SourceKind kind();

    SourceFetchResult fetch(Source source, boolean force);
}
