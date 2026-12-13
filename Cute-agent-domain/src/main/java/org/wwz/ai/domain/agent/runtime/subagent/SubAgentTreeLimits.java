package org.wwz.ai.domain.agent.runtime.subagent;

/**
 * 多层级子 Agent 的硬上限。
 *
 * <p>只约束真正会耗尽资源的维度：树深、同树同时存活数量和收尾轮数。
 * 累计创建数与直系子节点数不再作为配额。</p>
 *
 * <p>这些值刻意不做配置项，避免通过配置组合重新制造无界递归或线程饥饿。</p>
 */
public final class SubAgentTreeLimits {

    public static final int MAX_DELEGATION_DEPTH = 2;
    public static final int MAX_ALIVE_AGENTS_PER_TREE = 10;
    public static final int MAX_CLOSING_TURNS = 5;

    private SubAgentTreeLimits() {
    }
}
