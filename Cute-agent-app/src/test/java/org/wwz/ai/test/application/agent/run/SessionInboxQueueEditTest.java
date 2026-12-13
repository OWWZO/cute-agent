package org.wwz.ai.test.application.agent.run;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.application.agent.run.SessionInboxQueueApplicationService;
import org.wwz.ai.domain.agent.adapter.port.BackgroundTaskWakePort;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxItem;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPayloads;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPort;

import java.util.Map;

public class SessionInboxQueueEditTest {

    @Test
    public void editReturnsFullTextAndCancelsPendingItem() {
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        String fullText = "这是一个超过八十字预览上限的完整消息，编辑时必须原样回填，"
                + "不能只用截断后的 preview，否则用户会静默丢掉后半句和附件说明。";
        SessionInboxItem item = SessionInboxItem.builder()
                .id(7L)
                .sessionId("sess-edit")
                .kind(SessionInboxItem.KIND_USER_MESSAGE)
                .state(SessionInboxItem.STATE_PENDING)
                .payloadJson(SessionInboxPayloads.userMessage(fullText))
                .build();
        Mockito.when(inbox.findItem("sess-edit", 7L)).thenReturn(item);
        Mockito.when(inbox.cancelPending("sess-edit", 7L)).thenReturn(true);

        Map<String, Object> result = service(inbox).edit("sess-edit", 7L);

        Assert.assertEquals(true, result.get("accepted"));
        Assert.assertEquals(fullText, result.get("text"));
        Mockito.verify(inbox).cancelPending("sess-edit", 7L);
    }

    @Test
    public void editRejectsClaimedItemWithoutCancelling() {
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        SessionInboxItem item = SessionInboxItem.builder()
                .id(8L)
                .sessionId("sess-edit")
                .kind(SessionInboxItem.KIND_USER_MESSAGE)
                .state(SessionInboxItem.STATE_CLAIMED)
                .payloadJson(SessionInboxPayloads.userMessage("已经被接入"))
                .build();
        Mockito.when(inbox.findItem("sess-edit", 8L)).thenReturn(item);

        Map<String, Object> result = service(inbox).edit("sess-edit", 8L);

        Assert.assertEquals(false, result.get("accepted"));
        Mockito.verify(inbox, Mockito.never()).cancelPending("sess-edit", 8L);
    }

    @Test
    public void retryFailedRequeuesAndSchedulesWake() {
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        BackgroundTaskWakePort wakePort = Mockito.mock(BackgroundTaskWakePort.class);
        SessionInboxItem item = SessionInboxItem.builder()
                .id(9L)
                .sessionId("sess-retry")
                .kind(SessionInboxItem.KIND_USER_MESSAGE)
                .state(SessionInboxItem.STATE_FAILED)
                .payloadJson(SessionInboxPayloads.userMessage("重试我"))
                .build();
        Mockito.when(inbox.findItem("sess-retry", 9L)).thenReturn(item);
        Mockito.when(inbox.retryFailed("sess-retry", 9L)).thenReturn(true);
        Mockito.when(wakePort.onInboxChanged("sess-retry")).thenReturn(true);

        SessionInboxQueueApplicationService service = service(inbox);
        ReflectionTestUtils.setField(service, "backgroundTaskWakePort", wakePort);
        Map<String, Object> result = service.retry("sess-retry", 9L);

        Assert.assertEquals(true, result.get("accepted"));
        Assert.assertEquals(SessionInboxItem.STATE_PENDING, result.get("state"));
        Assert.assertEquals(true, result.get("wakeScheduled"));
        Mockito.verify(inbox).retryFailed("sess-retry", 9L);
    }

    private SessionInboxQueueApplicationService service(SessionInboxPort inbox) {
        SessionInboxQueueApplicationService service = new SessionInboxQueueApplicationService();
        ReflectionTestUtils.setField(service, "sessionInboxPort", inbox);
        return service;
    }
}
