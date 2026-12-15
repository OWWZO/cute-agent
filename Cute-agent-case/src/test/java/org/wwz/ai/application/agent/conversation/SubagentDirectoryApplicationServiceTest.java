package org.wwz.ai.application.agent.conversation;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerQueryService;
import org.wwz.ai.domain.agent.ledger.model.DialogueSessionView;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.SubagentDirectoryCursor;
import org.wwz.ai.domain.agent.ledger.model.SubagentDirectoryEntry;
import org.wwz.ai.domain.agent.ledger.model.SubagentDirectoryPage;
import org.wwz.ai.domain.agent.ledger.model.SubagentDispatchView;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.tasklist.TasklistPersistencePort;

import java.lang.reflect.Field;
import java.time.LocalDateTime;
import java.util.List;

public class SubagentDirectoryApplicationServiceTest {

    @Test
    public void mergesChildTaskAndDispatchByIdentityWithoutDuplicates() throws Exception {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        TasklistPersistencePort tasks = Mockito.mock(TasklistPersistencePort.class);
        LocalDateTime started = LocalDateTime.of(2026, 12, 14, 10, 0);

        Mockito.when(ledger.queryDirectSubagentIds("session-1", 500))
                .thenReturn(List.of("sub_1"));
        Mockito.when(ledger.queryDirectSubagentPage(
                        "session-1", false, null, 100))
                .thenReturn(List.of(child("sub_1", "扫描项目", ExecutionLedgerConstants.STATUS_RUNNING,
                        started)));
        Mockito.when(tasks.findActiveBackgroundTasksByParentSessionId("session-1", 100))
                .thenReturn(List.of(task("task-1", RuntimeBackgroundTask.STATUS_RUNNING,
                        RuntimeBackgroundTask.TYPE_LOCAL_AGENT, "扫描项目",
                        "sub_1", "agent-1", started)));
        Mockito.when(ledger.queryDirectSubagentDispatchesByChildSessionIds(
                        "session-1", List.of("sub_1")))
                .thenReturn(List.of(SubagentDispatchView.builder()
                        .id(1L)
                        .toolCallId("call-1")
                        .subAgentId("agent-1")
                        .subAgentType("Explore")
                        .subAgentDescription("扫描项目")
                        .childSessionId("sub_1")
                        .status(ExecutionLedgerConstants.STATUS_RUNNING)
                        .startedAt(started)
                        .createTime(started)
                        .build()));
        Mockito.when(ledger.countDirectSubagents("session-1", true)).thenReturn(0);
        Mockito.when(tasks.countTerminalUnboundBackgroundTasksByParentSessionId("session-1"))
                .thenReturn(0);

        SubagentDirectoryApplicationService service = service(ledger, tasks);
        SubagentDirectoryApplicationService.Snapshot snapshot =
                service.loadSnapshot("session-1");

        Assert.assertEquals(List.of("sub_1"), snapshot.subagents().getChildSessionIds());
        Assert.assertEquals(1, snapshot.subagents().getRunning().size());
        ConversationSessionState.RunningSubagent running =
                snapshot.subagents().getRunning().get(0);
        Assert.assertEquals("sub_1", running.getChildSessionId());
        Assert.assertEquals("agent-1", running.getAgentId());
        Assert.assertEquals("call-1", running.getToolCallId());
        Assert.assertEquals("扫描项目", running.getTitle());
        Assert.assertEquals(1, snapshot.backgroundWorks().size());
        Assert.assertEquals("task-1", snapshot.backgroundWorks().get(0).getWorkId());
    }

    @Test
    public void childlessStableBackgroundTaskAppearsInDirectoryButNotRoster() throws Exception {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        TasklistPersistencePort tasks = Mockito.mock(TasklistPersistencePort.class);
        LocalDateTime started = LocalDateTime.of(2026, 12, 14, 10, 0);

        RuntimeBackgroundTask failed = task("task-failed", RuntimeBackgroundTask.STATUS_FAILED,
                RuntimeBackgroundTask.TYPE_LOCAL_SHELL, "跑脚本", null, null, started);
        Mockito.when(ledger.queryDirectSubagentIds("session-1", 500)).thenReturn(List.of());
        Mockito.when(ledger.queryDirectSubagentPage(
                "session-1", false, null, 100)).thenReturn(List.of());
        Mockito.when(tasks.findActiveBackgroundTasksByParentSessionId("session-1", 100))
                .thenReturn(List.of());
        Mockito.when(ledger.queryDirectSubagentPage(
                Mockito.eq("session-1"), Mockito.eq(true), Mockito.isNull(), Mockito.anyInt()))
                .thenReturn(List.of());
        Mockito.when(tasks.findTerminalUnboundBackgroundTasksByParentSessionId(
                "session-1", 200)).thenReturn(List.of(failed));
        Mockito.when(ledger.countDirectSubagents("session-1", true)).thenReturn(0);
        Mockito.when(tasks.countTerminalUnboundBackgroundTasksByParentSessionId("session-1"))
                .thenReturn(1);

        SubagentDirectoryApplicationService service = service(ledger, tasks);
        SubagentDirectoryApplicationService.Snapshot snapshot =
                service.loadSnapshot("session-1");
        Assert.assertTrue(snapshot.subagents().getChildSessionIds().isEmpty());
        Assert.assertTrue(snapshot.subagents().getRunning().isEmpty());
        Assert.assertEquals(1, snapshot.subagents().getEndedTotal());

        SubagentDirectoryPage page = service.queryDirectory("session-1", null, 20);
        Assert.assertTrue(page.getRunning().isEmpty());
        Assert.assertEquals(1, page.getEndedTotal());
        Assert.assertEquals(1, page.getEnded().size());
        SubagentDirectoryEntry entry = page.getEnded().get(0);
        Assert.assertNull(entry.getChildSessionId());
        Assert.assertEquals("task-failed", entry.getBackgroundTaskId());
        Assert.assertEquals("failed", entry.getStatus());

        SubagentDirectoryPage badCursor = null;
        try {
            service.queryDirectory("session-1", "not-a-cursor", 20);
            Assert.fail("bad cursor must be rejected");
        } catch (IllegalArgumentException expected) {
            badCursor = service.queryDirectory("session-1", null, 20);
        }
        Assert.assertNotNull(badCursor);
    }

    @Test
    public void lateRunningProgressDoesNotReopenTerminalEntry() throws Exception {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        TasklistPersistencePort tasks = Mockito.mock(TasklistPersistencePort.class);
        LocalDateTime started = LocalDateTime.of(2026, 12, 14, 10, 0);

        Mockito.when(ledger.queryDirectSubagentIds("session-1", 500))
                .thenReturn(List.of("sub_1"));
        Mockito.when(ledger.queryDirectSubagentPage(
                "session-1", false, null, 100)).thenReturn(List.of());
        Mockito.when(tasks.findActiveBackgroundTasksByParentSessionId("session-1", 100))
                .thenReturn(List.of(task("task-1", RuntimeBackgroundTask.STATUS_RUNNING,
                        RuntimeBackgroundTask.TYPE_LOCAL_AGENT, "迟到进度",
                        "sub_1", "agent-1", started.plusMinutes(1))));
        Mockito.when(ledger.querySessionsByIds(List.of("sub_1")))
                .thenReturn(List.of(child("sub_1", "已完成",
                        ExecutionLedgerConstants.STATUS_SUCCESS, started)));
        Mockito.when(ledger.queryDirectSubagentDispatchesByChildSessionIds(
                "session-1", List.of("sub_1")))
                .thenReturn(List.of());
        Mockito.when(ledger.countDirectSubagents("session-1", true)).thenReturn(1);
        Mockito.when(tasks.countTerminalUnboundBackgroundTasksByParentSessionId("session-1"))
                .thenReturn(0);

        SubagentDirectoryApplicationService service = service(ledger, tasks);
        SubagentDirectoryApplicationService.Snapshot snapshot =
                service.loadSnapshot("session-1");

        Assert.assertTrue(snapshot.subagents().getRunning().isEmpty());
        Assert.assertEquals(1, snapshot.subagents().getEndedTotal());
    }

    @Test
    public void queryFailureKeepsLastKnownSnapshotAndMarksDegraded() throws Exception {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        TasklistPersistencePort tasks = Mockito.mock(TasklistPersistencePort.class);
        LocalDateTime started = LocalDateTime.of(2026, 12, 14, 10, 0);

        Mockito.when(ledger.queryDirectSubagentIds("session-1", 500))
                .thenReturn(List.of("sub_1"));
        Mockito.when(ledger.queryDirectSubagentPage(
                        "session-1", false, null, 100))
                .thenReturn(List.of(child("sub_1", "扫描项目", ExecutionLedgerConstants.STATUS_RUNNING,
                        started)));
        Mockito.when(tasks.findActiveBackgroundTasksByParentSessionId("session-1", 100))
                .thenReturn(List.of());
        Mockito.when(ledger.queryDirectSubagentDispatchesByChildSessionIds(
                "session-1", List.of("sub_1")))
                .thenReturn(List.of());
        Mockito.when(ledger.countDirectSubagents("session-1", true)).thenReturn(0);
        Mockito.when(tasks.countTerminalUnboundBackgroundTasksByParentSessionId("session-1"))
                .thenReturn(0);

        SubagentDirectoryApplicationService service = service(ledger, tasks);
        SubagentDirectoryApplicationService.Snapshot first = service.loadSnapshot("session-1");
        int revision = first.subagents().getRevision();

        Mockito.when(ledger.queryDirectSubagentIds("session-1", 500))
                .thenThrow(new RuntimeException("db timeout"));
        SubagentDirectoryApplicationService.Snapshot degraded = service.loadSnapshot("session-1");

        Assert.assertTrue(degraded.degraded());
        Assert.assertTrue(degraded.subagents().isDegraded());
        Assert.assertEquals(revision, degraded.subagents().getRevision());
        Assert.assertEquals(List.of("sub_1"), degraded.subagents().getChildSessionIds());
        Assert.assertEquals(1, degraded.subagents().getRunning().size());
    }

    @Test
    public void endedCursorUsesSqlSortKeyNotMergedEndedAt() throws Exception {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        TasklistPersistencePort tasks = Mockito.mock(TasklistPersistencePort.class);
        LocalDateTime sqlTime = LocalDateTime.of(2026, 12, 14, 10, 0);

        DialogueSessionView row1 = child("sub_1", "已完成", ExecutionLedgerConstants.STATUS_SUCCESS,
                sqlTime);
        row1.setLastActiveAt(sqlTime);
        DialogueSessionView row2 = child("sub_2", "已完成", ExecutionLedgerConstants.STATUS_SUCCESS,
                sqlTime.minusMinutes(5));

        Mockito.when(ledger.queryDirectSubagentIds("session-1", 500))
                .thenReturn(List.of("sub_1", "sub_2"));
        Mockito.when(ledger.queryDirectSubagentPage(
                "session-1", false, null, 100)).thenReturn(List.of());
        Mockito.when(tasks.findActiveBackgroundTasksByParentSessionId("session-1", 100))
                .thenReturn(List.of());
        Mockito.when(tasks.findBackgroundTasksByParentSessionIdAndChildSessionIds(
                "session-1", List.of("sub_1", "sub_2"), 500))
                .thenReturn(List.of(task("task-1", RuntimeBackgroundTask.STATUS_COMPLETED,
                        RuntimeBackgroundTask.TYPE_LOCAL_AGENT, "已完成",
                        "sub_1", "agent-1", sqlTime,
                        sqlTime.plusMinutes(30))));
        Mockito.when(ledger.queryDirectSubagentDispatchesByChildSessionIds(
                "session-1", List.of("sub_1", "sub_2")))
                .thenReturn(List.of());
        Mockito.when(ledger.queryDirectSubagentPage(
                        Mockito.eq("session-1"), Mockito.eq(true), Mockito.isNull(), Mockito.eq(2)))
                .thenReturn(List.of(row1, row2));
        Mockito.when(ledger.countDirectSubagents("session-1", true)).thenReturn(2);
        Mockito.when(tasks.countTerminalUnboundBackgroundTasksByParentSessionId("session-1"))
                .thenReturn(0);

        SubagentDirectoryApplicationService service = service(ledger, tasks);
        SubagentDirectoryPage page = service.queryDirectory("session-1", null, 1);

        Assert.assertTrue(page.isHasMore());
        Assert.assertNotNull(page.getNextCursor());
        SubagentDirectoryCursor cursor = SubagentDirectoryCursor.decode(page.getNextCursor());
        Assert.assertEquals(sqlTime, cursor.getEndedAt());
        Assert.assertEquals("sub_1", cursor.getChildSessionId());
    }

    @Test
    public void revisionIsStableWhenRosterSemanticsDoNotChange() throws Exception {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        TasklistPersistencePort tasks = Mockito.mock(TasklistPersistencePort.class);
        LocalDateTime started = LocalDateTime.of(2026, 12, 14, 10, 0);

        Mockito.when(ledger.queryDirectSubagentIds("session-1", 500))
                .thenReturn(List.of("sub_1"));
        Mockito.when(ledger.queryDirectSubagentPage(
                        "session-1", false, null, 100))
                .thenReturn(List.of(child("sub_1", "扫描项目", ExecutionLedgerConstants.STATUS_RUNNING,
                        started)));
        Mockito.when(tasks.findActiveBackgroundTasksByParentSessionId("session-1", 100))
                .thenReturn(List.of());
        Mockito.when(ledger.queryDirectSubagentDispatchesByChildSessionIds(
                "session-1", List.of("sub_1")))
                .thenReturn(List.of());
        Mockito.when(ledger.countDirectSubagents("session-1", true)).thenReturn(0);
        Mockito.when(tasks.countTerminalUnboundBackgroundTasksByParentSessionId("session-1"))
                .thenReturn(0);

        SubagentDirectoryApplicationService service = service(ledger, tasks);
        int first = service.loadSnapshot("session-1").subagents().getRevision();
        int second = service.loadSnapshot("session-1").subagents().getRevision();

        Assert.assertEquals(1, first);
        Assert.assertEquals(first, second);
    }

    @Test
    public void queryDirectoryDoesNotLoadFullRosterOnEveryPage() throws Exception {
        ExecutionLedgerQueryService ledger = Mockito.mock(ExecutionLedgerQueryService.class);
        TasklistPersistencePort tasks = Mockito.mock(TasklistPersistencePort.class);
        LocalDateTime time = LocalDateTime.of(2026, 12, 14, 10, 0);
        DialogueSessionView row = child(
                "sub_page", "已完成", ExecutionLedgerConstants.STATUS_SUCCESS, time);

        Mockito.when(ledger.queryDirectSubagentIds("session-1", 500))
                .thenReturn(List.of("sub_page"));
        Mockito.when(ledger.queryDirectSubagentPage(
                "session-1", false, null, 100)).thenReturn(List.of());
        Mockito.when(tasks.findActiveBackgroundTasksByParentSessionId("session-1", 100))
                .thenReturn(List.of());
        Mockito.when(ledger.queryDirectSubagentPage(
                Mockito.eq("session-1"), Mockito.eq(true), Mockito.any(), Mockito.eq(21)))
                .thenReturn(List.of(row));
        Mockito.when(tasks.findBackgroundTasksByParentSessionIdAndChildSessionIds(
                "session-1", List.of("sub_page"), 500)).thenReturn(List.of());
        Mockito.when(ledger.queryDirectSubagentDispatchesByChildSessionIds(
                "session-1", List.of("sub_page"))).thenReturn(List.of());
        Mockito.when(ledger.countDirectSubagents("session-1", true)).thenReturn(1);
        Mockito.when(tasks.countTerminalUnboundBackgroundTasksByParentSessionId("session-1"))
                .thenReturn(0);
        Mockito.when(tasks.findTerminalUnboundBackgroundTasksByParentSessionId("session-1", 200))
                .thenReturn(List.of());

        SubagentDirectoryApplicationService service = service(ledger, tasks);
        SubagentDirectoryCursor cursor = SubagentDirectoryCursor.of(
                time.plusMinutes(1), "sub_cursor");
        SubagentDirectoryPage page = service.queryDirectory(
                "session-1", cursor.encode(), 20);

        Assert.assertEquals(1, page.getEnded().size());
        Assert.assertEquals("sub_page", page.getEnded().get(0).getChildSessionId());
        Mockito.verify(ledger, Mockito.never()).queryDirectSubagents(
                Mockito.anyString(), Mockito.anyInt());
        Mockito.verify(ledger, Mockito.never()).queryDirectSubagentDispatches(
                Mockito.anyString(), Mockito.anyInt());
        Mockito.verify(tasks, Mockito.never()).findBackgroundTasksByParentSessionId(
                Mockito.anyString(), Mockito.anyInt());
        Mockito.verify(tasks, Mockito.never())
                .findTerminalUnboundBackgroundTasksByParentSessionId(
                        Mockito.anyString(), Mockito.anyInt());
    }

    private SubagentDirectoryApplicationService service(ExecutionLedgerQueryService ledger,
                                                        TasklistPersistencePort tasks)
            throws Exception {
        SubagentDirectoryApplicationService service =
                new SubagentDirectoryApplicationService(ledger);
        Field field = SubagentDirectoryApplicationService.class
                .getDeclaredField("tasklistPersistencePort");
        field.setAccessible(true);
        field.set(service, tasks);
        return service;
    }

    private DialogueSessionView child(String sessionId,
                                      String title,
                                      int status,
                                      LocalDateTime startedAt) {
        return DialogueSessionView.builder()
                .sessionId(sessionId)
                .parentSessionId("session-1")
                .sessionKind("subagent")
                .title(title)
                .subAgentType("Explore")
                .status(status)
                .latestRequestId("child-req-" + sessionId)
                .startedAt(startedAt)
                .lastActiveAt(startedAt)
                .createTime(startedAt)
                .build();
    }

    private RuntimeBackgroundTask task(String id,
                                       String status,
                                       String type,
                                       String description,
                                       String childSessionId,
                                       String agentId,
                                       LocalDateTime startedAt) {
        return task(id, status, type, description, childSessionId, agentId,
                startedAt, null);
    }

    private RuntimeBackgroundTask task(String id,
                                       String status,
                                       String type,
                                       String description,
                                       String childSessionId,
                                       String agentId,
                                       LocalDateTime startedAt,
                                       LocalDateTime endedAt) {
        return RuntimeBackgroundTask.builder()
                .id(id)
                .type(type)
                .status(status)
                .description(description)
                .childSessionId(childSessionId)
                .agentId(agentId)
                .parentSessionId("session-1")
                .startedAtMs(startedAt.atZone(java.time.ZoneId.systemDefault())
                        .toInstant().toEpochMilli())
                .endedAtMs(endedAt == null ? null : endedAt
                        .atZone(java.time.ZoneId.systemDefault())
                        .toInstant().toEpochMilli())
                .build();
    }
}
