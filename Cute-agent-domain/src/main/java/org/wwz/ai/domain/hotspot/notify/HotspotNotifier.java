package org.wwz.ai.domain.hotspot.notify;

import org.wwz.ai.types.hotspot.enums.NotifyKind;

/**
 * 通知渠道适配器：只负责把一条消息发出去并返回可判定的结果。
 */
public interface HotspotNotifier {

    NotifyKind kind();

    boolean enabled();

    Result send(String configRef, String targetKey, Object payload);

    record Result(Status status, String body) {
    }

    enum Status {
        SENT("sent"), FAILED("failed"), UNKNOWN("unknown");

        private final String wire;

        Status(String wire) {
            this.wire = wire;
        }

        public String wire() {
            return wire;
        }
    }
}
