package org.wwz.ai.infrastructure.mcp.client;

import io.modelcontextprotocol.modern.client.SubscriptionEvent;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.infrastructure.mcp.model.McpServerDescriptor;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;

import java.util.concurrent.atomic.AtomicInteger;

public class McpModernSubscriptionTest {

    @Test
    public void listChangedEventsNotifyOnlyTheOwningService() {
        AtomicInteger targetRefreshes = new AtomicInteger();
        AtomicInteger otherRefreshes = new AtomicInteger();
        McpServerDescriptor target = descriptor("target", targetRefreshes);
        McpServerDescriptor other = descriptor("other", otherRefreshes);

        Flux<SubscriptionEvent> events = Flux.just(
                Mockito.mock(SubscriptionEvent.ToolsListChanged.class),
                Mockito.mock(SubscriptionEvent.PromptsListChanged.class),
                Mockito.mock(SubscriptionEvent.ResourcesListChanged.class),
                Mockito.mock(SubscriptionEvent.Subscribed.class));

        Disposable subscription = McpClientFactory.subscribeModernListChangeEvents(target, events);

        Assert.assertNotNull(subscription);
        Assert.assertEquals(3, targetRefreshes.get());
        Assert.assertEquals(0, otherRefreshes.get());
        subscription.dispose();
    }

    @Test
    public void releasingModernSubscriptionIsIdempotent() {
        Disposable subscription = Mockito.mock(Disposable.class);
        Mockito.when(subscription.isDisposed()).thenReturn(false);
        McpClientRuntime runtime = McpClientRuntime.builder()
                .modernSubscription(subscription)
                .build();

        runtime.releaseModernSubscription();
        runtime.releaseModernSubscription();

        Mockito.verify(subscription, Mockito.times(1)).dispose();
    }

    private static McpServerDescriptor descriptor(String mcpId, AtomicInteger refreshes) {
        return McpServerDescriptor.builder()
                .mcpId(mcpId)
                .serverKey(mcpId)
                .listChangeListener(refreshes::incrementAndGet)
                .build();
    }
}
