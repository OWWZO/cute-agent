package org.wwz.ai.application.agent.file;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceCapabilities;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceChangeEvent;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContent;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceEntry;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceProvider;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRef;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceTree;

import java.io.OutputStream;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * 物理监听表是共享状态：并发注册/注销不能抛异常，也不能留下永不推送的僵尸监听。
 */
public class WorkspaceWatchRegistryConcurrencyTest {

    private static final WorkspaceRef REF = new WorkspaceRef("local", "view", "root");

    @Test
    public void concurrentRegisterAndUnregisterDoesNotThrow() throws Exception {
        FlakyProvider provider = new FlakyProvider();
        WorkspaceWatchRegistry registry = registryOf(provider);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        AtomicBoolean failed = new AtomicBoolean();
        AtomicInteger counter = new AtomicInteger();

        for (int i = 0; i < 200; i++) {
            pool.submit(() -> {
                try {
                    start.await();
                    String id = registry.register(
                            REF, "view", "user", "reports", false,
                            event -> counter.incrementAndGet()).watchId();
                    if (counter.get() % 3 == 0) {
                        registry.unregister("user", id);
                    }
                } catch (Exception e) {
                    failed.set(true);
                }
            });
        }
        start.countDown();
        pool.shutdown();
        Assert.assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
        Assert.assertFalse("并发注册/注销不得抛出异常", failed.get());
    }

    @Test
    public void subscribeFailureDoesNotLeaveZombieWatch() {
        FlakyProvider provider = new FlakyProvider();
        provider.failNextSubscribe = true;
        WorkspaceWatchRegistry registry = registryOf(provider);

        Assert.assertThrows(IllegalStateException.class, () -> registry.register(
                REF, "view", "user", "reports", false, event -> {
                }));
        Assert.assertEquals("失败后不能残留物理监听", 0, registry.activePhysicalWatchCount());
        Assert.assertEquals("失败后不能占用会话名额", 0, registry.activeWatchCount("view"));

        // 同一 key 再次注册必须能重新建立，而不是复用一个永不推送的监听。
        WorkspaceWatchRegistry.RegisteredWatch retry = registry.register(
                REF, "view", "user", "reports", false, event -> {
                });
        Assert.assertNotNull(retry.watchId());
        Assert.assertEquals(1, registry.activePhysicalWatchCount());
        provider.emit("reports/a.txt");
        Assert.assertEquals(1, provider.delivered.get());
    }

    @Test
    public void fanOutSurvivesConcurrentUnregister() throws Exception {
        FlakyProvider provider = new FlakyProvider();
        WorkspaceWatchRegistry registry = registryOf(provider);
        String watchId = registry.register(
                REF, "view", "user", "reports", false, event -> {
                }).watchId();
        CountDownLatch started = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);

        pool.submit(() -> {
            started.countDown();
            for (int i = 0; i < 500; i++) {
                provider.emit("reports/f" + i + ".txt");
            }
        });
        pool.submit(() -> {
            try {
                started.await();
                registry.unregister("user", watchId);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        pool.shutdown();
        Assert.assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
    }

    private static WorkspaceWatchRegistry registryOf(WorkspaceProvider provider) {
        return new WorkspaceWatchRegistry(
                new WorkspaceProviderRegistry(List.of(provider)));
    }

    private static final class FlakyProvider implements WorkspaceProvider {
        private final AtomicInteger watchSeq = new AtomicInteger();
        private final AtomicInteger delivered = new AtomicInteger();
        private volatile Consumer<WorkspaceChangeEvent> listener;
        private volatile boolean failNextSubscribe;

        @Override
        public String providerId() {
            return "local";
        }

        @Override
        public WorkspaceCapabilities capabilities() {
            return new WorkspaceCapabilities(true, true, false, false);
        }

        @Override
        public WorkspaceTree list(WorkspaceRef ref, String path, Integer limit,
                                  Integer maxDepth, boolean includeDirectories) {
            return null;
        }

        @Override
        public WorkspaceEntry stat(WorkspaceRef ref, String path) {
            return null;
        }

        @Override
        public WorkspaceContent open(WorkspaceRef ref, String path) {
            return null;
        }

        @Override
        public void writeArchive(WorkspaceRef ref, OutputStream outputStream) {
        }

        @Override
        public WorkspaceWatch watch(WorkspaceRef ref, String relativeDir, boolean recursive) {
            return new WorkspaceWatch("phys-" + watchSeq.incrementAndGet(), relativeDir, recursive);
        }

        @Override
        public AutoCloseable subscribe(WorkspaceRef ref, String watchId,
                                       Consumer<WorkspaceChangeEvent> listener) {
            if (failNextSubscribe) {
                failNextSubscribe = false;
                throw new IllegalStateException("subscribe failed");
            }
            this.listener = listener;
            return () -> {
            };
        }

        @Override
        public void unwatch(WorkspaceRef ref, String watchId) {
        }

        private void emit(String path) {
            Consumer<WorkspaceChangeEvent> current = listener;
            if (current != null) {
                current.accept(new WorkspaceChangeEvent(
                        "local", "phys", "root", "view", "reports", path,
                        org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceChangeKind.MODIFIED,
                        1L, System.currentTimeMillis(), false));
                delivered.incrementAndGet();
            }
        }
    }
}
