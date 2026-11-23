package org.wwz.ai.infrastructure.mcp.registry;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;

import java.time.Instant;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

public class McpCooldownProbeSchedulerTest {

    @Test
    public void duplicateSchedulesReplaceThePendingProbeForTheSameService() {
        ScheduledExecutorService executor = Mockito.mock(ScheduledExecutorService.class);
        ScheduledFuture<?> first = future();
        ScheduledFuture<?> second = future();
        Mockito.doReturn(first, second).when(executor).schedule(
                Mockito.any(Runnable.class), Mockito.anyLong(), Mockito.eq(TimeUnit.MILLISECONDS));
        McpCooldownProbeScheduler scheduler = new McpCooldownProbeScheduler(executor);

        scheduler.schedule("filesystem", Instant.now().plusSeconds(10), () -> {
        });
        scheduler.schedule("filesystem", Instant.now().plusSeconds(10), () -> {
        });

        Mockito.verify(first).cancel(false);
        Assert.assertSame(second, pending(scheduler, "filesystem"));

        scheduler.cancel("filesystem");
        Mockito.verify(second).cancel(false);
    }

    @Test
    public void closeCancelsAllPendingProbes() {
        ScheduledExecutorService executor = Mockito.mock(ScheduledExecutorService.class);
        ScheduledFuture<?> future = future();
        Mockito.doReturn(future).when(executor).schedule(
                Mockito.any(Runnable.class), Mockito.anyLong(), Mockito.eq(TimeUnit.MILLISECONDS));
        McpCooldownProbeScheduler scheduler = new McpCooldownProbeScheduler(executor);
        scheduler.schedule("filesystem", Instant.now().plusSeconds(10), () -> {
        });

        scheduler.close();

        Mockito.verify(future).cancel(false);
        Mockito.verify(executor).shutdownNow();
    }

    private static ScheduledFuture<?> future() {
        ScheduledFuture<?> future = Mockito.mock(ScheduledFuture.class);
        Mockito.when(future.isDone()).thenReturn(false);
        return future;
    }

    private static Object pending(McpCooldownProbeScheduler scheduler, String mcpId) {
        try {
            java.lang.reflect.Field field = McpCooldownProbeScheduler.class.getDeclaredField("probes");
            field.setAccessible(true);
            return ((java.util.Map<?, ?>) field.get(scheduler)).get(mcpId);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
