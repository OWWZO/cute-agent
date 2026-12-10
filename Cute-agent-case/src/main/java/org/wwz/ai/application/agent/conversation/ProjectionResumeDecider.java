package org.wwz.ai.application.agent.conversation;

/**
 * 会话行读取路径的 resume 裁决。
 *
 * <p>协议不保存增量历史，客户端只会在新连接上拿完整快照。这里的“resume”只决定
 * 服务端该走冷回放，还是复用当前活投影；活投影为空或已收口时必须先从账本重建，
 * 否则会把空气/上一轮快照当成当前事实。</p>
 */
public final class ProjectionResumeDecider {

    public enum Action {
        COLD_SNAPSHOT,
        LIVE_SNAPSHOT,
        RESYNC_LIVE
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
}
