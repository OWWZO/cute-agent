package org.wwz.ai.application.agent.file;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceCapabilities;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceChangeEvent;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContent;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContext;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceEntry;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceProvider;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRef;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceTree;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Consumer;

public class WorkspaceFileApplicationServiceTest {

    @Test
    public void listTreeBuildsTokenlessContentUrls() {
        WorkspaceFileApplicationService.WorkspaceFileTree tree =
                service().listTree("user-1", "session-1", null, 100, 8);

        Assert.assertEquals(1, tree.getFiles().size());
        WorkspaceFileApplicationService.WorkspaceFileEntry file = tree.getFiles().get(0);
        Assert.assertEquals("notes/report.md", file.getRelativePath());
        Assert.assertEquals(
                "/api/agent/workspace/session-1/content?path=notes%2Freport.md&v=18bcfe56800-5-0",
                file.getPreviewUrl()
        );
        Assert.assertEquals("18bcfe56800-5-0", file.getVersion());
        Assert.assertFalse(file.getPreviewUrl().contains("token="));
        Assert.assertEquals(file.getPreviewUrl() + "&download=1", file.getDownloadUrl());
    }

    @Test
    public void directoryEntriesDoNotExposeContentUrls() {
        WorkspaceFileApplicationService.WorkspaceFileEntry entry =
                service().stat("user-1", "session-1", "notes");

        Assert.assertTrue(entry.isDirectory());
        Assert.assertNull(entry.getPreviewUrl());
        Assert.assertNull(entry.getDownloadUrl());
    }

    @Test
    public void openContentReturnsStoreResource() throws Exception {
        WorkspaceFileApplicationService.WorkspaceFileContent content =
                service().openContent("session-1", "notes/report.md");

        WorkspaceContent.StreamContent stream =
                (WorkspaceContent.StreamContent) content.content();
        Assert.assertEquals("report.md", stream.fileName());
        Assert.assertEquals(5L, stream.size());
        Assert.assertEquals("text/markdown; charset=utf-8", stream.contentType());
        Assert.assertEquals("18bcfe56800-5-0", stream.version());
        Assert.assertEquals(
                "hello",
                new String(stream.opener().open().readAllBytes(), StandardCharsets.UTF_8)
        );
    }

    @Test
    public void homeVersionProbeReturnsJournalVersion() {
        WorkspaceFileApplicationService service = service();
        service.setHomeFileClient(homeClientWithVersion(42L));

        Assert.assertEquals(42L, service.homeVersion("user-1", "session-1"));
    }

    @Test
    public void listTreeWithUnchangedKnownVersionReturnsNullFor304() {
        WorkspaceFileApplicationService service = service();
        service.setHomeFileClient(homeClientWithVersion(42L));

        Assert.assertNull(service.listTree(
                "user-1", "session-1", null, 100, 8, false, 42L));
    }

    @Test
    public void listTreeWithChangedKnownVersionReturnsTreeAndNewVersion() {
        WorkspaceFileApplicationService service = service();
        service.setHomeFileClient(homeClientWithVersion(43L));

        WorkspaceFileApplicationService.WorkspaceFileTree tree = service.listTree(
                "user-1", "session-1", null, 100, 8, false, 42L);

        Assert.assertNotNull(tree);
        Assert.assertEquals(Long.valueOf(43L), tree.getHomeVersion());
        Assert.assertEquals(1, tree.getFiles().size());
    }

    private static HomeFileClient homeClientWithVersion(long version) {
        HomeFileClient client = Mockito.mock(HomeFileClient.class);
        Mockito.when(client.isAvailable()).thenReturn(true);
        Mockito.when(client.stat(Mockito.anyString(), Mockito.anyString(),
                        Mockito.isNull()))
                .thenReturn(new HomeFileClient.HomeStat(
                        "user-1", "", true, "dir", true, null, null, null,
                        null, false, version));
        return client;
    }

    private static WorkspaceFileApplicationService service() {
        ConversationSessionAuthorizationService authorization =
                Mockito.mock(ConversationSessionAuthorizationService.class);
        Mockito.when(authorization.ensureExistingSessionAccessible(
                        Mockito.anyString(), Mockito.anyString()))
                .thenAnswer(invocation -> DialogueSession.builder()
                        .sessionId(invocation.getArgument(1))
                        .userId(invocation.getArgument(0))
                        .build());
        return new WorkspaceFileApplicationService(
                authorization, new WorkspaceProviderRegistry(List.of(provider())),
                new WorkspaceContext() {
                    @Override
                    public String providerId() {
                        return "local";
                    }

                    @Override
                    public String resolveRootSessionId(String sessionId) {
                        return "root-1";
                    }
                });
    }

    private static WorkspaceProvider provider() {
        return new WorkspaceProvider() {
            @Override
            public WorkspaceCapabilities capabilities() {
                return new WorkspaceCapabilities(true, true, false, false);
            }

            @Override
            public String providerId() {
                return "local";
            }

            @Override
            public WorkspaceTree list(WorkspaceRef ref,
                                      String path,
                                      Integer limit,
                                      Integer maxDepth,
                                      boolean includeDirectories) {
                return new WorkspaceTree(
                        List.of(fileEntry()),
                        false,
                        1
                );
            }

            @Override
            public WorkspaceEntry stat(WorkspaceRef ref, String path) {
                if ("notes".equals(path)) {
                    return new WorkspaceEntry("notes", "notes", true, 0L, 1L, "1-0-0", null);
                }
                return fileEntry();
            }

            @Override
            public WorkspaceContent open(WorkspaceRef ref, String path) {
                return new WorkspaceContent.StreamContent(
                        "report.md",
                        5L,
                        "text/markdown; charset=utf-8",
                        "18bcfe56800-5-0",
                        () -> new ByteArrayInputStream(
                                "hello".getBytes(StandardCharsets.UTF_8))
                );
            }

            @Override
            public void writeArchive(WorkspaceRef ref, java.io.OutputStream outputStream) {
                throw new UnsupportedOperationException();
            }

            @Override
            public WorkspaceWatch watch(WorkspaceRef ref, String relativeDir, boolean recursive) {
                throw new UnsupportedOperationException();
            }

            @Override
            public AutoCloseable subscribe(WorkspaceRef ref,
                                           String watchId,
                                           Consumer<WorkspaceChangeEvent> listener) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void unwatch(WorkspaceRef ref, String watchId) {
                throw new UnsupportedOperationException();
            }

            private WorkspaceEntry fileEntry() {
                return new WorkspaceEntry(
                        "notes/report.md",
                        "report.md",
                        false,
                        5L,
                        1_700_000_000_000L,
                        "18bcfe56800-5-0",
                        "text/markdown; charset=utf-8"
                );
            }
        };
    }
}
