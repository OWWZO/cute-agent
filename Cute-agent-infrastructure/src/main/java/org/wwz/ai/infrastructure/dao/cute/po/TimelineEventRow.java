package org.wwz.ai.infrastructure.dao.cute.po;

import lombok.Data;

import java.time.LocalDateTime;

/** runtime_events 中 timeline 事件的原始行（spec 034 第 5 批）。 */
@Data
public class TimelineEventRow {
    private Long eventSeq;
    private String sessionId;
    private String runId;
    private String eventName;
    private String payloadJson;
    private LocalDateTime createdAt;
}
