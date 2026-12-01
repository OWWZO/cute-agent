package org.wwz.ai.domain.agent.adapter.port;

/**
 * 后台任务父工具卡实时更新事件。
 */
public record BackgroundTaskUiSettlementEvent(
        String sessionId,
        String parentRequestId,
        String parentToolUseId,
        String taskId,
        String status,
        String errorMsg,
        String childSessionId,
        String childRequestId,
        Long finishedAt) {
}
