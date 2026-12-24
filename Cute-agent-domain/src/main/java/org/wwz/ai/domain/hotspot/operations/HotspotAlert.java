package org.wwz.ai.domain.hotspot.operations;

import java.time.Instant;

/**
 * 运维告警：面向站长描述读者影响、是否自愈与需要采取的动作。
 */
public record HotspotAlert(String key, Level level, String title, String impact, String heals,
                           String action, String detail, Instant since) {

    public enum Level {
        NOW("now"), TODAY("today"), LATER("later");

        private final String wire;

        Level(String wire) {
            this.wire = wire;
        }

        public String wire() {
            return wire;
        }
    }
}
