package org.wwz.ai.domain.agent.ledger;

import java.util.List;
import java.util.Map;

/**
 * spec 034 第 3 批子 Agent 账本端口：spawn 轮次、进度投影与指导排队。
 * 所有查询必须带 owner 条件，跨 owner 不可见。
 *
 * <p>生产链路：SendMessage 唤醒走 {@link #wakeSpawn} 并先
 * {@link #drainMergedGuidance} 合并排队指导；task_stop 整树取消走
 * {@link #descendantAgentIds}；子 Agent 完成回传走
 * {@link #completeLatestSpawn}；报告版本读取走 {@link #listReports}。</p>
 */
public interface ISubagentLedgerRepository {

    /** 按父会话列出 spawn 轮次（含 run_no 与报告版本）。 */
    List<Map<String, Object>> listSpawns(String ownerUserId, String parentSessionId);

    /** 按父会话列出子 Agent 进度投影。 */
    List<Map<String, Object>> listProgress(String ownerUserId, String parentSessionId);

    /** 按子 Agent 列出全部轮次报告（旧报告不可变，按 run_no 升序）。 */
    List<Map<String, Object>> listReports(String ownerUserId, String childAgentId);

    /** 子会话最新请求的因果链（parent/root），runtime_requests 的生产读方。 */
    Map<String, Object> requestCausality(String childSessionId);

    /**
     * 并发指导排队进 mailbox（state=PENDING，与 session inbox 同一状态机），
     * 返回排队位置（1 起），0 表示未入队。sessionId 为父会话，agentId 为目标子 Agent。
     */
    int queueGuidance(String ownerUserId, String sessionId, String agentId, String guidanceText);

    /**
     * 取出目标子 Agent 全部排队指导并合并为一轮文本，标记 DELIVERED 不重复投递。
     * 无排队指导返回 null。
     */
    String drainMergedGuidance(String sessionId, String agentId);

    /**
     * 运行中子 Agent 在 loop 步进边界主动 drain：只按 agentId 取排队指导
     * （指导按父会话入队，子 Agent 只知自身 agentId），合并为一轮文本，
     * 不依赖 send_message 唤醒。无排队指导返回 null。
     */
    default String drainMergedGuidanceForAgent(String agentId) {
        return null;
    }

    /**
     * 显式唤醒已完成的子 Agent：新 run_no、沿用上一轮审批
     * （approval_reuse_from_run_no=上一轮，不重复弹审批卡）、旧报告不变。
     *
     * @return 本轮 run_no；账本不可用时返回 0
     */
    int wakeSpawn(String ownerUserId, String parentAgentId, String childAgentId,
                  String parentSessionId, String childSessionId,
                  String parentRequestId, String childRequestId,
                  String agentType, String guidanceText);

    /** 子 Agent 完成回传：把最新一轮 spawn 收口为终态并写入本轮报告。 */
    void completeLatestSpawn(String childAgentId, String status, String finalResponseText);

    /** 整树取消范围：根 Agent 全部后代 id（ancestors 闭包）。 */
    List<String> descendantAgentIds(String rootAgentId);
}
