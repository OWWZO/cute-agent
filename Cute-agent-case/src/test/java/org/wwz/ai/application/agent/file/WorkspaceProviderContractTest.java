package org.wwz.ai.application.agent.file;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContent;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContext;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceEntry;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceProvider;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRef;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceTree;

import java.io.OutputStream;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 用内存 Provider 模拟远端存储：内容走签名 URL。
 *
 * <p>证明应用层只依赖 {@link WorkspaceProvider} 契约，不含本地磁盘假设。
 * 文件变化感知走 home_version 探针，Provider 无 watch 契约。</p>
 */
public class WorkspaceProviderContractTest {

    @Test
    public void listsAndStatsThroughProviderWithoutLocalPaths() {
        InMemoryRemoteProvider provider = new InMemoryRemoteProvider();
        provider.putFile("reports/q4.pdf", 12L, "v1");
        WorkspaceFileApplicationService service = service(provider);
        // Tree now reads through the Home API, not the local provider.
        HomeFileClient homeClient = org.mockito.Mockito.mock(HomeFileClient.class);
        org.mockito.Mockito.when(homeClient.isAvailable()).thenReturn(true);
        org.mockito.Mockito.when(homeClient.stat(
                        org.mockito.Mockito.anyString(),
                        org.mockito.Mockito.anyString(),
                        org.mockito.Mockito.isNull()))
                .thenReturn(new HomeFileClient.HomeStat(
                        "user-1", "", true, "dir", true, null, null, null,
                        null, false, 3L));
        org.mockito.Mockito.when(homeClient.tree(
                        org.mockito.Mockito.anyString(),
                        org.mockito.Mockito.anyString(),
                        org.mockito.Mockito.anyString(),
                        org.mockito.Mockito.any(), org.mockito.Mockito.anyInt(),
                        org.mockito.Mockito.any()))
                .thenReturn(new HomeFileClient.HomeTree(
                        "user-1", "reports", false,
                        List.of(new HomeFileClient.Entry("q4.pdf",
                                "reports/q4.pdf", "file", false, 12L,
                                1760000000000L, null, null, 1L, false, 1)),
                        false, 3L));
        service.setHomeFileClient(homeClient);

        WorkspaceFileApplicationService.WorkspaceFileTree tree =
                service.listTree("user-1", "session-1", "reports", 100, 8, true);
        WorkspaceFileApplicationService.WorkspaceFileEntry stat =
                service.stat("user-1", "session-1", "reports/q4.pdf");

        Assert.assertEquals(1, tree.getFiles().size());
        Assert.assertEquals("reports/q4.pdf", tree.getFiles().get(0).getRelativePath());
        Assert.assertEquals("v1", stat.getVersion());
        Assert.assertEquals("remote", provider.lastRef.providerId());
        Assert.assertEquals("session-1", provider.lastRef.sessionId());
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

        };
        return new WorkspaceFileApplicationService(
                authorization,
                new WorkspaceProviderRegistry(List.of(provider)),
                context);
    }

    private static final class InMemoryRemoteProvider implements WorkspaceProvider {

        private final Map<String, Entry> files = new ConcurrentHashMap<>();
        private WorkspaceRef lastRef;

        private void putFile(String path, long size, String version) {
            files.put(path, new Entry(path, size, version));
        }

        @Override
        public String providerId() {
            return "remote";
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

        private record Entry(String path, long size, String version) {
        }
    }
}
