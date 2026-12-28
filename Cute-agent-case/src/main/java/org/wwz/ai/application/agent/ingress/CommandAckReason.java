package org.wwz.ai.application.agent.ingress;

/**
 * 命令 ACK 的 reasonCode 常量：status 说明大类，reasonCode 说明具体原因，
 * 前端可据此决定提示文案与是否重试。新增取值只加不改名。
 */
public final class CommandAckReason {

    /** 同一 commandId 已接受过，重复提交未重复执行。 */
    public static final String DUPLICATE_COMMAND = "duplicate_command";
    /** inject 投递失败（目标 run 已结束或通道不可用）。 */
    public static final String INJECT_FAILED = "inject_failed";
    /** 通用拒绝（无更细原因时）。 */
    public static final String REJECTED = "rejected";
    /** 会话已有活跃 run，新一轮提交与之冲突。 */
    public static final String CONCURRENT_RUN = "concurrent_run";
    /** 命令指向的执行已不是当前前台执行，迟到命令未误伤新一轮。 */
    public static final String FOREGROUND_CHANGED = "foreground_changed";
    /** 目标执行已不在活跃集合（已结束或从未存在）。 */
    public static final String TARGET_NOT_ACTIVE = "target_not_active";
    /** 目标已结束，重复 stop 无新效果。 */
    public static final String ALREADY_FINISHED = "already_finished";
    /** 目标已在停止中，重复 stop 无新效果。 */
    public static final String ALREADY_STOPPED = "already_stopped";
    /** HITL 已被先到者决议，晚到答复 / 审批无新效果、不重复 resume。 */
    public static final String ALREADY_RESOLVED = "already_resolved";
    /** 目标不存在。 */
    public static final String NOT_FOUND = "not_found";
    /** 无权操作该目标。 */
    public static final String FORBIDDEN = "forbidden";
    /** 请求里的 sessionId 与目标 run 不匹配。 */
    public static final String SESSION_MISMATCH = "session_mismatch";
    /** 参数非法。 */
    public static final String INVALID_PARAMETER = "invalid_parameter";

    private CommandAckReason() {
    }
}
