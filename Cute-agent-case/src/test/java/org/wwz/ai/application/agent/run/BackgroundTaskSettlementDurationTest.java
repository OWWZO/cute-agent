package org.wwz.ai.application.agent.run;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;

public class BackgroundTaskSettlementDurationTest {

    @Test
    public void resolveTotalDurationMsFallsBackToTaskTimeline() {
        RuntimeBackgroundTask task = RuntimeBackgroundTask.builder()
                .id("task-duration-null")
                .startedAtMs(1_000L)
                .endedAtMs(1_250L)
                .totalDurationMs(null)
                .build();

        long resolved = invokeResolveTotalDurationMs(task);

        Assert.assertEquals(250L, resolved);
    }

    @Test
    public void resolveTotalDurationMsReturnsZeroWithoutTimeline() {
        RuntimeBackgroundTask task = RuntimeBackgroundTask.builder()
                .id("task-duration-missing")
                .startedAtMs(0L)
                .totalDurationMs(null)
                .build();

        long resolved = invokeResolveTotalDurationMs(task);

        Assert.assertEquals(0L, resolved);
    }

    private static long invokeResolveTotalDurationMs(RuntimeBackgroundTask task) {
        try {
            var method = BackgroundTaskAutoContinuationApplicationService.class
                    .getDeclaredMethod("resolveTotalDurationMs", RuntimeBackgroundTask.class);
            method.setAccessible(true);
            return (Long) method.invoke(null, task);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
