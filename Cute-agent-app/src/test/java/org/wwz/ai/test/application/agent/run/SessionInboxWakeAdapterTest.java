package org.wwz.ai.test.application.agent.run;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.application.agent.run.BackgroundTaskAutoContinuationApplicationService;
import org.wwz.ai.application.agent.run.BackgroundTaskWakeAdapter;
import org.wwz.ai.application.agent.run.SessionYieldGate;
import org.wwz.ai.application.agent.stream.SessionProjectionRegistry;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.runtime.cancel.ActiveAgentRunRegistry;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPort;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxItem;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Collection;
import java.util.function.Consumer;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class SessionInboxWakeAdapterTest {

    @Test
    public void resumeHeldBypassesStoppedSessionPause() {
        String sessionId = "sess-resume-held";
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        when(inbox.hasDeliverableKind(sessionId, "USER_MESSAGE")).thenReturn(true);
        when(inbox.hasHeldUserMessage(sessionId)).thenReturn(true);
        when(inbox.peekFirstDeliverableUserText(sessionId)).thenReturn("继续处理");

        IExecutionLedgerReadRepository readRepository = Mockito.mock(IExecutionLedgerReadRepository.class);
        when(readRepository.querySessionEntity(sessionId)).thenReturn(
                DialogueSession.builder()
                        .sessionId(sessionId)
                        .userId("user-1")
                        .status(ExecutionLedgerConstants.STATUS_STOPPED)
                        .build());

        BackgroundTaskAutoContinuationApplicationService continuation =
                Mockito.mock(BackgroundTaskAutoContinuationApplicationService.class);
        when(continuation.dispatchWake(
                eq(sessionId), any(), eq("user_inbox"), eq("继续处理"), any(Consumer.class)))
                .thenReturn(true);

        CuteConfig config = new CuteConfig();
        config.setBackgroundAutoContinuation(true);
        config.setBackgroundAutoContinuationDelayMs(0L);
        BackgroundTaskWakeAdapter adapter = new BackgroundTaskWakeAdapter(
                new ActiveAgentRunRegistry(),
                new SessionYieldGate() {
                    @Override
                    public boolean hasOpenYield(String ignoredSessionId) {
                        return false;
                    }
                },
                continuation,
                new SessionProjectionRegistry(),
                config);
        ReflectionTestUtils.setField(adapter, "sessionInboxPort", inbox);
        ReflectionTestUtils.setField(adapter, "executionLedgerReadRepository", readRepository);

        try {
            Assert.assertTrue(adapter.resumeHeld(sessionId));
            verify(continuation, timeout(1000)).dispatchWake(
                    eq(sessionId), any(), eq("user_inbox"), eq("继续处理"), any(Consumer.class));
        } finally {
            adapter.shutdown();
        }
    }

    @Test
    public void userInboxPendingSchedulesWakeWithDisplayQuery() {
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        when(inbox.hasHeldUserMessage("sess-user-wake")).thenReturn(false);
        when(inbox.hasDeliverableKind("sess-user-wake", "USER_MESSAGE")).thenReturn(true);
        when(inbox.peekFirstDeliverableUserText("sess-user-wake")).thenReturn("继续处理");

        BackgroundTaskAutoContinuationApplicationService continuation =
                Mockito.mock(BackgroundTaskAutoContinuationApplicationService.class);
        when(continuation.dispatchWake(
                eq("sess-user-wake"), any(), eq("user_inbox"), eq("继续处理"), any(Consumer.class)))
                .thenReturn(true);

        CuteConfig config = new CuteConfig();
        config.setBackgroundAutoContinuation(true);
        config.setBackgroundAutoContinuationDelayMs(0L);
        BackgroundTaskWakeAdapter adapter = new BackgroundTaskWakeAdapter(
                new ActiveAgentRunRegistry(),
                new SessionYieldGate() {
                    @Override
                    public boolean hasOpenYield(String ignoredSessionId) {
                        return false;
                    }
                },
                continuation,
                new SessionProjectionRegistry(),
                config);
        ReflectionTestUtils.setField(adapter, "sessionInboxPort", inbox);

        try {
            adapter.onInboxChanged("sess-user-wake");
            verify(continuation, timeout(1000)).dispatchWake(
                    eq("sess-user-wake"), any(), eq("user_inbox"), eq("继续处理"), any(Consumer.class));
        } finally {
            adapter.shutdown();
        }
    }

    @Test
    public void settlementQueriesPausedStateOnlyOnce() {
        String sessionId = "sess-single-query";
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        when(inbox.hasDeliverableKind(sessionId, "USER_MESSAGE")).thenReturn(true);
        IExecutionLedgerReadRepository readRepository = Mockito.mock(IExecutionLedgerReadRepository.class);
        when(readRepository.querySessionEntity(sessionId))
                .thenReturn(DialogueSession.builder().sessionId(sessionId).userId("user-1").build());

        CuteConfig config = new CuteConfig();
        config.setBackgroundAutoContinuation(true);
        config.setBackgroundAutoContinuationDelayMs(3_600_000L);
        BackgroundTaskWakeAdapter adapter = new BackgroundTaskWakeAdapter(
                new ActiveAgentRunRegistry(),
                new SessionYieldGate() {
                    @Override
                    public boolean hasOpenYield(String ignoredSessionId) {
                        return false;
                    }
                },
                Mockito.mock(BackgroundTaskAutoContinuationApplicationService.class),
                new SessionProjectionRegistry(),
                config);
        ReflectionTestUtils.setField(adapter, "sessionInboxPort", inbox);
        ReflectionTestUtils.setField(adapter, "executionLedgerReadRepository", readRepository);

        try {
            adapter.onRunSettled(sessionId);
            verify(readRepository, times(1)).querySessionEntity(sessionId);
        } finally {
            adapter.shutdown();
        }
    }

    @Test
    public void wakeSettlementReleasesOnlyUnackedClaimedItems() throws Exception {
        String sessionId = "sess-wake-release";
        String requestId = "req-wake-release";
        SessionInboxItem unacked = SessionInboxItem.builder().id(2L).sessionId(sessionId).build();
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        when(inbox.releaseClaimsForRetry(
                sessionId, requestId, List.of(2L),
                "WAKE_RUN_SETTLED", "唤醒轮收口前未投递 Inbox 消息")).thenReturn(1);
        Collection<SessionInboxItem> claimedItems = List.of(unacked);
        when(inbox.hasDeliverableKind(sessionId, "USER_MESSAGE")).thenReturn(false);
        when(inbox.hasDeliverableKind(sessionId, "BACKGROUND_NOTIFICATION")).thenReturn(false);

        CuteConfig config = new CuteConfig();
        config.setBackgroundAutoContinuation(true);
        config.setBackgroundAutoContinuationDelayMs(0L);
        BackgroundTaskWakeAdapter adapter = new BackgroundTaskWakeAdapter(
                new ActiveAgentRunRegistry(),
                new SessionYieldGate() {
                    @Override
                    public boolean hasOpenYield(String ignoredSessionId) {
                        return false;
                    }
                },
                Mockito.mock(BackgroundTaskAutoContinuationApplicationService.class),
                new SessionProjectionRegistry(),
                config);
        ReflectionTestUtils.setField(adapter, "sessionInboxPort", inbox);

        try {
            Method settle = BackgroundTaskWakeAdapter.class.getDeclaredMethod(
                    "onRunSettled", String.class, String.class, Collection.class);
            settle.setAccessible(true);
            settle.invoke(adapter, sessionId, requestId, claimedItems);
            verify(inbox).releaseClaimsForRetry(
                    sessionId, requestId, List.of(2L),
                    "WAKE_RUN_SETTLED", "唤醒轮收口前未投递 Inbox 消息");
            verify(inbox, Mockito.never()).releaseClaimsForStop(
                    sessionId, requestId, List.of(2L));
        } finally {
            adapter.shutdown();
        }
    }
}
