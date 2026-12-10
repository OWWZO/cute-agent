package org.wwz.ai.domain.agent.runtime.inbox;

/**
 * Inbox 写入后的失效通知，不是业务事实。
 *
 * <p>会话投影收到后重读 Inbox 并刷新 {@code state.queue}；没有活投影时
 * 只失效冷缓存，下次快照自然带上最新队列。</p>
 */
public record SessionInboxChangedEvent(String sessionId) {
}
