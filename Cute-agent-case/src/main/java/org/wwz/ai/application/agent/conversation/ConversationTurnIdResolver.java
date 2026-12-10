package org.wwz.ai.application.agent.conversation;

import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerQueryService;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;

/**
 * 解析续跑 run 应继承的用户可见轮次。
 *
 * <p>HITL 记录里的 {@code sourceRequestId} 是“直接触发本轮续跑的 run”，
 * 它自己可能也是续跑。因此不能直接把 sourceRequestId 当 turnId，必须沿
 * 源 run 已落库的 {@code turn_id} 回溯到同一轮。</p>
 */
@Component
@RequiredArgsConstructor
public class ConversationTurnIdResolver {

    private final ExecutionLedgerQueryService executionLedgerQueryService;

    public String resolveForSource(String sourceRequestId) {
        if (StringUtils.isBlank(sourceRequestId)) {
            return null;
        }
        DialogueRunView source = executionLedgerQueryService.queryRunSummary(sourceRequestId);
        if (source == null) {
            return sourceRequestId;
        }
        return StringUtils.defaultIfBlank(source.getTurnId(), source.getRequestId());
    }
}
