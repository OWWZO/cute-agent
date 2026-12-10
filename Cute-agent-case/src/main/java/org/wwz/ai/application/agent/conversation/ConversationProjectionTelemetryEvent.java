package org.wwz.ai.application.agent.conversation;

/**
 * 会话行投影的轻量遥测事件。
 *
 * <p>case 层不直接依赖 Micrometer；这里只描述“发生了什么”，
 * 由 app 层的指标适配器决定指标名和标签。</p>
 */
public record ConversationProjectionTelemetryEvent(Metric metric, String reason, long count) {

    public ConversationProjectionTelemetryEvent(Metric metric, String reason) {
        this(metric, reason, 1L);
    }

    public enum Metric {
        ROWS_STREAM_OPENED,
        RESYNC,
        PROTOCOL_MISMATCH,
        DUPLICATE_ROW
    }
}
