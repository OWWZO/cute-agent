package org.wwz.ai.application.agent.conversation;

import org.apache.commons.lang3.StringUtils;

/**
 * 会话行读取路径的 resume 裁决。
 *
 * <p>两类裁决共用这里：一是冷/活快照选择（{@link #decide}），二是断线
 * 重连时按客户端水位 {@code base(logEpoch, seq)} 决定补增量还是回落
 * 快照（{@link #decideResume}）。增量只保留在有界日志里，窗口外、
 * 纪元不符或水位来自未来时一律回落完整快照，服务端不猜缺口。</p>
 */
public final class ProjectionResumeDecider {

    public enum Action {
        COLD_SNAPSHOT,
        LIVE_SNAPSHOT,
        RESYNC_LIVE,
        /** 水位在保留窗内：只补 {@code (baseSeq, currentSeq]} 的增量。 */
        RESUME_DELTAS,
        /** 水位不可用：走现有完整快照路径。 */
        SNAPSHOT
    }

    public record Decision(Action action, String reason) {
    }

    private ProjectionResumeDecider() {
    }

    public static Decision decide(boolean livePresent,
                                  boolean liveRowsEmpty,
                                  boolean liveCompleted) {
        if (!livePresent) {
            return new Decision(Action.COLD_SNAPSHOT, "no_live");
        }
        if (liveRowsEmpty) {
            return new Decision(Action.RESYNC_LIVE, "empty_projection");
        }
        if (liveCompleted) {
            return new Decision(Action.RESYNC_LIVE, "completed");
        }
        return new Decision(Action.LIVE_SNAPSHOT, "live");
    }

    /**
     * 按客户端水位裁决增量续传。
     *
     * @param baseLogEpoch 客户端已应用增量所属的投影纪元；为空表示没带水位
     * @param baseSeq      客户端已连续应用到的序号；为空表示没带水位
     * @param logEpoch     当前活投影纪元
     * @param earliestSeq  增量日志里最旧一条的序号（日志为空时为当前序号 + 1）
     * @param currentSeq   当前活投影水位
     */
    public static Decision decideResume(String baseLogEpoch,
                                        Long baseSeq,
                                        String logEpoch,
                                        long earliestSeq,
                                        long currentSeq) {
        if (StringUtils.isBlank(baseLogEpoch) || baseSeq == null) {
            return new Decision(Action.SNAPSHOT, "no_base");
        }
        if (!StringUtils.equals(baseLogEpoch, logEpoch)) {
            return new Decision(Action.SNAPSHOT, "epoch_mismatch");
        }
        if (baseSeq < 0 || baseSeq > currentSeq) {
            return new Decision(Action.SNAPSHOT, "base_out_of_range");
        }
        if (baseSeq < earliestSeq - 1) {
            return new Decision(Action.SNAPSHOT, "base_before_window");
        }
        return new Decision(Action.RESUME_DELTAS,
                baseSeq == currentSeq ? "already_current" : "in_window");
    }
}
