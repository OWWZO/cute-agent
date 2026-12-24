package org.wwz.ai.application.hotspot.operations;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.hotspot.publication.HotspotPrerenderPort;

public class HotspotPrerenderJobTest {

    @Test
    public void scheduledRunDelegatesAndReturnsPortResult() {
        HotspotPrerenderJob job = new HotspotPrerenderJob(
                () -> new HotspotPrerenderPort.PrerenderResult(true, 3, 1, "ok"));

        HotspotPrerenderPort.PrerenderResult result = job.runScheduled();

        Assert.assertTrue(result.enabled());
        Assert.assertEquals(3, result.rendered());
        Assert.assertEquals(1, result.failed());
        Assert.assertEquals("ok", result.note());
    }

    @Test
    public void failureKeepsSpaFallbackInsteadOfPropagating() {
        HotspotPrerenderJob job = new HotspotPrerenderJob(() -> {
            throw new IllegalStateException("browser missing");
        });

        HotspotPrerenderPort.PrerenderResult result = job.runScheduled();

        Assert.assertTrue(result.enabled());
        Assert.assertEquals(0, result.rendered());
        Assert.assertEquals(0, result.failed());
        Assert.assertEquals("failed", result.note());
    }
}
