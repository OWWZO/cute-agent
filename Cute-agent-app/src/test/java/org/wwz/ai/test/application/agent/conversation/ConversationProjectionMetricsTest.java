package org.wwz.ai.test.application.agent.conversation;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import org.wwz.ai.application.agent.conversation.ConversationProjectionTelemetryEvent;
import org.wwz.ai.config.cute.ConversationProjectionMetrics;

public class ConversationProjectionMetricsTest {

    @Test
    public void telemetryEventsBecomeReasonTaggedCounters() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        @SuppressWarnings("unchecked")
        ObjectProvider<io.micrometer.core.instrument.MeterRegistry> provider =
                Mockito.mock(ObjectProvider.class);
        Mockito.when(provider.getIfAvailable()).thenReturn(registry);
        ConversationProjectionMetrics metrics = new ConversationProjectionMetrics(provider);

        metrics.onTelemetry(new ConversationProjectionTelemetryEvent(
                ConversationProjectionTelemetryEvent.Metric.RESYNC, "completed"));
        metrics.onTelemetry(new ConversationProjectionTelemetryEvent(
                ConversationProjectionTelemetryEvent.Metric.DUPLICATE_ROW, "cold", 3L));

        Assert.assertEquals(1.0,
                registry.get("conversation.resync").tag("reason", "completed")
                        .counter().count(), 0.0);
        Assert.assertEquals(3.0,
                registry.get("conversation.duplicate.row").tag("reason", "cold")
                        .counter().count(), 0.0);
    }
}
