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

        Instant before = Instant.now();
        Assert.assertTrue(dispatcher.dispatchOnce("worker-1", Duration.ofSeconds(30)));
        org.mockito.ArgumentCaptor<Instant> availableAt =
                org.mockito.ArgumentCaptor.forClass(Instant.class);
        verify(queue).fail(eq(2L), eq("worker-1"), eq(1), eq(5), eq("boom"),
                availableAt.capture());
        // 首次退避约 30 秒，须跨过上游短暂抖动而非十秒级连撞。
        Assert.assertFalse(availableAt.getValue().isBefore(before.plusSeconds(25)));
        Assert.assertFalse(availableAt.getValue().isAfter(before.plusSeconds(40)));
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

    @Test
    public void backloggedQueueDoesNotStarveFetchQueue() throws Exception {
        HotspotJobHandler analyze = mock(HotspotJobHandler.class);
        when(analyze.queue()).thenReturn(HotspotQueues.CONTENT_ANALYZE);
        HotspotJobHandler fetch = mock(HotspotJobHandler.class);
        when(fetch.queue()).thenReturn(HotspotQueues.SOURCES_FETCH);
        Job analyzeJob = Job.builder().id(10L).queue(HotspotQueues.CONTENT_ANALYZE)
                .attempts(1).maxAttempts(5).build();
        Job fetchJob = Job.builder().id(11L).queue(HotspotQueues.SOURCES_FETCH)
                .attempts(1).maxAttempts(5).build();
        when(queue.claimNext(eq(HotspotQueues.CONTENT_ANALYZE), eq("worker-1"), any(Duration.class)))
                .thenReturn(Optional.of(analyzeJob));
        when(queue.claimNext(eq(HotspotQueues.SOURCES_FETCH), eq("worker-1"), any(Duration.class)))
                .thenReturn(Optional.of(fetchJob));
        // 注入顺序故意把分析排前面，调度顺序不应受注入顺序影响。
        HotspotJobDispatcher dispatcher = new HotspotJobDispatcher(queue, List.of(analyze, fetch));

        Assert.assertTrue(dispatcher.dispatchOnce("worker-1", Duration.ofSeconds(30)));
        Assert.assertTrue(dispatcher.dispatchOnce("worker-1", Duration.ofSeconds(30)));
        verify(fetch).handle(fetchJob);
        verify(analyze).handle(analyzeJob);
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
