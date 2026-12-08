package org.wwz.ai.domain.agent.runtime.cancel;

/**
 * 停止范围。两个入口只是参数不同，之后走同一条取消/结算链路。
 */
public enum CancelScope {

    /** 整棵 run 树：用户点停止。取消令牌沿父链透传到所有后代。 */
    ROOT,

    /** 单个 Agent：TaskStop 默认只停目标，不级联到它的后代。 */
    AGENT,

    /** 目标及其运行中的后代：TaskStop(recursive=true)。 */
    SUBTREE
}
