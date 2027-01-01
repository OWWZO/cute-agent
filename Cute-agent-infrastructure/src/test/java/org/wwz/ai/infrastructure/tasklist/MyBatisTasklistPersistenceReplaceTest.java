package org.wwz.ai.infrastructure.tasklist;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionTaskItem;
import org.wwz.ai.infrastructure.dao.cute.IBackgroundTaskDao;
import org.wwz.ai.infrastructure.dao.cute.ISessionTodoDao;

import java.util.List;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * spec 034 第3批：整表替换 = 追加一条 todo 快照，写入异常不能被吞。
 */
public class MyBatisTasklistPersistenceReplaceTest {

    @Test
    public void replaceTodosAppendsSnapshotWithAllItems() {
        ISessionTodoDao todoDao = mock(ISessionTodoDao.class);
        MyBatisTasklistPersistence persistence =
                new MyBatisTasklistPersistence(todoDao, mock(IBackgroundTaskDao.class));

        persistence.replaceTodos("sess-1", List.of(
                item("1", "任务 A", SessionTaskItem.STATUS_COMPLETED),
                item("2", "任务 B", SessionTaskItem.STATUS_PENDING)));

        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(todoDao).insertSnapshot(eq("sess-1"), json.capture());
        Assert.assertTrue(json.getValue().contains("任务 A"));
        Assert.assertTrue(json.getValue().contains("任务 B"));
    }

    @Test
    public void emptyReplaceStillAppendsEmptySnapshot() {
        ISessionTodoDao todoDao = mock(ISessionTodoDao.class);
        MyBatisTasklistPersistence persistence =
                new MyBatisTasklistPersistence(todoDao, mock(IBackgroundTaskDao.class));

        persistence.replaceTodos("sess-empty", List.of());

        verify(todoDao).insertSnapshot("sess-empty", "[]");
    }

    @Test
    public void snapshotFailurePropagates() {
        ISessionTodoDao todoDao = mock(ISessionTodoDao.class);
        when(todoDao.insertSnapshot(anyString(), anyString()))
                .thenThrow(new IllegalStateException("subject too long"));
        MyBatisTasklistPersistence persistence =
                new MyBatisTasklistPersistence(todoDao, mock(IBackgroundTaskDao.class));

        try {
            persistence.replaceTodos("sess-fail", List.of(
                    item("1", "任务 A", SessionTaskItem.STATUS_PENDING)));
            Assert.fail("expected IllegalStateException");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("sess-fail"));
        }
    }

    @Test
    public void loadTodosReadsLatestSnapshot() {
        ISessionTodoDao todoDao = mock(ISessionTodoDao.class);
        when(todoDao.selectLatestTodoJson("sess-1")).thenReturn(
                "[{\"id\":\"1\",\"subject\":\"任务 A\",\"status\":\"completed\"}]");
        MyBatisTasklistPersistence persistence =
                new MyBatisTasklistPersistence(todoDao, mock(IBackgroundTaskDao.class));

        List<SessionTaskItem> items = persistence.loadTodos("sess-1");
        Assert.assertEquals(1, items.size());
        Assert.assertEquals("任务 A", items.get(0).getSubject());
    }

    private static SessionTaskItem item(String id, String subject, String status) {
        return SessionTaskItem.builder().id(id).subject(subject).status(status).build();
    }
}
