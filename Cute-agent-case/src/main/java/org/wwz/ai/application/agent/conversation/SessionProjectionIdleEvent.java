package org.wwz.ai.application.agent.conversation;

/**
 * 会话最后一个展示观察流关闭时发布；工作区 watcher 等会话级资源据此释放。
 */
public record SessionProjectionIdleEvent(String sessionId) {
}
