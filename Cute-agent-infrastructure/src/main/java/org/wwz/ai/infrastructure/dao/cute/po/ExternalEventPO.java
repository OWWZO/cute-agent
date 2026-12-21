package org.wwz.ai.infrastructure.dao.cute.po;

import lombok.Data;

@Data
public class ExternalEventPO {
    private Long id;
    private String eventId;
    private String source;
    private String eventType;
    private String idempotencyKey;
    private String targetSessionId;
    private String deliveryMode;
    private String trustLevel;
    private String summary;
    private String payloadJson;
    private Long occurredAtMs;
    private Long receivedAtMs;
    private String status;
    private String errorMsg;
    private Integer replayCount;
    private Long version;
    private String supersededByEventId;
    private Integer deleted;
}
