package org.wwz.ai.application.agent.conversation;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerWriteRepository;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 账本级撤销：只允许撤销最后一轮已经结束的对话。
 *
 * <p>撤销不是前端过滤：时间线、run 行都软删除，会话汇总从剩余 run 重算。
 * 刷新、另一个标签页、任务复盘读到的都是同一份事实。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConversationRewindApplicationService {

    private final IExecutionLedgerReadRepository executionLedgerReadRepository;
    private final IExecutionLedgerWriteRepository executionLedgerWriteRepository;

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> rewindLastTurn(String sessionId, String requestId) {
        if (StringUtils.isAnyBlank(sessionId, requestId)) {
            throw new IllegalArgumentException("sessionId 和 requestId 不能为空");
        }
        if (!executionLedgerWriteRepository.lockSessionForRewind(sessionId)) {
            throw new IllegalArgumentException("会话不存在或已删除");
        }
        DialogueRun run = executionLedgerReadRepository.queryRunSummaryByRequestId(requestId);
        if (run == null || !StringUtils.equals(sessionId, run.getSessionId())) {
            throw new IllegalArgumentException("该请求不属于当前会话");
        }
        // 以会话当前最新 run 推导实际要撤销的 turn，而不是信任传入 requestId 的历史 turnId。
        List<DialogueRunView> recent = executionLedgerReadRepository
                .queryRecentRunsBySessionId(sessionId, 1);
        if (recent.isEmpty()) {
            throw new IllegalStateException("会话没有可撤销的轮次");
        }
        DialogueRunView latest = recent.get(0);
        String latestTurnId = StringUtils.defaultIfBlank(
                latest.getTurnId(), latest.getRequestId());
        String turnId = StringUtils.defaultIfBlank(run.getTurnId(), run.getRequestId());
        if (!StringUtils.equals(latestTurnId, turnId)) {
            throw new IllegalStateException("只能撤销最后一轮对话");
        }
        List<DialogueRunView> turnRuns = executionLedgerReadRepository.queryRunsByTurnId(sessionId, turnId);
        for (DialogueRunView turnRun : turnRuns) {
            Integer status = turnRun == null ? null : turnRun.getStatus();
            if (status == null
                    || status == ExecutionLedgerConstants.STATUS_RUNNING
                    || status == ExecutionLedgerConstants.STATUS_WAITING_INPUT) {
                throw new IllegalStateException("正在运行的一轮不能撤销，请先停止");
            }
        }

        int affected = executionLedgerWriteRepository.rewindTurn(sessionId, turnId);
        if (affected <= 0) {
            throw new IllegalStateException("会话没有可撤销的轮次");
        }
        log.info("conversation rewind accepted: sessionId={} turnId={} requestId={}",
                sessionId, turnId, requestId);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("rewound", true);
        result.put("sessionId", sessionId);
        result.put("turnId", turnId);
        result.put("requestId", requestId);
        return result;
    }
}
