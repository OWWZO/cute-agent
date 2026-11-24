package org.wwz.ai.infrastructure.tasklist;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionTaskItem;
import org.wwz.ai.infrastructure.dao.cute.IBackgroundTaskDao;
import org.wwz.ai.infrastructure.dao.cute.ISessionTodoDao;
import org.wwz.ai.infrastructure.dao.cute.po.SessionTodoPO;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 整表替换必须「先物理删除、再逐条插入」，并且写入异常不能被吞。
 */
public class MyBatisTasklistPersistenceReplaceTest {

    @Test
    public void replaceTodosDeletesThenUpsertsEachItem() {
        ISessionTodoDao todoDao = mock(ISessionTodoDao.class);
        MyBatisTasklistPersistence persistence =
                new MyBatisTasklistPersistence(todoDao, mock(IBackgroundTaskDao.class));

        persistence.replaceTodos("sess-1", List.of(
                item("1", "任务 A", SessionTaskItem.STATUS_COMPLETED),
                item("2", "任务 B", SessionTaskItem.STATUS_PENDING)));

        var ordered = inOrder(todoDao);
        ordered.verify(todoDao).deleteAllBySessionId("sess-1");
        ordered.verify(todoDao, times(2)).upsert(any(SessionTodoPO.class));
    }

    @Test
    public void emptyReplaceStillDeletesExistingRows() {
        ISessionTodoDao todoDao = mock(ISessionTodoDao.class);
        MyBatisTasklistPersistence persistence =
                new MyBatisTasklistPersistence(todoDao, mock(IBackgroundTaskDao.class));

        persistence.replaceTodos("sess-empty", List.of());

        verify(todoDao).deleteAllBySessionId("sess-empty");
        verify(todoDao, times(0)).upsert(any(SessionTodoPO.class));
    }

    /**
     * 写入失败必须向外抛，交给事务回滚；旧实现会被 SessionTaskListStore 静默吞掉，
     * 造成「内存已更新、库里还是旧快照」的分叉。
     */
    @Test
    public void upsertFailurePropagates() {
        ISessionTodoDao todoDao = mock(ISessionTodoDao.class);
        when(todoDao.upsert(any(SessionTodoPO.class)))
                .thenThrow(new IllegalStateException("subject too long"));
        MyBatisTasklistPersistence persistence =
                new MyBatisTasklistPersistence(todoDao, mock(IBackgroundTaskDao.class));

        try {
            persistence.replaceTodos("sess-fail", List.of(
                    item("1", "任务 A", SessionTaskItem.STATUS_PENDING)));
            Assert.fail("写入失败必须抛出，交给事务回滚");
        } catch (IllegalStateException expected) {
            Assert.assertEquals("subject too long", expected.getMessage());
        }
    }

    private static SessionTaskItem item(String id, String subject, String status) {
        return SessionTaskItem.builder()
                .id(id)
                .subject(subject)
                .description(subject)
                .status(status)
                .build();
    }
}
