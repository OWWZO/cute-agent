package org.wwz.ai.test.application.agent.events;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.wwz.ai.application.agent.events.EventIngestApplicationService;
import org.wwz.ai.domain.agent.adapter.port.BackgroundTaskCompletionEvent;
import org.wwz.ai.domain.agent.adapter.port.BackgroundTaskWakePort;
import org.wwz.ai.domain.agent.runtime.events.EventIngestResult;
import org.wwz.ai.domain.agent.runtime.events.ExternalEventPort;
import org.wwz.ai.domain.agent.runtime.events.ExternalEventRecord;
import org.wwz.ai.domain.agent.runtime.events.ExternalEventSubscription;
import org.wwz.ai.domain.agent.runtime.events.InboundEvent;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxItem;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPayloads;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPort;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionBackgroundTaskHub;
import org.wwz.ai.domain.agent.runtime.tasklist.TasklistPersistencePort;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class EventIngestApplicationServiceTest {

    @Test
    public void shellCompletionIsIdempotentAndWakesParentAfterInbox() {
        String parentSessionId = "sess-shell-parent-1";
        String taskId = "sh_shell_task_1";
        EventIngestApplicationService service = newService();
        ExternalEventPort eventPort = Mockito.mock(ExternalEventPort.class);
        TasklistPersistencePort taskPort = Mockito.mock(TasklistPersistencePort.class);
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        BackgroundTaskWakePort wake = Mockito.mock(BackgroundTaskWakePort.class);
        ReflectionTestUtils.setField(service, "externalEventPort", eventPort);
        ReflectionTestUtils.setField(service, "tasklistPersistencePort", taskPort);
        ReflectionTestUtils.setField(service, "sessionInboxPort", inbox);
        ReflectionTestUtils.setField(service, "backgroundTaskWakePort", wake);

        RuntimeBackgroundTask task = RuntimeBackgroundTask.builder()
                .id(taskId)
                .type(RuntimeBackgroundTask.TYPE_LOCAL_SHELL)
                .status(RuntimeBackgroundTask.STATUS_RUNNING)
                .description("pytest")
                .command("pytest")
                .parentSessionId(parentSessionId)
                .parentRequestId("req-parent-1")
                .parentToolUseId("tool-use-1")
                .startedAtMs(System.currentTimeMillis())
                .build();
        when(eventPort.insertIfAbsent(any())).thenReturn(true, false);
        when(taskPort.findBackgroundTaskById(taskId)).thenReturn(Optional.of(task));
        when(taskPort.findBackgroundTask(parentSessionId, taskId)).thenReturn(Optional.of(task));
        when(inbox.offer(any())).thenReturn(SessionInboxItem.builder()
                .id(99L)
                .sessionId(parentSessionId)
                .kind(SessionInboxItem.KIND_BACKGROUND_NOTIFICATION)
                .visibility(SessionInboxItem.VISIBILITY_MODEL_ONLY)
                .state(SessionInboxItem.STATE_PENDING)
                .idempotencyKey("background:" + taskId)
                .payloadJson("{}")
                .build());
        when(wake.onBackgroundTaskCompleted(any())).thenReturn(true);

        InboundEvent event = shellEvent("evt-shell-1", taskId, "exited", 0, "all green\n");
        EventIngestResult first = service.ingest(event, InboundEvent.TRUST_INTERNAL);
        Assert.assertEquals(EventIngestResult.STATUS_ROUTED, first.getStatus());
        Assert.assertEquals(Long.valueOf(99L), first.getInboxItemId());
        Assert.assertTrue(first.isWakeScheduled());

        ArgumentCaptor<SessionInboxItem> inboxCaptor = ArgumentCaptor.forClass(SessionInboxItem.class);
        verify(inbox, times(1)).offer(inboxCaptor.capture());
        Assert.assertEquals(SessionInboxItem.KIND_BACKGROUND_NOTIFICATION,
                inboxCaptor.getValue().getKind());
        Assert.assertEquals("background:" + taskId + ":cmd-evt-shell-1", inboxCaptor.getValue().getIdempotencyKey());
        Assert.assertTrue(inboxCaptor.getValue().getPayloadJson().contains("all green"));

        ArgumentCaptor<BackgroundTaskCompletionEvent> wakeCaptor =
                ArgumentCaptor.forClass(BackgroundTaskCompletionEvent.class);
        verify(wake, times(1)).onBackgroundTaskCompleted(wakeCaptor.capture());
        Assert.assertEquals(parentSessionId, wakeCaptor.getValue().sessionId());
        Assert.assertEquals(taskId, wakeCaptor.getValue().taskId());
        verify(eventPort).updateStatus(eq("evt-shell-1"), eq("ROUTED"), eq(parentSessionId), eq(null));

        EventIngestResult duplicate = service.ingest(event, InboundEvent.TRUST_INTERNAL);
        Assert.assertEquals(EventIngestResult.STATUS_DUPLICATE, duplicate.getStatus());
        Assert.assertTrue(duplicate.duplicate());
        verify(inbox, times(1)).offer(any());
        verify(wake, times(1)).onBackgroundTaskCompleted(any());

        RuntimeBackgroundTask settled = SessionBackgroundTaskHub.getOrCreate(
                parentSessionId, "req-parent-1", taskPort).get(taskId).orElse(null);
        Assert.assertNotNull(settled);
        Assert.assertEquals(RuntimeBackgroundTask.STATUS_COMPLETED, settled.getStatus());
        Assert.assertEquals("all green\n", settled.getOutput());
    }

    @Test
    public void shellNonZeroExitCompletesTaskWithExitCodeInOutput() {
        String parentSessionId = "sess-shell-parent-2";
        String taskId = "sh_shell_task_2";
        EventIngestApplicationService service = newService();
        ExternalEventPort eventPort = Mockito.mock(ExternalEventPort.class);
        TasklistPersistencePort taskPort = Mockito.mock(TasklistPersistencePort.class);
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        ReflectionTestUtils.setField(service, "externalEventPort", eventPort);
        ReflectionTestUtils.setField(service, "tasklistPersistencePort", taskPort);
        ReflectionTestUtils.setField(service, "sessionInboxPort", inbox);
        when(eventPort.insertIfAbsent(any())).thenReturn(true);
        RuntimeBackgroundTask task = RuntimeBackgroundTask.builder()
                .id(taskId)
                .type(RuntimeBackgroundTask.TYPE_LOCAL_SHELL)
                .status(RuntimeBackgroundTask.STATUS_RUNNING)
                .description("exit 2")
                .parentSessionId(parentSessionId)
                .parentRequestId("req-parent-2")
                .startedAtMs(System.currentTimeMillis())
                .build();
        when(taskPort.findBackgroundTaskById(taskId)).thenReturn(Optional.of(task));
        when(taskPort.findBackgroundTask(parentSessionId, taskId)).thenReturn(Optional.of(task));
        when(inbox.offer(any())).thenReturn(SessionInboxItem.builder().id(100L).build());

        EventIngestResult result = service.ingest(
                shellEvent("evt-shell-2", taskId, "exited", 2, "boom"), InboundEvent.TRUST_INTERNAL);
        Assert.assertEquals(EventIngestResult.STATUS_ROUTED, result.getStatus());
        RuntimeBackgroundTask settled = SessionBackgroundTaskHub.getOrCreate(
                parentSessionId, "req-parent-2", taskPort).get(taskId).orElse(null);
        Assert.assertNotNull(settled);
        // 非零退出码是业务结果：完成结算、无 errorMsg、退出码附输出尾部。
        Assert.assertEquals(RuntimeBackgroundTask.STATUS_COMPLETED, settled.getStatus());
        Assert.assertNull(settled.getErrorMsg());
        Assert.assertEquals("boom\n[exit_code: 2]", settled.getOutput());
    }

    @Test
    public void ttyCommandCompletionSettlesTaskEvenWhenSessionStaysIdle() {
        String parentSessionId = "sess-shell-parent-tty";
        String taskId = "sh_tty_task_1";
        EventIngestApplicationService service = newService();
        ExternalEventPort eventPort = Mockito.mock(ExternalEventPort.class);
        TasklistPersistencePort taskPort = Mockito.mock(TasklistPersistencePort.class);
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        ReflectionTestUtils.setField(service, "externalEventPort", eventPort);
        ReflectionTestUtils.setField(service, "tasklistPersistencePort", taskPort);
        ReflectionTestUtils.setField(service, "sessionInboxPort", inbox);
        when(eventPort.insertIfAbsent(any())).thenReturn(true);
        RuntimeBackgroundTask task = runningShellTask(taskId, parentSessionId, "req-tty-1");
        when(taskPort.findBackgroundTaskById(taskId)).thenReturn(Optional.of(task));
        when(taskPort.findBackgroundTask(parentSessionId, taskId)).thenReturn(Optional.of(task));
        when(inbox.offer(any())).thenReturn(SessionInboxItem.builder().id(101L).build());

        EventIngestResult result = service.ingest(
                commandShellEvent("evt-tty-1", taskId, "idle", 0, "ok\n", "command"),
                InboundEvent.TRUST_INTERNAL);

        Assert.assertEquals(EventIngestResult.STATUS_ROUTED, result.getStatus());
        RuntimeBackgroundTask settled = SessionBackgroundTaskHub.getOrCreate(
                parentSessionId, "req-tty-1", taskPort).get(taskId).orElse(null);
        Assert.assertNotNull(settled);
        Assert.assertEquals(RuntimeBackgroundTask.STATUS_COMPLETED, settled.getStatus());
        Assert.assertEquals("ok\n", settled.getOutput());
    }

    @Test
    public void ttyCommandCompletionWithNonZeroExitCompletes() {
        String parentSessionId = "sess-shell-parent-tty-2";
        String taskId = "sh_tty_task_2";
        EventIngestApplicationService service = newService();
        ExternalEventPort eventPort = Mockito.mock(ExternalEventPort.class);
        TasklistPersistencePort taskPort = Mockito.mock(TasklistPersistencePort.class);
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        ReflectionTestUtils.setField(service, "externalEventPort", eventPort);
        ReflectionTestUtils.setField(service, "tasklistPersistencePort", taskPort);
        ReflectionTestUtils.setField(service, "sessionInboxPort", inbox);
        when(eventPort.insertIfAbsent(any())).thenReturn(true);
        RuntimeBackgroundTask task = runningShellTask(taskId, parentSessionId, "req-tty-2");
        when(taskPort.findBackgroundTaskById(taskId)).thenReturn(Optional.of(task));
        when(taskPort.findBackgroundTask(parentSessionId, taskId)).thenReturn(Optional.of(task));
        when(inbox.offer(any())).thenReturn(SessionInboxItem.builder().id(102L).build());

        service.ingest(
                commandShellEvent("evt-tty-2", taskId, "idle", 7, "boom", "command"),
                InboundEvent.TRUST_INTERNAL);

        RuntimeBackgroundTask settled = SessionBackgroundTaskHub.getOrCreate(
                parentSessionId, "req-tty-2", taskPort).get(taskId).orElse(null);
        Assert.assertNotNull(settled);
        Assert.assertEquals(RuntimeBackgroundTask.STATUS_COMPLETED, settled.getStatus());
        Assert.assertNull(settled.getErrorMsg());
        Assert.assertTrue(settled.getOutput().contains("[exit_code: 7]"));
    }

    @Test
    public void unknownForegroundShellCompletionIsIgnored() {
        EventIngestApplicationService service = newService();
        ExternalEventPort eventPort = Mockito.mock(ExternalEventPort.class);
        TasklistPersistencePort taskPort = Mockito.mock(TasklistPersistencePort.class);
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        ReflectionTestUtils.setField(service, "externalEventPort", eventPort);
        ReflectionTestUtils.setField(service, "tasklistPersistencePort", taskPort);
        ReflectionTestUtils.setField(service, "sessionInboxPort", inbox);
        when(eventPort.insertIfAbsent(any())).thenReturn(true);
        when(taskPort.findBackgroundTaskById("sh_foreground_done"))
                .thenReturn(Optional.empty());

        EventIngestResult result = service.ingest(
                shellEvent("evt-shell-fg-1", "sh_foreground_done", "exited", 0, "echo ok\n"),
                InboundEvent.TRUST_INTERNAL);

        Assert.assertEquals(EventIngestResult.STATUS_IGNORED, result.getStatus());
        verify(inbox, never()).offer(any());
        verify(eventPort).updateStatus(
                "evt-shell-fg-1",
                ExternalEventRecord.STATUS_IGNORED,
                null,
                "foreground shell completion ignored: sh_foreground_done");
    }

    @Test
    public void unknownBackgroundShellCompletionFailsForRetry() {
        EventIngestApplicationService service = newService();
        ExternalEventPort eventPort = Mockito.mock(ExternalEventPort.class);
        TasklistPersistencePort taskPort = Mockito.mock(TasklistPersistencePort.class);
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        ReflectionTestUtils.setField(service, "externalEventPort", eventPort);
        ReflectionTestUtils.setField(service, "tasklistPersistencePort", taskPort);
        ReflectionTestUtils.setField(service, "sessionInboxPort", inbox);
        when(eventPort.insertIfAbsent(any())).thenReturn(true);
        when(taskPort.findBackgroundTaskById("sh_missing_background"))
                .thenReturn(Optional.empty());

        EventIngestResult result = service.ingest(
                shellEvent("evt-shell-bg-missing", "sh_missing_background",
                        "exited", 0, "late\n", true),
                InboundEvent.TRUST_INTERNAL);

        Assert.assertEquals(EventIngestResult.STATUS_FAILED, result.getStatus());
        Assert.assertTrue(result.getErrorMessage().contains("background task not found"));
        Assert.assertEquals("TASK_NOT_REGISTERED", result.getErrorCode());
        verify(inbox, never()).offer(any());
    }

    @Test
    public void externalSubscriptionRoutesToInboxAndOnlyWakesWhenConfigured() {
        EventIngestApplicationService service = newService();
        ExternalEventPort eventPort = Mockito.mock(ExternalEventPort.class);
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        BackgroundTaskWakePort wake = Mockito.mock(BackgroundTaskWakePort.class);
        ReflectionTestUtils.setField(service, "externalEventPort", eventPort);
        ReflectionTestUtils.setField(service, "sessionInboxPort", inbox);
        ReflectionTestUtils.setField(service, "backgroundTaskWakePort", wake);
        when(eventPort.insertIfAbsent(any())).thenReturn(true);
        when(eventPort.listEnabledSubscriptions("github")).thenReturn(List.of(
                ExternalEventSubscription.builder()
                        .source("github")
                        .filterJson("{\"eventType\":\"github.push\",\"repo\":\"o/r\"}")
                        .targetSessionId("sess-ext-1")
                        .deliveryMode(InboundEvent.DELIVERY_INBOX_ONLY)
                        .enabled(true)
                        .build()));
        when(inbox.offer(any())).thenReturn(SessionInboxItem.builder().id(7L).build());

        InboundEvent event = InboundEvent.builder()
                .eventId("github-delivery-1")
                .idempotencyKey("github:delivery-1")
                .source("github")
                .type("github.push")
                .occurredAtMs(System.currentTimeMillis())
                .summary("[GitHub] o/r push")
                .payloadJson("{\"repo\":\"o/r\",\"branch\":\"main\"}")
                .trustLevel(InboundEvent.TRUST_UNTRUSTED_EXTERNAL)
                .deliveryMode(InboundEvent.DELIVERY_INBOX_ONLY)
                .build();
        EventIngestResult result = service.ingest(event, InboundEvent.TRUST_UNTRUSTED_EXTERNAL);
        Assert.assertEquals(EventIngestResult.STATUS_ROUTED, result.getStatus());
        Assert.assertFalse(result.isWakeScheduled());
        verify(wake, never()).onInboxChanged(any());

        ArgumentCaptor<SessionInboxItem> captor = ArgumentCaptor.forClass(SessionInboxItem.class);
        verify(inbox).offer(captor.capture());
        SessionInboxItem item = captor.getValue();
        Assert.assertEquals(SessionInboxItem.KIND_EXTERNAL_EVENT, item.getKind());
        Assert.assertEquals(SessionInboxItem.VISIBILITY_MODEL_ONLY, item.getVisibility());
        Assert.assertEquals("ext:github:github-delivery-1:sess-ext-1", item.getIdempotencyKey());
        Assert.assertNotNull(item.getPayloadJson());
    }

    @Test
    public void externalWakeNowSubscriptionTriggersInboxWake() {
        EventIngestApplicationService service = newService();
        ExternalEventPort eventPort = Mockito.mock(ExternalEventPort.class);
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        BackgroundTaskWakePort wake = Mockito.mock(BackgroundTaskWakePort.class);
        ReflectionTestUtils.setField(service, "externalEventPort", eventPort);
        ReflectionTestUtils.setField(service, "sessionInboxPort", inbox);
        ReflectionTestUtils.setField(service, "backgroundTaskWakePort", wake);
        when(eventPort.insertIfAbsent(any())).thenReturn(true);
        when(eventPort.listEnabledSubscriptions("generic")).thenReturn(List.of(
                ExternalEventSubscription.builder()
                        .source("generic")
                        .filterJson("{\"eventType\":\"ci.failed\"}")
                        .targetSessionId("sess-ci-1")
                        .deliveryMode(InboundEvent.DELIVERY_WAKE_NOW)
                        .enabled(true)
                        .build()));
        when(inbox.offer(any())).thenReturn(SessionInboxItem.builder().id(8L).build());
        when(wake.onInboxChanged("sess-ci-1")).thenReturn(true);

        InboundEvent event = InboundEvent.builder()
                .eventId("ci-1")
                .idempotencyKey("ci-1")
                .source("generic")
                .type("ci.failed")
                .occurredAtMs(System.currentTimeMillis())
                .summary("CI build failed")
                .payloadJson("{\"build\":\"123\"}")
                .trustLevel(InboundEvent.TRUST_UNTRUSTED_EXTERNAL)
                .deliveryMode(InboundEvent.DELIVERY_INBOX_ONLY)
                .build();
        EventIngestResult result = service.ingest(event, InboundEvent.TRUST_UNTRUSTED_EXTERNAL);
        Assert.assertEquals(EventIngestResult.STATUS_ROUTED, result.getStatus());
        Assert.assertTrue(result.isWakeScheduled());
        verify(wake).onInboxChanged("sess-ci-1");
    }

    @Test
    public void untrustedExternalCannotTargetArbitrarySessionId() {
        EventIngestApplicationService service = newService();
        ExternalEventPort eventPort = Mockito.mock(ExternalEventPort.class);
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        ReflectionTestUtils.setField(service, "externalEventPort", eventPort);
        ReflectionTestUtils.setField(service, "sessionInboxPort", inbox);
        when(eventPort.insertIfAbsent(any())).thenReturn(true);
        when(eventPort.listEnabledSubscriptions("github")).thenReturn(List.of());

        InboundEvent event = InboundEvent.builder()
                .eventId("github-delivery-2")
                .idempotencyKey("github:delivery-2")
                .source("github")
                .type("github.push")
                .occurredAtMs(System.currentTimeMillis())
                .subjectSessionId("sess-hacked")
                .summary("push")
                .payloadJson("{}")
                .trustLevel(InboundEvent.TRUST_UNTRUSTED_EXTERNAL)
                .deliveryMode(InboundEvent.DELIVERY_WAKE_NOW)
                .build();
        EventIngestResult result = service.ingest(event, InboundEvent.TRUST_UNTRUSTED_EXTERNAL);
        Assert.assertEquals(EventIngestResult.STATUS_IGNORED, result.getStatus());
        verify(inbox, never()).offer(any());
    }

    @Test
    public void genericWebhookUnknownTypeIsRejected() {
        EventIngestApplicationService service = newService();
        ExternalEventPort eventPort = Mockito.mock(ExternalEventPort.class);
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        ReflectionTestUtils.setField(service, "externalEventPort", eventPort);
        ReflectionTestUtils.setField(service, "sessionInboxPort", inbox);
        when(eventPort.insertIfAbsent(any())).thenReturn(true);
        when(eventPort.listEnabledSubscriptions("generic")).thenReturn(List.of(
                ExternalEventSubscription.builder()
                        .source("generic")
                        .filterJson("{\"eventType\":\"ci.failed\"}")
                        .targetSessionId("sess-ci-1")
                        .deliveryMode(InboundEvent.DELIVERY_INBOX_ONLY)
                        .enabled(true)
                        .build()));

        InboundEvent event = InboundEvent.builder()
                .eventId("generic-unknown-1")
                .idempotencyKey("generic-unknown-1")
                .source("generic")
                .type("unknown.type")
                .occurredAtMs(System.currentTimeMillis())
                .summary("whatever")
                .payloadJson("{}")
                .trustLevel(InboundEvent.TRUST_UNTRUSTED_EXTERNAL)
                .deliveryMode(InboundEvent.DELIVERY_INBOX_ONLY)
                .build();
        EventIngestResult result = service.ingest(event, InboundEvent.TRUST_UNTRUSTED_EXTERNAL);
        Assert.assertEquals(EventIngestResult.STATUS_REJECTED, result.getStatus());
        verify(inbox, never()).offer(any());
    }

    @Test
    public void externalEventTextIsMarkedUntrustedAndPreservesDetails() {
        String payload = SessionInboxPayloads.externalEvent(
                "evt-1", "github", "github.push", "[GitHub] o/r push",
                "{\"repo\":\"o/r\"}", InboundEvent.TRUST_UNTRUSTED_EXTERNAL, 1000L);
        String text = SessionInboxPayloads.externalEventText(payload);
        Assert.assertNotNull(text);
        Assert.assertTrue(text.contains("不可信数据"));
        Assert.assertTrue(text.contains("o/r"));
        Assert.assertTrue(text.contains("github.push"));
    }

    @Test
    public void replayRejectsAlreadyRoutedEvent() {
        EventIngestApplicationService service = newService();
        ExternalEventPort eventPort = Mockito.mock(ExternalEventPort.class);
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        ReflectionTestUtils.setField(service, "externalEventPort", eventPort);
        ReflectionTestUtils.setField(service, "sessionInboxPort", inbox);
        when(eventPort.findByEventId("evt-routed")).thenReturn(Optional.of(
                ExternalEventRecord.builder()
                        .eventId("evt-routed")
                        .source("github")
                        .eventType("github.push")
                        .idempotencyKey("github:delivery-routed")
                        .status(ExternalEventRecord.STATUS_ROUTED)
                        .build()));

        EventIngestResult result = service.replayExternalEvent("evt-routed");
        Assert.assertEquals(EventIngestResult.STATUS_REJECTED, result.getStatus());
        verify(eventPort, never()).incrementReplayCount(any(), Mockito.anyLong());
        verify(inbox, never()).offer(any());
    }

    @Test
    public void replayOfFailedEventUsesIncrementedSuffixAndRoutes() {
        EventIngestApplicationService service = newService();
        ExternalEventPort eventPort = Mockito.mock(ExternalEventPort.class);
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        ReflectionTestUtils.setField(service, "externalEventPort", eventPort);
        ReflectionTestUtils.setField(service, "sessionInboxPort", inbox);
        when(eventPort.findByEventId("evt-failed")).thenReturn(Optional.of(
                ExternalEventRecord.builder()
                        .eventId("evt-failed")
                        .source("github")
                        .eventType("github.push")
                        .idempotencyKey("github:delivery-failed")
                        .status(ExternalEventRecord.STATUS_FAILED)
                        .summary("[GitHub] o/r push")
                        .payloadJson("{\"repo\":\"o/r\"}")
                        .trustLevel(InboundEvent.TRUST_UNTRUSTED_EXTERNAL)
                        .deliveryMode(InboundEvent.DELIVERY_INBOX_ONLY)
                        .occurredAtMs(1000L)
                        .build()));
        when(eventPort.incrementReplayCount(eq("evt-failed"), Mockito.anyLong())).thenReturn(1);
        when(eventPort.listEnabledSubscriptions("github")).thenReturn(List.of(
                ExternalEventSubscription.builder()
                        .source("github")
                        .filterJson("{\"eventType\":\"github.push\",\"repo\":\"o/r\"}")
                        .targetSessionId("sess-replay")
                        .deliveryMode(InboundEvent.DELIVERY_INBOX_ONLY)
                        .enabled(true)
                        .build()));
        when(inbox.offer(any())).thenReturn(SessionInboxItem.builder().id(11L).build());

        EventIngestResult result = service.replayExternalEvent("evt-failed");
        Assert.assertEquals(EventIngestResult.STATUS_ROUTED, result.getStatus());
        ArgumentCaptor<SessionInboxItem> captor = ArgumentCaptor.forClass(SessionInboxItem.class);
        verify(inbox).offer(captor.capture());
        Assert.assertEquals("ext:github:evt-failed:sess-replay:r1",
                captor.getValue().getIdempotencyKey());
    }

    @Test
    public void eventInsertAndInboxShareTransactionAndFailureDoesNotMutateRegistry() {
        String parentSessionId = "sess-tx-parent-1";
        String taskId = "sh_tx_task_1";
        EventIngestApplicationService service = newService();
        ExternalEventPort eventPort = Mockito.mock(ExternalEventPort.class);
        TasklistPersistencePort taskPort = Mockito.mock(TasklistPersistencePort.class);
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        RecordingTransactionManager tx = new RecordingTransactionManager();
        ReflectionTestUtils.setField(service, "transactionManager", tx);
        ReflectionTestUtils.setField(service, "externalEventPort", eventPort);
        ReflectionTestUtils.setField(service, "tasklistPersistencePort", taskPort);
        ReflectionTestUtils.setField(service, "sessionInboxPort", inbox);

        RuntimeBackgroundTask task = runningShellTask(taskId, parentSessionId, "req-tx-1");
        when(taskPort.findBackgroundTaskById(taskId)).thenReturn(Optional.of(task));
        when(taskPort.loadBackgroundTasks(parentSessionId)).thenReturn(List.of(task));
        AtomicInteger insertCalls = new AtomicInteger();
        AtomicBoolean firstInsertInTransaction = new AtomicBoolean(false);
        when(eventPort.insertIfAbsent(any())).thenAnswer(invocation -> {
            if (insertCalls.getAndIncrement() == 0) {
                firstInsertInTransaction.set(tx.activeCount > 0);
            }
            return true;
        });
        when(inbox.offer(any())).thenThrow(new RuntimeException("inbox transient failure"));

        EventIngestResult result = service.ingest(
                shellEvent("evt-tx-1", taskId, "exited", 0, "ok"),
                InboundEvent.TRUST_INTERNAL);

        Assert.assertEquals(EventIngestResult.STATUS_FAILED, result.getStatus());
        Assert.assertTrue("事件表插入必须在事务内", firstInsertInTransaction.get());
        Assert.assertTrue(tx.events.size() >= 2);
        Assert.assertEquals("begin", tx.events.get(0));
        Assert.assertEquals("rollback", tx.events.get(1));
        RuntimeBackgroundTask inMemory = SessionBackgroundTaskHub.getOrCreate(
                parentSessionId, "req-tx-1", taskPort).get(taskId).orElse(null);
        Assert.assertNotNull(inMemory);
        Assert.assertEquals(RuntimeBackgroundTask.STATUS_RUNNING, inMemory.getStatus());
    }

    @Test
    public void failedEventRetryReopensExistingRowInsteadOfReturningDuplicate() {
        String parentSessionId = "sess-tx-parent-2";
        String taskId = "sh_tx_task_2";
        String eventId = "evt-tx-retry-1";
        EventIngestApplicationService service = newService();
        ExternalEventPort eventPort = Mockito.mock(ExternalEventPort.class);
        TasklistPersistencePort taskPort = Mockito.mock(TasklistPersistencePort.class);
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        ReflectionTestUtils.setField(service, "externalEventPort", eventPort);
        ReflectionTestUtils.setField(service, "tasklistPersistencePort", taskPort);
        ReflectionTestUtils.setField(service, "sessionInboxPort", inbox);

        RuntimeBackgroundTask task = runningShellTask(taskId, parentSessionId, "req-tx-2");
        when(taskPort.findBackgroundTaskById(taskId)).thenReturn(Optional.of(task));
        when(taskPort.loadBackgroundTasks(parentSessionId)).thenReturn(List.of(task));
        when(eventPort.insertIfAbsent(any())).thenReturn(true, false, false);
        when(eventPort.findByEventId(eventId)).thenReturn(Optional.of(
                ExternalEventRecord.builder()
                        .eventId(eventId)
                        .source(InboundEvent.SOURCE_SHELL)
                        .eventType(InboundEvent.TYPE_SHELL_COMPLETED)
                        .idempotencyKey("shell:" + taskId + ":" + eventId)
                        .status(ExternalEventRecord.STATUS_FAILED)
                        .build()));
        when(eventPort.claimForRetry(eq(eventId), Mockito.anyLong())).thenReturn(true);
        when(inbox.offer(any()))
                .thenThrow(new RuntimeException("transient"))
                .thenReturn(SessionInboxItem.builder().id(201L).build());

        InboundEvent event = shellEvent(eventId, taskId, "exited", 0, "ok");
        EventIngestResult first = service.ingest(event, InboundEvent.TRUST_INTERNAL);
        Assert.assertEquals(EventIngestResult.STATUS_FAILED, first.getStatus());
        verify(eventPort).markFailureIfPending(
                eq(eventId), eq(ExternalEventRecord.STATUS_FAILED), eq("transient"));

        EventIngestResult retry = service.ingest(event, InboundEvent.TRUST_INTERNAL);
        Assert.assertEquals(EventIngestResult.STATUS_ROUTED, retry.getStatus());
        verify(eventPort).claimForRetry(eq(eventId), Mockito.anyLong());
    }

    @Test
    public void concurrentRetryLosesCasAndReportsDuplicate() {
        String parentSessionId = "sess-tx-parent-3";
        String taskId = "sh_tx_task_3";
        String eventId = "evt-tx-retry-cas";
        EventIngestApplicationService service = newService();
        ExternalEventPort eventPort = Mockito.mock(ExternalEventPort.class);
        TasklistPersistencePort taskPort = Mockito.mock(TasklistPersistencePort.class);
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        ReflectionTestUtils.setField(service, "externalEventPort", eventPort);
        ReflectionTestUtils.setField(service, "tasklistPersistencePort", taskPort);
        ReflectionTestUtils.setField(service, "sessionInboxPort", inbox);

        RuntimeBackgroundTask task = runningShellTask(taskId, parentSessionId, "req-tx-3");
        when(taskPort.findBackgroundTaskById(taskId)).thenReturn(Optional.of(task));
        when(eventPort.insertIfAbsent(any())).thenReturn(false);
        when(eventPort.findByEventId(eventId)).thenReturn(Optional.of(
                ExternalEventRecord.builder()
                        .eventId(eventId)
                        .source(InboundEvent.SOURCE_SHELL)
                        .eventType(InboundEvent.TYPE_SHELL_COMPLETED)
                        .idempotencyKey("shell:" + taskId + ":" + eventId)
                        .status(ExternalEventRecord.STATUS_FAILED)
                        .version(7L)
                        .build()));
        // 另一个执行者已经把 version 推到 8，本次 CAS 必然失败。
        when(eventPort.claimForRetry(eventId, 7L)).thenReturn(false);

        EventIngestResult result = service.ingest(
                shellEvent(eventId, taskId, "exited", 0, "ok"), InboundEvent.TRUST_INTERNAL);

        Assert.assertEquals(EventIngestResult.STATUS_DUPLICATE, result.getStatus());
        verify(inbox, never()).offer(any());
    }

    @Test
    public void retryWithNewEventIdSupersedesTheOldRow() {
        String parentSessionId = "sess-tx-parent-4";
        String taskId = "sh_tx_task_4";
        String oldEventId = "evt-old";
        String newEventId = "evt-new";
        EventIngestApplicationService service = newService();
        ExternalEventPort eventPort = Mockito.mock(ExternalEventPort.class);
        TasklistPersistencePort taskPort = Mockito.mock(TasklistPersistencePort.class);
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        ReflectionTestUtils.setField(service, "externalEventPort", eventPort);
        ReflectionTestUtils.setField(service, "tasklistPersistencePort", taskPort);
        ReflectionTestUtils.setField(service, "sessionInboxPort", inbox);

        RuntimeBackgroundTask task = runningShellTask(taskId, parentSessionId, "req-tx-4");
        when(taskPort.findBackgroundTaskById(taskId)).thenReturn(Optional.of(task));
        when(taskPort.loadBackgroundTasks(parentSessionId)).thenReturn(List.of(task));
        when(eventPort.insertIfAbsent(any())).thenReturn(false);
        // 新 eventId 查不到，但同幂等键命中旧行。
        when(eventPort.findByEventId(newEventId)).thenReturn(Optional.empty());
        when(eventPort.findBySourceAndIdempotencyKey(
                eq(InboundEvent.SOURCE_SHELL), any()))
                .thenReturn(Optional.of(ExternalEventRecord.builder()
                        .eventId(oldEventId)
                        .source(InboundEvent.SOURCE_SHELL)
                        .eventType(InboundEvent.TYPE_SHELL_COMPLETED)
                        .idempotencyKey("shell:" + taskId + ":" + oldEventId)
                        .status(ExternalEventRecord.STATUS_RECEIVED)
                        .version(3L)
                        .build()));
        when(inbox.offer(any())).thenReturn(SessionInboxItem.builder().id(301L).build());

        EventIngestResult result = service.ingest(
                shellEvent(newEventId, taskId, "exited", 0, "ok"), InboundEvent.TRUST_INTERNAL);

        Assert.assertEquals(EventIngestResult.STATUS_ROUTED, result.getStatus());
        verify(eventPort).markSuperseded(oldEventId, newEventId);
    }

    @Test
    public void rejectedEventReplayIsNotRetried() {
        EventIngestApplicationService service = newService();
        ExternalEventPort eventPort = Mockito.mock(ExternalEventPort.class);
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        ReflectionTestUtils.setField(service, "externalEventPort", eventPort);
        ReflectionTestUtils.setField(service, "sessionInboxPort", inbox);
        when(eventPort.findByEventId("evt-rejected")).thenReturn(Optional.of(
                ExternalEventRecord.builder()
                        .eventId("evt-rejected")
                        .source(InboundEvent.SOURCE_GENERIC)
                        .eventType("unknown.type")
                        .idempotencyKey("evt-rejected")
                        .status(ExternalEventRecord.STATUS_REJECTED)
                        .errorMsg("unregistered generic webhook event type")
                        .build()));

        EventIngestResult result = service.replayExternalEvent("evt-rejected");

        Assert.assertEquals(EventIngestResult.STATUS_REJECTED, result.getStatus());
        verify(eventPort, never()).incrementReplayCount(any(), Mockito.anyLong());
        verify(inbox, never()).offer(any());
    }

    private static EventIngestApplicationService newService() {
        return new EventIngestApplicationService();
    }

    private static RuntimeBackgroundTask runningShellTask(String taskId,
                                                          String parentSessionId,
                                                          String parentRequestId) {
        return RuntimeBackgroundTask.builder()
                .id(taskId)
                .type(RuntimeBackgroundTask.TYPE_LOCAL_SHELL)
                .status(RuntimeBackgroundTask.STATUS_RUNNING)
                .description("pytest")
                .command("pytest")
                .parentSessionId(parentSessionId)
                .parentRequestId(parentRequestId)
                .parentToolUseId("tool-use-tx")
                .startedAtMs(System.currentTimeMillis())
                .build();
    }

    private static InboundEvent shellEvent(String eventId,
                                           String taskId,
                                           String status,
                                           int exitCode,
                                           String output) {
        return shellEvent(eventId, taskId, status, exitCode, output, false);
    }

    private static InboundEvent shellEvent(String eventId,
                                           String taskId,
                                           String status,
                                           int exitCode,
                                           String output,
                                           boolean background) {
        return InboundEvent.builder()
                .eventId(eventId)
                .idempotencyKey("shell:" + taskId + ":" + eventId)
                .source(InboundEvent.SOURCE_SHELL)
                .type(InboundEvent.TYPE_SHELL_COMPLETED)
                .occurredAtMs(System.currentTimeMillis())
                .subjectTaskId(taskId)
                .summary("shell completed")
                .payloadJson("{\"sessionId\":\"" + taskId + "\",\"status\":\"" + status
                        + "\",\"background\":" + background
                        + ",\"commandId\":\"cmd-" + eventId + "\""
                        + ",\"exitCode\":" + exitCode + ",\"output\":\"" + output.replace("\n", "\\n") + "\"}")
                .trustLevel(InboundEvent.TRUST_INTERNAL)
                .deliveryMode(InboundEvent.DELIVERY_WAKE_NOW)
                .build();
    }

    private static InboundEvent commandShellEvent(String eventId,
                                                  String taskId,
                                                  String status,
                                                  int exitCode,
                                                  String output,
                                                  String completionKind) {
        return InboundEvent.builder()
                .eventId(eventId)
                .idempotencyKey("shell:" + taskId + ":" + eventId)
                .source(InboundEvent.SOURCE_SHELL)
                .type(InboundEvent.TYPE_SHELL_COMPLETED)
                .occurredAtMs(System.currentTimeMillis())
                .subjectTaskId(taskId)
                .summary("shell command completed")
                .payloadJson("{\"sessionId\":\"" + taskId + "\",\"status\":\"" + status
                        + "\",\"background\":true,\"completionKind\":\"" + completionKind
                        + "\",\"exitCode\":" + exitCode
                        + ",\"output\":\"" + output.replace("\n", "\\n") + "\"}")
                .trustLevel(InboundEvent.TRUST_INTERNAL)
                .deliveryMode(InboundEvent.DELIVERY_WAKE_NOW)
                .build();
    }

    private static final class RecordingTransactionManager implements PlatformTransactionManager {
        private final List<String> events = new java.util.ArrayList<>();
        private int activeCount;

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            events.add("begin");
            activeCount++;
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {
            events.add("commit");
            activeCount--;
        }

        @Override
        public void rollback(TransactionStatus status) {
            events.add("rollback");
            activeCount--;
        }
    }
}
