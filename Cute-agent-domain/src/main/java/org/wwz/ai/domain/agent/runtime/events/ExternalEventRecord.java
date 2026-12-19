package org.wwz.ai.domain.agent.runtime.events;

import lombok.Builder;
import lombok.Value;

/**
 * 外部/内部事件审计行：保存原始事件摘要与路由状态，不直接进入模型上下文。
 */
@Value
@Builder(toBuilder = true)
public class ExternalEventRecord {

    public static final String STATUS_RECEIVED = "RECEIVED";
    public static final String STATUS_ROUTED = "ROUTED";
    public static final String STATUS_IGNORED = "IGNORED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_REJECTED = "REJECTED";

    Long id;
    String eventId;
    String source;
    String eventType;
    String idempotencyKey;
    String targetSessionId;
    String deliveryMode;
    String trustLevel;
    String summary;
    String payloadJson;
    long occurredAtMs;
    long receivedAtMs;
    String status;
    String errorMsg;
    int replayCount;
}
