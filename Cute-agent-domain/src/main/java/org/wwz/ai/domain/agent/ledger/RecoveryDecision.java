package org.wwz.ai.domain.agent.ledger;

import java.time.LocalDateTime;

/**
 * 重启恢复判定（spec 034 第 3 批）：终态不恢复；租约未过期且代际一致
 * 继续等待原持有者；租约过期或代际落后则接管。看门狗与账本共用同一判定，
 * 不再各写一套 bootId/心跳启发式。
 */
public enum RecoveryDecision {

    /** 原持有者仍活着，不动它。 */
    CONTINUE,
    /** 原持有者已死或代际落后，接管收口。 */
    TAKEOVER,
    /** 已终态，无需恢复。 */
    TERMINAL;

    public static RecoveryDecision decide(String state, LocalDateTime leaseUntil,
                                          LocalDateTime heartbeatAt, LocalDateTime now,
                                          int ownerGeneration, int currentGeneration) {
        if (state == null || "completed".equals(state) || "failed".equals(state)
                || "cancelled".equals(state)) {
            return TERMINAL;
        }
        if (ownerGeneration < currentGeneration) {
            return TAKEOVER;
        }
        if (leaseUntil != null && now != null && leaseUntil.isAfter(now)) {
            return CONTINUE;
        }
        if (heartbeatAt != null && now != null && heartbeatAt.plusMinutes(2).isAfter(now)
                && leaseUntil == null) {
            return CONTINUE;
        }
        return TAKEOVER;
    }
}
