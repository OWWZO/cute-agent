package org.wwz.ai.domain.hotspot.content;

import lombok.Builder;
import lombok.Value;

@Value
@Builder
public class MediaItem {
    String kind;
    String url;
    Integer width;
    Integer height;
    String alt;
    String poster;
}
