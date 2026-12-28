package org.wwz.ai.application.agent.ingress;

/**
 * 命令 ACK 的统一对外状态词表（借鉴 ZCode 命令并发语义，只借规则不抄代码）。
 *
 * <p>所有命令类端点（提交 / inject / stop / HITL 答复审批）共用同一套取值，
 * 前端乐观命令层只按这一字段回收，不再逐端点猜 mode / accepted / idempotent
 * 的组合含义：</p>
 * <ul>
 *   <li>{@code accepted}：命令已被接受并生效（或已排队 / 注入 / 暂存）；</li>
 *   <li>{@code duplicate}：同一 commandId 已被接受过，本次是重复提交，
 *       不重复执行，前端按已接受回收、不重试；</li>
 *   <li>{@code stale}：命令指向的目标已不是当前前台执行（迟到 stop 等），
 *       服务端未对新一轮做任何事，前端直接回收、不重试；</li>
 *   <li>{@code noop}：目标已决议 / 已结束，本次没有产生新效果
 *       （晚到审批、重复 stop），不报错、不重复 resume；</li>
 *   <li>{@code rejected}：命令被明确拒绝（并发冲突、无权、参数非法），
 *       原因见 reasonCode，不假装成功；</li>
 *   <li>{@code failed}：服务端执行失败（如 inject 投递失败），
 *       是否可重试看 retryable。</li>
 * </ul>
 *
 * <p>mode 字段保留兼容旧前端；新前端以 status 为准、mode 只作展示细分。</p>
 */
public enum CommandAckStatus {

    ACCEPTED("accepted"),
    DUPLICATE("duplicate"),
    STALE("stale"),
    NOOP("noop"),
    REJECTED("rejected"),
    FAILED("failed");

    private final String value;

    CommandAckStatus(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    /**
     * 入站路由结果到统一 ACK 状态的映射（单一真相源，mapper 与测试共用）。
     */
    public static CommandAckStatus fromIngress(AgentIngressResult result) {
        if (result == null) {
            return FAILED;
        }
        if (result.isDuplicate() || result.getStatus() == AgentIngressStatus.DUPLICATE) {
            return DUPLICATE;
        }
        if (result.getStatus() == AgentIngressStatus.INJECT_FAILED
                || result.getMode() == AgentIngressMode.INJECT_FAILED) {
            return FAILED;
        }
        return result.isAccepted() ? ACCEPTED : REJECTED;
    }

    /** 入站结果的默认 reasonCode；accepted 无原因返回 null。 */
    public static String reasonCodeOf(AgentIngressResult result) {
        return switch (fromIngress(result)) {
            case DUPLICATE -> CommandAckReason.DUPLICATE_COMMAND;
            case FAILED -> CommandAckReason.INJECT_FAILED;
            case REJECTED -> CommandAckReason.REJECTED;
            default -> null;
        };
    }
}
