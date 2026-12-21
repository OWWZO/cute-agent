package org.wwz.ai.infrastructure.workspace;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceAccessException;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceChangeEvent;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceChangeKind;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceProvider;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRef;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public class LocalFsWorkspaceProviderWatchTest {

    private static final WorkspaceRef REF =
            new WorkspaceRef("local", "session-1", "session-1");

    @Test
    public void emitsChangedPathForSingleFileWriteAndUnwatchesCleanly() throws Exception {
        Path root = Files.createTempDirectory("cute-watch-root");
        LocalFsWorkspaceProvider provider = provider(root);
        try {
            WorkspaceProvider.WorkspaceWatch registration = provider.watch(REF, "", false);
            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<WorkspaceChangeEvent> received = new AtomicReference<>();
            AutoCloseable subscription = provider.subscribe(REF, registration.watchId(), event -> {
                received.set(event);
                latch.countDown();
            });

            Files.writeString(root.resolve("notes.txt"), "hello");

            Assert.assertTrue("应收到文件变更事件", latch.await(4, TimeUnit.SECONDS));
            Assert.assertEquals("notes.txt", received.get().changedPath());
            Assert.assertEquals("", received.get().dirPath());
            Assert.assertFalse(received.get().invalidated());
            Assert.assertEquals(WorkspaceChangeKind.CREATED, received.get().kind());
            Assert.assertEquals("local", received.get().providerId());
            Assert.assertEquals(1L, received.get().sequence());

            subscription.close();
            provider.unwatch(REF, registration.watchId());
        } finally {
            provider.destroy();
        }
    }

    @Test
    public void rejectsTraversalAndAbsolutePaths() throws Exception {
        Path root = Files.createTempDirectory("cute-watch-guard");
        LocalFsWorkspaceProvider provider = provider(root);
        try {
            Assert.assertThrows(WorkspaceAccessException.class,
                    () -> provider.watch(REF, "../outside", false));
            Assert.assertThrows(WorkspaceAccessException.class,
                    () -> provider.watch(REF, root.toAbsolutePath().toString(), false));
        } finally {
            provider.destroy();
        }
    }

    @Test
    public void continuousWritesStillFlushWithinMaxWait() throws Exception {
        Path root = Files.createTempDirectory("cute-watch-continuous");
        LocalFsWorkspaceProvider provider = provider(root);
        try {
            WorkspaceProvider.WorkspaceWatch registration = provider.watch(REF, "", false);
            CountDownLatch latch = new CountDownLatch(1);
            provider.subscribe(REF, registration.watchId(), event -> {
                if (!event.invalidated()) {
                    latch.countDown();
                }
            });

            long deadline = System.currentTimeMillis() + 3_000L;
            int index = 0;
            while (System.currentTimeMillis() < deadline) {
                Files.writeString(root.resolve("build-" + (index % 5) + ".log"),
                        "line " + index++);
                Thread.sleep(40L);
            }

            Assert.assertTrue("持续写入时必须在最大等待窗口内推送一次",
                    latch.await(2, TimeUnit.SECONDS));
        } finally {
            provider.destroy();
        }
    }

    @Test
    public void emitsInvalidatedWhenWatchedDirectoryDisappears() throws Exception {
        Path root = Files.createTempDirectory("cute-watch-delete");
        Path nested = Files.createDirectory(root.resolve("reports"));
        LocalFsWorkspaceProvider provider = provider(root);
        try {
            WorkspaceProvider.WorkspaceWatch registration =
                    provider.watch(REF, "reports", false);
            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<WorkspaceChangeEvent> received = new AtomicReference<>();
            provider.subscribe(REF, registration.watchId(), event -> {
                if (event.invalidated()) {
                    received.set(event);
                    latch.countDown();
                }
            });

            Files.delete(nested);

            Assert.assertTrue("被监听目录删除后应发出 invalidated",
                    latch.await(4, TimeUnit.SECONDS));
            Assert.assertTrue(received.get().invalidated());
            Assert.assertEquals("reports", received.get().dirPath());
            Assert.assertEquals(WorkspaceChangeKind.INVALIDATED, received.get().kind());
        } finally {
            provider.destroy();
        }
    }

    private static LocalFsWorkspaceProvider provider(Path root) {
        WorkspaceService workspaceService = Mockito.mock(WorkspaceService.class);
        Mockito.when(workspaceService.isEnabled()).thenReturn(true);
        Mockito.when(workspaceService.resolveSessionWorkspaceRootReadOnly("session-1"))
                .thenReturn(root);
        return new LocalFsWorkspaceProvider(workspaceService, new WorkspacePathGuard());
    }
}
