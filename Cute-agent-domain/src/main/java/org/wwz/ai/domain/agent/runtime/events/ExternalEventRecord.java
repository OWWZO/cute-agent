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
    /** 已被某个执行者抢占，正在处理；超过 processing-timeout 由看门狗回收成 FAILED。 */
    public static final String STATUS_PROCESSING = "PROCESSING";
    public static final String STATUS_ROUTED = "ROUTED";
    public static final String STATUS_IGNORED = "IGNORED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_REJECTED = "REJECTED";
    /** 同幂等键下已被新 eventId 取代；保留审计，不再处理。 */
    public static final String STATUS_SUPERSEDED = "SUPERSEDED";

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
    /** 乐观锁版本；claim/终态写入都要求版本未变。 */
    long version;
    /** 同幂等键下取代本行的新事件ID。 */
    String supersededByEventId;
}
