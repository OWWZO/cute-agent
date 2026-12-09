package org.wwz.ai.domain.agent.conversation;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;

/**
 * 会话展示行状态。
 *
 * <p>状态只能单向收敛：一旦进入任一终态，迟到的正文或运行态更新都不能把它改回
 * {@link #RUNNING}。这是“已完成工具卡又扫光”的根因约束。</p>
 */
public enum ConversationRowStatus {

    RUNNING,
    WAITING_INPUT,
    COMPLETED,
    FAILED,
    CANCELLED;

    @JsonValue
    public String wireValue() {
        return name();
    }

    @JsonCreator
    public static ConversationRowStatus fromWire(String value) {
        if (value == null || value.isBlank()) {
            return RUNNING;
        }
        for (ConversationRowStatus status : values()) {
            if (status.name().equalsIgnoreCase(value)) {
                return status;
            }
        }
        return RUNNING;
    }

    public boolean terminal() {
        return this == COMPLETED || this == FAILED || this == CANCELLED;
    }

    /**
     * 账本 run 状态 → 行状态。
     */
    public static ConversationRowStatus fromRunStatus(Integer status) {
        if (status == null) {
            return RUNNING;
        }
        return switch (status) {
            case ExecutionLedgerConstants.STATUS_SUCCESS -> COMPLETED;
            case ExecutionLedgerConstants.STATUS_FAILED -> FAILED;
            case ExecutionLedgerConstants.STATUS_TIMEOUT -> FAILED;
            case ExecutionLedgerConstants.STATUS_STOPPED -> CANCELLED;
            case ExecutionLedgerConstants.STATUS_WAITING_INPUT -> WAITING_INPUT;
            default -> RUNNING;
        };
    }
}
