package org.wwz.ai.application.agent.file;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceFileAccessDeniedException;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceFileMissingException;

import java.util.List;

public class WorkspaceFileApplicationServiceTest {

    @Test
    public void listTreeBuildsTokenlessContentUrls() {
        WorkspaceFileApplicationService service = service();
        service.setHomeFileClient(homeClientWithVersion(42L));
        WorkspaceFileApplicationService.WorkspaceFileTree tree =
                service.listTree("user-1", "session-1", null, 100, 8);

        // Tree comes from the Home API (same source as list), and
        // denylist / sync-skip entries never reach the panel or a ticket.
        Assert.assertEquals(1, tree.getFiles().size());
        WorkspaceFileApplicationService.WorkspaceFileEntry file = tree.getFiles().get(0);
        Assert.assertEquals("workspace/report.md", file.getRelativePath());
        Assert.assertEquals(
                "/api/agent/workspace/session-1/content?path=workspace%2Freport.md&v=7",
                file.getPreviewUrl()
        );
        Assert.assertEquals("7", file.getVersion());
        Assert.assertFalse(file.getPreviewUrl().contains("token="));
        Assert.assertEquals(file.getPreviewUrl() + "&download=1", file.getDownloadUrl());
    }

    @Test
    public void listTreePreviewUrlDirectSignedPythonUrl() {
        WorkspaceFileApplicationService service = service();
        service.setHomeFileClient(homeClientWithVersion(42L));
        HomeFileTransferApplicationService transfer =
                Mockito.mock(HomeFileTransferApplicationService.class);
        Mockito.when(transfer.signedPreviewUrl("user-1", "workspace/report.md", "7"))
                .thenReturn("http://127.0.0.1:1601/v1/home/transfer/preview?ticket=t&v=7");
        service.setTransferService(transfer);
        WorkspaceFileApplicationService.WorkspaceFileTree tree =
                service.listTree("user-1", "session-1", null, 100, 8);
        // Direct signed Python URL: a cross-origin fetch through the Java
        // content 302 gets its Origin tainted and Python returns no ACAO.
        Assert.assertEquals(
                "http://127.0.0.1:1601/v1/home/transfer/preview?ticket=t&v=7",
                tree.getFiles().get(0).getPreviewUrl());
    }

    @Test
    public void directoryEntriesDoNotExposeContentUrls() {
        WorkspaceFileApplicationService service = service();
        service.setHomeFileClient(homeClientWithVersion(42L));
        WorkspaceFileApplicationService.WorkspaceFileEntry entry =
                service.stat("user-1", "session-1", "notes");

        Assert.assertTrue(entry.isDirectory());
        Assert.assertEquals("notes", entry.getRelativePath());
        Assert.assertNull(entry.getPreviewUrl());
        Assert.assertNull(entry.getDownloadUrl());
    }

    @Test
    public void statFileGoesThroughHomeApi() {
        WorkspaceFileApplicationService service = service();
        service.setHomeFileClient(homeClientWithVersion(42L));
        WorkspaceFileApplicationService.WorkspaceFileEntry entry =
                service.stat("user-1", "session-1", "workspace/report.md");

        Assert.assertFalse(entry.isDirectory());
        Assert.assertEquals("workspace/report.md", entry.getRelativePath());
        Assert.assertEquals("report.md", entry.getName());
        Assert.assertEquals(5L, entry.getSize());
        Assert.assertEquals("7", entry.getVersion());
        Assert.assertTrue(entry.getPreviewUrl().contains("workspace%2Freport.md"));
    }

    @Test
    public void statMissingThrowsMissingAndDeniedThrowsDenied() {
        WorkspaceFileApplicationService service = service();
        service.setHomeFileClient(homeClientWithVersion(42L));
        try {
            service.stat("user-1", "session-1", "workspace/nope.md");
            Assert.fail("expected WorkspaceFileMissingException");
        } catch (WorkspaceFileMissingException expected) {
            // 与旧本地 stat 不存在口径一致
        }
        try {
            service.stat("user-1", "session-1", "workspace/.env");
            Assert.fail("expected WorkspaceFileAccessDeniedException");
        } catch (WorkspaceFileAccessDeniedException expected) {
            // denylist 不查存在性
        }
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
                        Mockito.any()))
                .thenAnswer(invocation -> {
                    String path = invocation.getArgument(1);
                    if (path == null || path.isEmpty()) {
                        return new HomeFileClient.HomeStat(
                                "user-1", "", true, "dir", true, null, null, null,
                                null, false, version);
                    }
                    if ("notes".equals(path)) {
                        return new HomeFileClient.HomeStat(
                                "user-1", "notes", true, "dir", true, null, 1L, null,
                                null, false, version);
                    }
                    if ("workspace/report.md".equals(path)) {
                        return new HomeFileClient.HomeStat(
                                "user-1", path, true, "file", false, 5L,
                                1_700_000_000_000L, null, 7L, false, version);
                    }
                    return new HomeFileClient.HomeStat(
                            "user-1", path, false, null, false, null, null, null,
                            null, false, version);
                });
        Mockito.when(client.tree(Mockito.anyString(), Mockito.anyString(),
                        Mockito.anyString(), Mockito.any(), Mockito.anyInt(),
                        Mockito.any()))
                .thenReturn(new HomeFileClient.HomeTree(
                        "user-1", "", false,
                        List.of(
                                new HomeFileClient.Entry("report.md",
                                        "workspace/report.md", "file", false,
                                        5L, 1_700_000_000_000L, null, null,
                                        7L, false, 2),
                                new HomeFileClient.Entry(".env",
                                        "workspace/.env", "file", false,
                                        9L, 1L, null, null, 8L, false, 2),
                                new HomeFileClient.Entry("index.js",
                                        "workspace/node_modules/index.js",
                                        "file", false, 9L, 1L, null, null,
                                        9L, false, 3)),
                        false, version));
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
        return new WorkspaceFileApplicationService(authorization);
    }
}
