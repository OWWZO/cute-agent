package org.wwz.ai.application.hotspot.operations;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.wwz.ai.application.hotspot.job.HotspotJobDispatcher;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

public class HotspotWorkerLifecycleTest {

    private HotspotHeartbeatService heartbeatService;
    private HotspotJobDispatcher dispatcher;
    private HotspotWorkerLifecycle lifecycle;

    @Before
    public void setUp() {
        heartbeatService = mock(HotspotHeartbeatService.class);
        dispatcher = mock(HotspotJobDispatcher.class);
        HotspotProperties properties = new HotspotProperties();
        properties.getWorker().setGracefulShutdownSeconds(1);
        lifecycle = new HotspotWorkerLifecycle(heartbeatService, properties, dispatcher);
    }

    @Test
    public void idleWaitTracksInFlightWork() {
        Assert.assertTrue(lifecycle.tryBeginWork());
        Assert.assertEquals(1, lifecycle.inFlight());
        Assert.assertFalse(lifecycle.awaitIdle(Duration.ofMillis(10)));

        lifecycle.endWork();

        Assert.assertEquals(0, lifecycle.inFlight());
        Assert.assertTrue(lifecycle.awaitIdle(Duration.ofMillis(100)));
    }

    @Test
    public void shutdownStopsNewWorkAndWaitsForInFlightBatch() throws Exception {
        Assert.assertTrue(lifecycle.tryBeginWork());
        CompletableFuture<Void> shutdown = CompletableFuture.runAsync(lifecycle::shutdown);
        waitUntilStoppedAccepting();

        Assert.assertFalse(lifecycle.tryBeginWork());
        Assert.assertTrue(lifecycle.isDraining());
        Assert.assertFalse(shutdown.isDone());
        verify(dispatcher, never()).shutdown();

        lifecycle.endWork();
        shutdown.get(3, TimeUnit.SECONDS);

        Assert.assertFalse(lifecycle.isRunning());
        Assert.assertFalse(lifecycle.isDraining());
        verify(heartbeatService).beatNow();
        verify(dispatcher).shutdown();
    }

    @Test
    public void repeatedShutdownIsNoOp() {
        lifecycle.shutdown();
        lifecycle.shutdown();

        verify(heartbeatService).beatNow();
        verify(dispatcher).shutdown();
    }

    @Test
    public void contextCloseStopsNewWorkWithoutSkippingDrain() throws Exception {
        Assert.assertTrue(lifecycle.tryBeginWork());
        lifecycle.onContextClosed();
        Assert.assertFalse(lifecycle.isRunning());
        Assert.assertFalse(lifecycle.tryBeginWork());
        Assert.assertTrue(lifecycle.isDraining());

        CompletableFuture<Void> shutdown = CompletableFuture.runAsync(lifecycle::shutdown);
        Assert.assertFalse(shutdown.isDone());
        lifecycle.endWork();
        shutdown.get(3, TimeUnit.SECONDS);

        verify(heartbeatService).beatNow();
        verify(dispatcher).shutdown();
    }

    private void waitUntilStoppedAccepting() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (lifecycle.isRunning() && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        Assert.assertFalse("shutdown should stop accepting work", lifecycle.isRunning());
    }
}
