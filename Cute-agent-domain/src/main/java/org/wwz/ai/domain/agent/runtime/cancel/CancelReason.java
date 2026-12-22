package org.wwz.ai.domain.agent.runtime.cancel;

/**
 * 停止原因码：账本 error_code 与取消令牌 reason 的唯一映射表。
 *
 * <p>用户 stop 与 TaskStop 共用同一套取消/结算链路，只有本枚举不同。</p>
 */
public enum CancelReason {

    USER_STOP("USER_STOP", RunCancellation.REASON_USER_STOP, "用户停止本轮对话"),

    TASK_STOP("TASK_STOP", RunCancellation.REASON_TASK_STOP, "被父 Agent 通过 task_stop 停止"),

    PARENT_CANCELLED("PARENT_CANCELLED", "parent_cancelled", "父 run 已取消，连带停止"),

    /** 进程死亡/重启后由看门狗补结算，不对应任何在途取消动作。 */
    SERVER_RESTART("SERVER_RESTART", "server_restart", "服务重启中断，未能正常收尾");

    private final String errorCode;
    private final String cancellationReason;
    private final String message;

    CancelReason(String errorCode, String cancellationReason, String message) {
        this.errorCode = errorCode;
        this.cancellationReason = cancellationReason;
        this.message = message;
    }

    public String errorCode() {
        return errorCode;
    }

    public String cancellationReason() {
        return cancellationReason;
    }

    public String message() {
        return message;
    }

    /**
     * 取消令牌里的 reason 是自由文本；未知值按用户停止处理，避免丢掉终态。
     */
    public static CancelReason fromCancellationReason(String reason) {
        if (RunCancellation.REASON_TASK_STOP.equals(reason)) {
            return TASK_STOP;
        }
        if (PARENT_CANCELLED.cancellationReason.equals(reason)) {
            return PARENT_CANCELLED;
        }
        if (SERVER_RESTART.cancellationReason.equals(reason)) {
            return SERVER_RESTART;
        }
        return USER_STOP;
    }
}
