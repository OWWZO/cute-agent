package org.wwz.ai.domain.agent.adapter.port;

/**
 * 子智能体会话身份端口。
 * <p>
 * 子 Agent 派发时，domain 需要把「子会话」落成一条真实会话记录（{@code session_kind=subagent}），
 * 但 domain 不能依赖 case/controller 层的会话服务（DDD 边界），故以端口形式由 case/infra 侧实现。
 * <p>
 * 契约：
 * <ul>
 *   <li><b>先落库后运行</b>：必须在 child run 启动之前完成，失败则不启动子 Agent，
 *       避免留下无主运行与不可查询的孤儿会话；</li>
 *   <li><b>幂等</b>：确定性 childSessionId 可能被续跑重复传入，实现须保证不会新建第二行；</li>
 *   <li><b>身份列不可覆盖</b>：已存在的会话行不得被本次调用改写 {@code session_kind}/{@code parent_session_id}。</li>
 * </ul>
 * <p>该端口在运行时依赖中是可选的：缺失时 {@code SubAgentRunner} 记录告警并继续启动子 Agent，
 * 即走不落库身份行的降级路径。</p>
 */
public interface SubAgentSessionPort {

    /**
     * 幂等确保子会话身份行存在。
     *
     * @param identity 子会话身份（childSessionId / parentSessionId / userId / title / subAgentType）
     * @throws RuntimeException 落库失败时抛出，调用方据此中止子 Agent 启动
     */
    void ensureChildSession(SubAgentSessionIdentity identity);

    /**
     * 按 sessionId 读取会话已持久化的用户归属。
     *
     * <p>沙箱等跨执行资源不能依赖某个父 AgentContext 是否仍在内存中；独立子会话续聊时，
     * 必须以账本中的 {@code user_id} 作为稳定归属。未找到行或未绑定用户时返回 {@code null}。</p>
     */
    default String findSessionUserId(String sessionId) {
        return null;
    }

    /**
     * 按子会话 ID 读取直接父会话 ID。会话表是多层 Agent 血缘的权威来源；
     * 后台任务表在旧实例上可能缺少 parent_agent_id 列，归属校验需要这条回退路径。
     */
    default String findParentSessionId(String sessionId) {
        return null;
    }

    /** 判断子会话身份行是否存在；与工作记忆是否存在分开。 */
    default boolean exists(String sessionId) {
        return false;
    }
}
