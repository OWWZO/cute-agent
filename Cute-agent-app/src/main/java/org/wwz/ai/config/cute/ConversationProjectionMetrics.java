package org.wwz.ai.config.cute;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.wwz.ai.application.agent.conversation.ConversationProjectionTelemetryEvent;

/**
 * 会话行投影 Micrometer 指标。
 *
 * <p>指标是可丢弃的观测数据，不影响投影与业务事实。没有 MeterRegistry 时静默降级。</p>
 */
@Component
public class ConversationProjectionMetrics {

    private final MeterRegistry registry;

    public ConversationProjectionMetrics(ObjectProvider<MeterRegistry> registryProvider) {
        this.registry = registryProvider.getIfAvailable();
    }

    @EventListener
    public void onTelemetry(ConversationProjectionTelemetryEvent event) {
        if (registry == null || event == null || event.metric() == null) {
            return;
        }
        String reason = StringUtils.defaultIfBlank(event.reason(), "unknown");
        Counter.builder(name(event.metric()))
                .tag("reason", reason)
                .register(registry)
                .increment(Math.max(1L, event.count()));
    }

    private String name(ConversationProjectionTelemetryEvent.Metric metric) {
        return switch (metric) {
            case ROWS_STREAM_OPENED -> "conversation.rows.stream.opened";
            case RESYNC -> "conversation.resync";
            case PROTOCOL_MISMATCH -> "conversation.protocol.mismatch";
            case DUPLICATE_ROW -> "conversation.duplicate.row";
        };
    }
}
