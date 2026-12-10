package org.wwz.ai.application.agent.conversation;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.runtime.agent.ReactFinalAnswerResolver;

import java.util.List;

/**
 * 轮次展示结论的唯一派生入口。
 *
 * <p>run 状态只说明账本怎么结束；用户还需要知道这一轮到底是有答案、停止、
 * 失败，还是执行完了却没有生成最终说明。前端不再从文案猜结论。</p>
 */
final class ConversationRunOutcomes {

    static final String RUNNING = "running";
    static final String WAITING_INPUT = "waiting_input";
    static final String SUCCESS = "success";
    static final String INCOMPLETE = "incomplete";
    static final String STOPPED = "stopped";
    static final String FAILED = "failed";

    private ConversationRunOutcomes() {
    }

    static String resolve(ConversationRowStatus state, List<ConversationRow> rows) {
        return resolve(state, hasUserFacingAnswer(rows));
    }

    static String resolve(ConversationRowStatus state, boolean hasAnswer) {
        if (state == null) {
            return RUNNING;
        }
        return switch (state) {
            case RUNNING -> RUNNING;
            case WAITING_INPUT -> WAITING_INPUT;
            case CANCELLED -> STOPPED;
            case FAILED -> FAILED;
            case COMPLETED -> hasAnswer ? SUCCESS : INCOMPLETE;
        };
    }

    static boolean hasUserFacingAnswer(List<ConversationRow> rows) {
        if (rows == null) {
            return false;
        }
        for (ConversationRow row : rows) {
            if (row == null
                    || row.getKind() != ConversationRowKind.ASSISTANT_TEXT
                    || !isFinalRow(row)) {
                continue;
            }
            String text = row.getPayload() == null
                    ? null
                    : String.valueOf(row.getPayload().get("text"));
            if (!isMissingAnswer(text)) {
                return true;
            }
        }
        return false;
    }

    static boolean hasUserFacingAnswer(String text) {
        return !isMissingAnswer(text);
    }

    private static boolean isFinalRow(ConversationRow row) {
        if ("final".equals(row.getPayload() == null
                ? null
                : row.getPayload().get("phase"))) {
            return true;
        }
        String rowId = StringUtils.defaultString(row.getRowId());
        return rowId.startsWith("run:") && rowId.endsWith(":final");
    }

    static boolean isMissingAnswer(String text) {
        String value = StringUtils.trimToEmpty(text);
        return value.isEmpty()
                || StringUtils.equals(value, ReactFinalAnswerResolver.MISSING_USER_FACING_ANSWER)
                || StringUtils.equals(value, ExecutionLedgerConstants.STOPPED_USER_FACING_SUMMARY);
    }
}
