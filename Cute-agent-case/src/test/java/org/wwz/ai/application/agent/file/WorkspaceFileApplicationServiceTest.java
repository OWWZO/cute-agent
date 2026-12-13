package org.wwz.ai.application.agent.file;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceStore;

import java.nio.charset.StandardCharsets;
import java.util.List;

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

        Assert.assertEquals("report.md", content.fileName());
        Assert.assertEquals(5L, content.size());
        Assert.assertEquals("text/markdown; charset=utf-8", content.contentType());
        Assert.assertEquals("18bcfe56800-5-0", content.version());
        Assert.assertEquals(
                "hello",
                new String(content.resource().getInputStream().readAllBytes(), StandardCharsets.UTF_8)
        );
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
        return new WorkspaceFileApplicationService(authorization, store());
    }

    private static WorkspaceStore store() {
        return new WorkspaceStore() {
            @Override
            public WorkspaceTree list(String sessionId, String path, Integer limit, Integer maxDepth) {
                return new WorkspaceTree(
                        List.of(fileEntry()),
                        false,
                        1
                );
            }

            @Override
            public WorkspaceEntry stat(String sessionId, String path) {
                if ("notes".equals(path)) {
                    return new WorkspaceEntry("notes", "notes", true, 0L, 1L, "1-0-0", null);
                }
                return fileEntry();
            }

            @Override
            public WorkspaceContent open(String sessionId, String path) {
                Resource resource = new ByteArrayResource(
                        "hello".getBytes(StandardCharsets.UTF_8)
                );
                return new WorkspaceContent(
                        "report.md",
                        5L,
                        "text/markdown; charset=utf-8",
                        "18bcfe56800-5-0",
                        resource
                );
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
