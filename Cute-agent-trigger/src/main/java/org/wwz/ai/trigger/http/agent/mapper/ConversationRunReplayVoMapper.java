package org.wwz.ai.trigger.http.agent.mapper;

import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;

/**
 * 会话 run 状态的 HTTP 标签映射。
 */
public final class ConversationRunReplayVoMapper {

    private ConversationRunReplayVoMapper() {
    }

    public static String toStatusLabel(Integer status) {
        int normalized = status == null ? ExecutionLedgerConstants.STATUS_RUNNING : status;
        return switch (normalized) {
            case ExecutionLedgerConstants.STATUS_SUCCESS -> "SUCCESS";
            case ExecutionLedgerConstants.STATUS_FAILED -> "FAILED";
            case ExecutionLedgerConstants.STATUS_TIMEOUT -> "TIMEOUT";
            case ExecutionLedgerConstants.STATUS_STOPPED -> "STOPPED";
            case ExecutionLedgerConstants.STATUS_WAITING_INPUT -> "WAITING_INPUT";
            default -> "RUNNING";
        };
    }

}
