package org.wwz.ai.domain.hotspot.content;

import lombok.Builder;
import lombok.Value;

import java.util.List;

@Value
@Builder
public class ExtractedContent {
    String title;
    String bodyHtml;
    String bodyText;
    String excerpt;
    Object cover;
    List<MediaItem> media;
    boolean ok;
}
