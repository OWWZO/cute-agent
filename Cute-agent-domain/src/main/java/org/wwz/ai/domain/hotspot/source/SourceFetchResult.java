package org.wwz.ai.domain.hotspot.source;

import lombok.Builder;
import lombok.Value;

import java.util.List;

@Value
@Builder
public class SourceFetchResult {
    List<SourceCandidate> candidates;
    Object cursor;
    boolean notModified;
    String etag;
    String lastModified;
}
