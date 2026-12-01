package org.wwz.ai.test.domain.tasklist;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionTaskItem;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionTaskListStore;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.tasklist.TasklistPersistencePort;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * replaceAll 先校验后落状态：被拒绝的写入不能清空现有列表。
 */
public class SessionTaskListStoreReplaceAllTest {

    @Test
    public void invalidStatusDoesNotWipeExistingTasks() {
        SessionTaskListStore store = new SessionTaskListStore("list-1");
        store.replaceAll(List.of(Map.of("subject", "任务 A", "status", "pending")));

        try {
            store.replaceAll(List.of(Map.of("content", "任务 B", "status", "blocked")));
            Assert.fail("非法 status 必须报错");
        } catch (IllegalArgumentException expected) {
            // 预期
        }

        List<SessionTaskItem> remaining = store.list();
        Assert.assertEquals("失败写入不能破坏已有列表", 1, remaining.size());
        Assert.assertEquals("任务 A", remaining.get(0).getSubject());
    }

    @Test
    public void validReplaceStillRebuildsList() {
        SessionTaskListStore store = new SessionTaskListStore("list-2");

        store.replaceAll(List.of(
                Map.of("content", "进行中", "status", "in_progress"),
                Map.of("content", "已完成", "status", "completed")));

        List<SessionTaskItem> items = store.list();
        Assert.assertEquals(2, items.size());
        Assert.assertEquals("1", items.get(0).getId());
        Assert.assertEquals(SessionTaskItem.STATUS_IN_PROGRESS, items.get(0).getStatus());
        Assert.assertEquals("2", items.get(1).getId());
        Assert.assertEquals(SessionTaskItem.STATUS_COMPLETED, items.get(1).getStatus());
    }

    @Test
    public void allCompletedItemsRemainUntilExplicitEmptyReplace() {
        SessionTaskListStore store = new SessionTaskListStore("list-3");

        store.replaceAll(List.of(
                Map.of("content", "任务 A", "status", "completed"),
                Map.of("content", "任务 B", "status", "completed")));

        Assert.assertEquals(2, store.list().size());
        Assert.assertEquals(SessionTaskItem.STATUS_COMPLETED, store.list().get(0).getStatus());

        store.replaceAll(List.of());
        Assert.assertTrue(store.list().isEmpty());
    }

    @Test
    public void persistFailureRollsBackInMemoryList() {
        FailingPersistence persistence = new FailingPersistence();
        SessionTaskListStore store = new SessionTaskListStore("list-4", persistence);
        store.replaceAll(List.of(Map.of("content", "原始任务", "status", "pending")));
        persistence.failing = true;

        SessionTaskListStore.ReplaceResult result = store.replaceAll(
                List.of(Map.of("content", "新任务", "status", "in_progress")));

        List<SessionTaskItem> current = store.list();
        Assert.assertFalse("落库失败必须显式上报", result.persisted());
        Assert.assertEquals("落库失败后内存必须回到调用前的状态", 1, current.size());
        Assert.assertEquals("原始任务", current.get(0).getSubject());
        Assert.assertEquals("返回值仍是调用前的快照", 1, result.previous().size());
        Assert.assertEquals("原始任务", result.previous().get(0).getSubject());
    }

    @Test
    public void readersKeepOldSnapshotWhilePersistenceIsInProgress() throws Exception {
        BlockingPersistence persistence = new BlockingPersistence();
        SessionTaskListStore store = new SessionTaskListStore("list-5", persistence);
        store.replaceAll(List.of(Map.of("content", "旧任务", "status", "pending")));
        persistence.block = true;

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> write = executor.submit(() -> store.replaceAll(
                    List.of(Map.of("content", "新任务", "status", "in_progress"))));
            Assert.assertTrue("持久化应已开始", persistence.entered.await(2, TimeUnit.SECONDS));

            // 持久化尚未成功时，读者不能看到未提交的新列表。
            Assert.assertEquals("旧任务", store.list().get(0).getSubject());

            persistence.release.countDown();
            write.get(2, TimeUnit.SECONDS);
            Assert.assertEquals("新任务", store.list().get(0).getSubject());
        } finally {
            persistence.release.countDown();
            executor.shutdownNow();
        }
    }

    private static final class BlockingPersistence implements TasklistPersistencePort {
        private boolean block;
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        @Override public List<SessionTaskItem> loadTodos(String sessionId) { return List.of(); }

        @Override public void replaceTodos(String sessionId, List<SessionTaskItem> items) {
            if (!block) {
                return;
            }
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        @Override public List<RuntimeBackgroundTask> loadBackgroundTasks(String sessionId) { return List.of(); }

        @Override public Optional<RuntimeBackgroundTask> findBackgroundTask(String sessionId, String taskId) {
            return Optional.empty();
        }

        @Override public void upsertBackgroundTask(String sessionId, RuntimeBackgroundTask task) {
        }
    }

    private static final class FailingPersistence implements TasklistPersistencePort {
        private boolean failing;
        private List<SessionTaskItem> stored = List.of();

        @Override public List<SessionTaskItem> loadTodos(String sessionId) { return stored; }

        @Override public void replaceTodos(String sessionId, List<SessionTaskItem> items) {
            if (failing) {
                throw new IllegalStateException("db down");
            }
            stored = List.copyOf(items);
        }

        @Override public List<RuntimeBackgroundTask> loadBackgroundTasks(String sessionId) { return List.of(); }

        @Override public Optional<RuntimeBackgroundTask> findBackgroundTask(String sessionId, String taskId) {
            return Optional.empty();
        }

        @Override public void upsertBackgroundTask(String sessionId, RuntimeBackgroundTask task) {
        }
    }
}
