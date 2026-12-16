package org.wwz.ai.application.agent.file;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceCapabilities;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceChangeEvent;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceChangeKind;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContent;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContext;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceEntry;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceProvider;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRef;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceTree;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 用内存 Provider 模拟远端存储：只有目录级失效、内容走签名 URL。
 *
 * <p>证明应用层只依赖 {@link WorkspaceProvider} 契约，不含本地磁盘假设。</p>
 */
public class WorkspaceProviderContractTest {

    @Test
    public void listsAndStatsThroughProviderWithoutLocalPaths() {
        InMemoryRemoteProvider provider = new InMemoryRemoteProvider();
        provider.putFile("reports/q4.pdf", 12L, "v1");
        WorkspaceFileApplicationService service = service(provider);

        WorkspaceFileApplicationService.WorkspaceFileTree tree =
                service.listTree("user-1", "session-1", "reports", 100, 8, true);
        WorkspaceFileApplicationService.WorkspaceFileEntry stat =
                service.stat("user-1", "session-1", "reports/q4.pdf");

        Assert.assertEquals(1, tree.getFiles().size());
        Assert.assertEquals("reports/q4.pdf", tree.getFiles().get(0).getRelativePath());
        Assert.assertEquals("v1", stat.getVersion());
        Assert.assertEquals("remote", provider.lastRef.providerId());
        Assert.assertEquals("root-1", provider.lastRef.rootSessionId());
    }

    @Test
    public void signedUrlContentIsReturnedAsRedirectWithoutLocalResource() {
        InMemoryRemoteProvider provider = new InMemoryRemoteProvider();
        provider.putFile("reports/q4.pdf", 12L, "v1");
        WorkspaceFileApplicationService service = service(provider);

        WorkspaceContent content = service.openContent("session-1", "reports/q4.pdf").content();

        Assert.assertTrue(content instanceof WorkspaceContent.SignedUrlContent);
        Assert.assertEquals(
                "https://storage.example/reports/q4.pdf?sign=1",
                ((WorkspaceContent.SignedUrlContent) content).url());
    }

    @Test
    public void directoryLevelInvalidationIsEnoughForFrontendRefresh() {
        InMemoryRemoteProvider provider = new InMemoryRemoteProvider();
        provider.putFile("reports/q4.pdf", 12L, "v1");
        WorkspaceFileApplicationService service = service(provider);
        List<WorkspaceChangeEvent> received = new ArrayList<>();

        WorkspaceProvider.WorkspaceWatch watch = provider.watch(
                new WorkspaceRef("remote", "session-1", "root-1"), "reports", false);
        provider.subscribe(
                new WorkspaceRef("remote", "session-1", "root-1"),
                watch.watchId(),
                received::add);
        provider.putFile("reports/q4.pdf", 13L, "v2");

        Assert.assertEquals(1, received.size());
        Assert.assertNull(received.get(0).changedPath());
        Assert.assertEquals(WorkspaceChangeKind.INVALIDATED, received.get(0).kind());
        Assert.assertTrue(received.get(0).invalidated());
        Assert.assertEquals(
                "v2",
                service.stat("user-1", "session-1", "reports/q4.pdf").getVersion());
    }

    @Test
    public void resyncSequenceIsExposedToCallers() {
        InMemoryRemoteProvider provider = new InMemoryRemoteProvider();
        provider.putFile("reports/q4.pdf", 12L, "v1");
        List<WorkspaceChangeEvent> received = new ArrayList<>();
        WorkspaceRef ref = new WorkspaceRef("remote", "session-1", "root-1");
        WorkspaceProvider.WorkspaceWatch watch = provider.watch(ref, "reports", false);
        provider.subscribe(ref, watch.watchId(), received::add);

        provider.forceResync("reports");

        Assert.assertEquals(1, received.size());
        Assert.assertEquals(WorkspaceChangeKind.RESYNC, received.get(0).kind());
        Assert.assertTrue(received.get(0).sequence() > 0);
    }

    private static WorkspaceFileApplicationService service(WorkspaceProvider provider) {
        ConversationSessionAuthorizationService authorization =
                new ConversationSessionAuthorizationService(null, null, null) {
                    @Override
                    public DialogueSession ensureExistingSessionAccessible(
                            String userId, String sessionId) {
                        return DialogueSession.builder()
                                .sessionId(sessionId).userId(userId).build();
                    }
                };
        WorkspaceContext context = new WorkspaceContext() {
            @Override
            public String providerId() {
                return "remote";
            }

            @Override
            public String resolveRootSessionId(String sessionId) {
                return "root-1";
            }
        };
        return new WorkspaceFileApplicationService(
                authorization,
                new WorkspaceProviderRegistry(List.of(provider)),
                context);
    }

    private static final class InMemoryRemoteProvider implements WorkspaceProvider {

        private final Map<String, Entry> files = new ConcurrentHashMap<>();
        private final Map<String, List<Consumer<WorkspaceChangeEvent>>> listeners =
                new ConcurrentHashMap<>();
        private final Map<String, String> watchDirs = new ConcurrentHashMap<>();
        private WorkspaceRef lastRef;
        private long sequence;

        private void putFile(String path, long size, String version) {
            files.put(path, new Entry(path, size, version));
            notifyDir(parent(path), null, WorkspaceChangeKind.INVALIDATED, true);
        }

        private void forceResync(String dir) {
            notifyDir(dir, null, WorkspaceChangeKind.RESYNC, true);
        }

        @Override
        public String providerId() {
            return "remote";
        }

        @Override
        public WorkspaceCapabilities capabilities() {
            return new WorkspaceCapabilities(false, false, true, true);
        }

        @Override
        public WorkspaceTree list(WorkspaceRef ref, String path, Integer limit,
                                  Integer maxDepth, boolean includeDirectories) {
            lastRef = ref;
            String prefix = path == null || path.isBlank() ? "" : path + "/";
            List<WorkspaceEntry> entries = files.values().stream()
                    .filter(entry -> entry.path.startsWith(prefix))
                    .map(entry -> new WorkspaceEntry(
                            entry.path,
                            entry.path.substring(entry.path.lastIndexOf('/') + 1),
                            false,
                            entry.size,
                            1760000000000L,
                            entry.version,
                            "application/pdf"))
                    .toList();
            return new WorkspaceTree(entries, false, entries.size());
        }

        @Override
        public WorkspaceEntry stat(WorkspaceRef ref, String path) {
            lastRef = ref;
            Entry entry = files.get(path);
            if (entry == null) {
                throw new org.wwz.ai.domain.agent.runtime.tool.workspace
                        .WorkspaceFileMissingException("文件不存在");
            }
            return new WorkspaceEntry(
                    entry.path,
                    entry.path.substring(entry.path.lastIndexOf('/') + 1),
                    false,
                    entry.size,
                    1760000000000L,
                    entry.version,
                    "application/pdf");
        }

        @Override
        public WorkspaceContent open(WorkspaceRef ref, String path) {
            lastRef = ref;
            Entry entry = files.get(path);
            if (entry == null) {
                throw new org.wwz.ai.domain.agent.runtime.tool.workspace
                        .WorkspaceFileMissingException("文件不存在");
            }
            return new WorkspaceContent.SignedUrlContent(
                    entry.path.substring(entry.path.lastIndexOf('/') + 1),
                    entry.size,
                    "application/pdf",
                    entry.version,
                    "https://storage.example/" + entry.path + "?sign=1",
                    1760000000000L
            );
        }

        @Override
        public void writeArchive(WorkspaceRef ref, OutputStream outputStream) {
            throw new UnsupportedOperationException();
        }

        @Override
        public WorkspaceWatch watch(WorkspaceRef ref, String relativeDir, boolean recursive) {
            String watchId = "remote-watch-" + watchDirs.size();
            watchDirs.put(watchId, relativeDir == null ? "" : relativeDir);
            return new WorkspaceWatch(watchId, relativeDir == null ? "" : relativeDir, recursive);
        }

        @Override
        public AutoCloseable subscribe(WorkspaceRef ref, String watchId,
                                       Consumer<WorkspaceChangeEvent> listener) {
            listeners.computeIfAbsent(watchId, ignored -> new CopyOnWriteArrayList<>())
                    .add(listener);
            return () -> listeners.getOrDefault(watchId, List.of()).remove(listener);
        }

        @Override
        public void unwatch(WorkspaceRef ref, String watchId) {
            watchDirs.remove(watchId);
            listeners.remove(watchId);
        }

        private void notifyDir(String dir, String changedPath,
                               WorkspaceChangeKind kind, boolean invalidated) {
            for (Map.Entry<String, String> watch : watchDirs.entrySet()) {
                if (!watch.getValue().equals(dir)) {
                    continue;
                }
                WorkspaceChangeEvent event = new WorkspaceChangeEvent(
                        "remote",
                        watch.getKey(),
                        "root-1",
                        "session-1",
                        dir,
                        changedPath,
                        kind,
                        ++sequence,
                        1760000000000L,
                        invalidated
                );
                for (Consumer<WorkspaceChangeEvent> listener
                        : listeners.getOrDefault(watch.getKey(), List.of())) {
                    listener.accept(event);
                }
            }
        }

        private static String parent(String path) {
            int index = path.lastIndexOf('/');
            return index <= 0 ? "" : path.substring(0, index);
        }

        private record Entry(String path, long size, String version) {
        }
    }
}
