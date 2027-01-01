package org.wwz.ai.domain.agent.runtime.cancel;

/**
 * 停止范围。两个入口只是参数不同，之后走同一条取消/结算链路。
 */
public enum CancelScope {

    /** 整棵 run 树：用户点停止。取消令牌沿父链透传到所有后代。 */
    ROOT,

    /** 单个 Agent：只停目标本身（内部精确停止用）。 */
    AGENT,

    /** 目标及其全部后代：task_stop 整树取消，范围由 ancestors 闭包定。 */
    SUBTREE
}
