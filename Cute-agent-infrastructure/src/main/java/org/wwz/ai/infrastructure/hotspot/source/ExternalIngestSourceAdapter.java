package org.wwz.ai.infrastructure.hotspot.source;

import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.source.HotspotSourceAdapter;
import org.wwz.ai.domain.hotspot.source.SourceFetchResult;
import org.wwz.ai.types.hotspot.enums.SourceKind;

import java.util.List;

@Component
public class ExternalIngestSourceAdapter implements HotspotSourceAdapter {

    @Override
    public SourceKind kind() {
        return SourceKind.EXTERNAL;
    }

    @Override
    public SourceFetchResult fetch(Source source, boolean force) {
        return SourceFetchResult.builder().candidates(List.of()).build();
    }
}
