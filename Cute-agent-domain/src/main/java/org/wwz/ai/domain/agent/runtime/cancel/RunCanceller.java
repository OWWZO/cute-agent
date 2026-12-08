package org.wwz.ai.domain.agent.runtime.cancel;

/**
 * 统一停止入口：喊一声（置取消信号）、关火（资源中止钩子）、记账（提交结算）。
 * <p><b>不中断 Agent 逻辑线程。</b></p>
 */
public interface RunCanceller {

    CancelResult cancel(CancelRequest request);
}
