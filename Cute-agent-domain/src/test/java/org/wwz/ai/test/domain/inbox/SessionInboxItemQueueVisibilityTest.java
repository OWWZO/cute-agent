package org.wwz.ai.test.domain.inbox;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxItem;

/**
 * “待处理消息”只展示尚未被当前 run 接管的消息。
 */
public class SessionInboxItemQueueVisibilityTest {

    @Test
    public void claimedIsOutstandingButNotQueueVisible() {
        SessionInboxItem claimed = item(SessionInboxItem.STATE_CLAIMED);

        Assert.assertTrue(claimed.isOutstanding());
        Assert.assertFalse(claimed.isQueueVisible());
    }

    @Test
    public void pendingHeldAndFailedRemainQueueVisible() {
        Assert.assertTrue(item(SessionInboxItem.STATE_PENDING).isQueueVisible());
        Assert.assertTrue(item(SessionInboxItem.STATE_HELD).isQueueVisible());
        Assert.assertTrue(item(SessionInboxItem.STATE_FAILED).isQueueVisible());
    }

    @Test
    public void deliveredAndCancelledAreNotQueueVisible() {
        Assert.assertFalse(item(SessionInboxItem.STATE_DELIVERED).isQueueVisible());
        Assert.assertFalse(item(SessionInboxItem.STATE_CANCELLED).isQueueVisible());
    }

    private SessionInboxItem item(String state) {
        return SessionInboxItem.builder()
                .sessionId("session-1")
                .kind(SessionInboxItem.KIND_USER_MESSAGE)
                .visibility(SessionInboxItem.VISIBILITY_ALL)
                .state(state)
                .build();
    }
}
