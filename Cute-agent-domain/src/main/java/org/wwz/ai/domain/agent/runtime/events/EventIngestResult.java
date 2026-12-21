package org.wwz.ai.domain.agent.runtime.events;

import lombok.Builder;
import lombok.Value;

/**
 * 事件收件结果：状态映射到 HTTP 语义由入口层决定。
 */
@Value
@Builder
public class EventIngestResult {

    public static final String STATUS_ROUTED = "ROUTED";
    public static final String STATUS_DUPLICATE = "DUPLICATE";
    public static final String STATUS_IGNORED = "IGNORED";
    public static final String STATUS_REJECTED = "REJECTED";
    public static final String STATUS_FAILED = "FAILED";

    String status;
    String eventId;
    Long inboxItemId;
    boolean wakeScheduled;
    String errorMessage;
    String errorCode;

    public boolean duplicate() {
        return STATUS_DUPLICATE.equals(status);
    }

    public boolean deliveredToInbox() {
        return STATUS_ROUTED.equals(status);
    }

    public static EventIngestResult routed(String eventId, Long inboxItemId, boolean wakeScheduled) {
        return EventIngestResult.builder()
                .status(STATUS_ROUTED)
                .eventId(eventId)
                .inboxItemId(inboxItemId)
                .wakeScheduled(wakeScheduled)
                .build();
    }

    public static EventIngestResult duplicate(String eventId) {
        return EventIngestResult.builder()
                .status(STATUS_DUPLICATE)
                .eventId(eventId)
                .build();
    }

    public static EventIngestResult ignored(String eventId, String reason) {
        return EventIngestResult.builder()
                .status(STATUS_IGNORED)
                .eventId(eventId)
                .errorMessage(reason)
                .build();
    }

    public static EventIngestResult rejected(String eventId, String reason) {
        return EventIngestResult.builder()
                .status(STATUS_REJECTED)
                .eventId(eventId)
                .errorMessage(reason)
                .build();
    }

    public static EventIngestResult failed(String eventId, String reason) {
        return failed(eventId, reason, null);
    }

    public static EventIngestResult failed(String eventId, String reason, String errorCode) {
        return EventIngestResult.builder()
                .status(STATUS_FAILED)
                .eventId(eventId)
                .errorMessage(reason)
                .errorCode(errorCode)
                .build();
    }
}
