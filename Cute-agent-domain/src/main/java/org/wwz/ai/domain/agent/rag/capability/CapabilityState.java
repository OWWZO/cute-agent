package org.wwz.ai.domain.agent.rag.capability;

/**
 * 运行期能力状态。
 *
 * <p>配置里的 {@code enable} 只表达“想不想用”；这里表达“现在能不能用”。</p>
 */
public enum CapabilityState {
    /** 已初始化成功，查询链路可以使用。 */
    AVAILABLE,
    /** 暂时不可用，但已安排重试；查询链路应走降级路径。 */
    DEGRADED,
    /** 配置关闭或永久失败，不再重试；查询链路必须跳过。 */
    DISABLED
}
