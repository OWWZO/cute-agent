package org.wwz.ai.application.hotspot.events;

import java.time.Instant;

/**
 * 一篇报道在模型提示词中的可见信息。
 */
public record HotspotReportView(String title, String source, boolean firstParty, Instant at,
                                String publicationTime, String summary, String scope,
                                String conditions, Frame frame, String sourceText) {

    public record Frame(String subject, String action, String object, String occurredAt) {
    }
}
