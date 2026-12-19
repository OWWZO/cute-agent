package org.wwz.ai.domain.agent.runtime.inbox;

import lombok.Builder;
import lombok.ToString;
import lombok.Value;

/**
 * 会话级待投递消息。用户输入与后台通知共用同一套投递状态机。
 */
@Value
@Builder
public class SessionInboxItem {

    public static final String KIND_USER_MESSAGE = "USER_MESSAGE";
    public static final String KIND_BACKGROUND_NOTIFICATION = "BACKGROUND_NOTIFICATION";
    public static final String KIND_EXTERNAL_EVENT = "EXTERNAL_EVENT";

    public static final String VISIBILITY_ALL = "ALL";
    public static final String VISIBILITY_MODEL_ONLY = "MODEL_ONLY";

    public static final String STATE_PENDING = "PENDING";
    public static final String STATE_CLAIMED = "CLAIMED";
    public static final String STATE_DELIVERED = "DELIVERED";
    public static final String STATE_HELD = "HELD";
    public static final String STATE_FAILED = "FAILED";
    public static final String STATE_CANCELLED = "CANCELLED";

    /** 用户消息最多尝试投递 3 次；超过后进入 FAILED，等待用户重试或取消。 */
    public static final int USER_MESSAGE_MAX_ATTEMPTS = 3;
    /** 后台通知允许更多重试，避免一次 Provider 抖动丢掉任务结果。 */
    public static final int BACKGROUND_NOTIFICATION_MAX_ATTEMPTS = 5;
    private static final long[] RETRY_BACKOFF_MS = {3_000L, 10_000L, 30_000L};

    private Long id;
    private String sessionId;
    private String kind;
    private String visibility;
    private String state;
    private String idempotencyKey;
    @ToString.Exclude
    private String payloadJson;
    private String sourceRunId;
    private String claimedByRunId;
    private Long leaseUntilMs;
    private Integer attemptCount;
    private Long nextAttemptAtMs;
    private Long lastAttemptAtMs;
    private String lastErrorCode;
    private String lastErrorMsg;
    @Builder.Default
    private Long createdAtMs = System.currentTimeMillis();
    private Long deliveredAtMs;

    public boolean isHeld() {
        return STATE_HELD.equals(state);
    }

    public boolean isOutstanding() {
        return STATE_PENDING.equals(state)
                || STATE_CLAIMED.equals(state)
                || STATE_HELD.equals(state);
    }

    /**
     * 队列 UI 只展示尚未被当前 run 接管的消息。
     *
     * <p>CLAIMED 表示消息已经进入正在执行的 run，不再属于“待处理”；它会在
     * 工作记忆落库后 ACK，失败时再回到 PENDING/HELD/FAILED 重新出现在队列里。</p>
     */
    public boolean isQueueVisible() {
        return STATE_PENDING.equals(state)
                || STATE_HELD.equals(state)
                || STATE_FAILED.equals(state);
    }

    public boolean isDeliverable(long nowMs) {
        return STATE_PENDING.equals(state)
                && (nextAttemptAtMs == null || nextAttemptAtMs <= nowMs)
                && attemptCount() < maxAttempts(kind);
    }

    public int attemptCount() {
        return attemptCount == null ? 0 : attemptCount;
    }

    public static int maxAttempts(String kind) {
        return KIND_BACKGROUND_NOTIFICATION.equals(kind) || KIND_EXTERNAL_EVENT.equals(kind)
                ? BACKGROUND_NOTIFICATION_MAX_ATTEMPTS
                : USER_MESSAGE_MAX_ATTEMPTS;
    }

    public static long retryDelayMs(int attemptCount) {
        int index = Math.max(0, attemptCount - 1);
        return RETRY_BACKOFF_MS[Math.min(index, RETRY_BACKOFF_MS.length - 1)];
    }
}
