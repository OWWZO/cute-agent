package org.wwz.ai.domain.agent.runtime.cancel;

/**
 * 停止结果：只描述「取消信号是否首次置位」，不等待 worker 退出或结算完成。
 */
public record CancelResult(boolean cancelled,
                           int cancelledRuns,
                           String message) {
}
