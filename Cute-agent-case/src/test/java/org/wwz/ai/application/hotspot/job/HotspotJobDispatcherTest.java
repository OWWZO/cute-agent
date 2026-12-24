package org.wwz.ai.application.hotspot.job;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.model.Job;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class HotspotJobDispatcherTest {

    private HotspotJobQueuePort queue;
    private HotspotJobHandler handler;

    @Before
    public void setUp() {
        queue = mock(HotspotJobQueuePort.class);
        handler = mock(HotspotJobHandler.class);
        when(handler.queue()).thenReturn("collect");
    }

    @Test
    public void successfulJobIsMarkedSucceeded() throws Exception {
        Job job = job(1L, 1, 5);
        when(queue.claimNext(eq("collect"), eq("worker-1"), any(Duration.class)))
                .thenReturn(Optional.of(job));
        HotspotJobDispatcher dispatcher = new HotspotJobDispatcher(queue, List.of(handler));

        Assert.assertTrue(dispatcher.dispatchOnce("worker-1", Duration.ofSeconds(30)));
        verify(handler).handle(job);
        verify(queue).succeed(1L, "worker-1", 1);
        verify(queue, never()).fail(anyLong(), anyString(), anyInt(), anyInt(), anyString(), any(Instant.class));
    }

    @Test
    public void failedJobRetriesWithBackoff() throws Exception {
        Job job = job(2L, 1, 5);
        when(queue.claimNext(eq("collect"), eq("worker-1"), any(Duration.class)))
                .thenReturn(Optional.of(job));
        doThrow(new IllegalStateException("boom")).when(handler).handle(job);
        HotspotJobDispatcher dispatcher = new HotspotJobDispatcher(queue, List.of(handler));

        Assert.assertTrue(dispatcher.dispatchOnce("worker-1", Duration.ofSeconds(30)));
        verify(queue).fail(eq(2L), eq("worker-1"), eq(1), eq(5), eq("boom"), any(Instant.class));
        verify(queue, never()).succeed(2L, "worker-1", 1);
    }

    @Test
    public void exhaustedJobIsMarkedDead() throws Exception {
        Job job = job(3L, 5, 5);
        when(queue.claimNext(eq("collect"), eq("worker-1"), any(Duration.class)))
                .thenReturn(Optional.of(job));
        doThrow(new IllegalStateException("boom")).when(handler).handle(job);
        HotspotJobDispatcher dispatcher = new HotspotJobDispatcher(queue, List.of(handler));

        Assert.assertTrue(dispatcher.dispatchOnce("worker-1", Duration.ofSeconds(30)));
        verify(queue).fail(eq(3L), eq("worker-1"), eq(5), eq(5), eq("boom"), any(Instant.class));
    }

    @Test
    public void duplicateQueueHandlersAreRejected() {
        HotspotJobHandler duplicate = mock(HotspotJobHandler.class);
        when(duplicate.queue()).thenReturn("collect");

        try {
            new HotspotJobDispatcher(queue, List.of(handler, duplicate));
            Assert.fail("expected duplicate handler rejection");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("collect"));
        }
    }

    private static Job job(Long id, int attempts, int maxAttempts) {
        return Job.builder()
                .id(id)
                .queue("collect")
                .attempts(attempts)
                .maxAttempts(maxAttempts)
                .build();
    }
}
