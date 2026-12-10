package org.wwz.ai.test.application;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.application.agent.conversation.ProjectionResumeDecider;

public class ProjectionResumeDeciderTest {

    @Test
    public void noLiveProjectionUsesColdReplay() {
        ProjectionResumeDecider.Decision decision =
                ProjectionResumeDecider.decide(false, false, false);

        Assert.assertEquals(ProjectionResumeDecider.Action.COLD_SNAPSHOT, decision.action());
        Assert.assertEquals("no_live", decision.reason());
    }

    @Test
    public void emptyLiveProjectionMustResyncFromLedger() {
        ProjectionResumeDecider.Decision decision =
                ProjectionResumeDecider.decide(true, true, false);

        Assert.assertEquals(ProjectionResumeDecider.Action.RESYNC_LIVE, decision.action());
        Assert.assertEquals("empty_projection", decision.reason());
    }

    @Test
    public void emptyProjectionTakesPrecedenceOverCompletedFlag() {
        ProjectionResumeDecider.Decision decision =
                ProjectionResumeDecider.decide(true, true, true);

        Assert.assertEquals(ProjectionResumeDecider.Action.RESYNC_LIVE, decision.action());
        Assert.assertEquals("empty_projection", decision.reason());
    }

    @Test
    public void completedLiveProjectionMustResyncBeforeReuse() {
        ProjectionResumeDecider.Decision decision =
                ProjectionResumeDecider.decide(true, false, true);

        Assert.assertEquals(ProjectionResumeDecider.Action.RESYNC_LIVE, decision.action());
        Assert.assertEquals("completed", decision.reason());
    }

    @Test
    public void runningLiveProjectionCanBeReused() {
        ProjectionResumeDecider.Decision decision =
                ProjectionResumeDecider.decide(true, false, false);

        Assert.assertEquals(ProjectionResumeDecider.Action.LIVE_SNAPSHOT, decision.action());
        Assert.assertEquals("live", decision.reason());
    }
}
