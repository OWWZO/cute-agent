package org.wwz.ai.application.agent.subagent;

import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.ledger.ISubagentLedgerRepository;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * spec 034 第 3 批：子 Agent spawn/进度查询与指导排队入口。
 * owner 由调用方（HTTP 层登录态）注入，仓储层 SQL 再次带 owner 条件。
 */
@Service
public class SubagentQueryApplicationService {

    @Resource
    private ISubagentLedgerRepository subagentLedgerRepository;

    public Map<String, Object> listSubagents(String ownerUserId, String sessionId) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sessionId", sessionId);
        result.put("spawns", subagentLedgerRepository.listSpawns(ownerUserId, sessionId));
        result.put("progress", subagentLedgerRepository.listProgress(ownerUserId, sessionId));
        return result;
    }

    public Map<String, Object> listReports(String ownerUserId, String childAgentId) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("agentId", childAgentId);
        result.put("reports", subagentLedgerRepository.listReports(ownerUserId, childAgentId));
        result.put("causality", subagentLedgerRepository.requestCausality("sub_" + childAgentId));
        return result;
    }

    public Map<String, Object> queueGuidance(String ownerUserId, String sessionId,
                                             String agentId, String guidanceText) {
        int position = subagentLedgerRepository.queueGuidance(ownerUserId, sessionId, agentId, guidanceText);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sessionId", sessionId);
        result.put("agentId", agentId);
        result.put("queued", position > 0);
        result.put("queuePosition", position);
        return result;
    }
}
