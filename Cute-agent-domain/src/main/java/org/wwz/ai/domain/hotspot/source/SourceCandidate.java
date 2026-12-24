package org.wwz.ai.domain.hotspot.source;

import lombok.Builder;
import lombok.Value;
import org.wwz.ai.domain.hotspot.content.MediaItem;
import org.wwz.ai.types.hotspot.enums.BodyStatus;

import java.time.Instant;
import java.util.List;

@Value
@Builder
public class SourceCandidate {
    String url;
    String title;
    String identityKey;
    String author;
    String language;
    Instant publishedAt;
    String publicationTime;
    String excerpt;
    String bodyHtml;
    String bodyText;
    BodyStatus bodyStatus;
    List<MediaItem> media;
    Object xPost;
    Object raw;
    String backfillReason;
}
