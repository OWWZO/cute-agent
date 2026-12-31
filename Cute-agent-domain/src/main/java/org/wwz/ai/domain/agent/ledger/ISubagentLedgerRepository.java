package org.wwz.ai.domain.agent.ledger;

import java.util.List;
import java.util.Map;

/**
 * spec 034 第 3 批子 Agent 账本端口：spawn 轮次、进度投影与指导排队。
 * 所有查询必须带 owner 条件，跨 owner 不可见。
 */
public interface ISubagentLedgerRepository {

    /** 按父会话列出 spawn 轮次（含 run_no 与报告版本）。 */
    List<Map<String, Object>> listSpawns(String ownerUserId, String parentSessionId);

    /** 按父会话列出子 Agent 进度投影。 */
    List<Map<String, Object>> listProgress(String ownerUserId, String parentSessionId);

    /** 并发指导排队进 mailbox，返回排队位置（1 起），0 表示未入队。 */
    int queueGuidance(String ownerUserId, String sessionId, String agentId, String guidanceText);

    /** 整树取消范围：根 Agent 全部后代 id。 */
    List<String> descendantAgentIds(String rootAgentId);
}
