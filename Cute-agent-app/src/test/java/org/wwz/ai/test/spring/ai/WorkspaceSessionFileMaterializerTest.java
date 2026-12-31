package org.wwz.ai.test.spring.ai;

import org.wwz.ai.test.support.FsHomeClient;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.adapter.port.FileArtifactPort;
import org.wwz.ai.domain.agent.runtime.command.AgentExecutionFile;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.workspace.MaterializedSessionFile;
import org.wwz.ai.domain.agent.runtime.tool.workspace.MaterializedSessionFile.Status;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceSessionFileMaterializer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.util.List;

/**
 * 会话附件落盘到 workspace 的测试。
 */
public class WorkspaceSessionFileMaterializerTest {

    private Path workspaceRoot;
    private FileArtifactPort fileArtifactPort;
    private WorkspaceSessionFileMaterializer materializer;
    private AgentContext agentContext;

    @Before
    public void setUp() throws Exception {
        workspaceRoot = Files.createDirectories(Files.createTempDirectory("cute-workspace-materialize").resolve("1/home/workspace"));
        WorkspaceRuntimeOptions options = WorkspaceRuntimeOptions.builder()
                .enabled(true)
                .homeRoot(workspaceRoot.getParent().getParent().getParent().toString())
                .build();
        WorkspaceService workspaceService = new WorkspaceService(options, new WorkspacePathGuard(), null, new org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths(org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions.builder().enabled(false).build()));
        workspaceService.setHomeFileClient(new FsHomeClient(workspaceRoot.getParent().getParent().getParent()));
        fileArtifactPort = Mockito.mock(FileArtifactPort.class);
        materializer = new WorkspaceSessionFileMaterializer(workspaceService, fileArtifactPort);

        agentContext = AgentContext.builder()
                .requestId("req-mat-001")
                .sessionId("session-mat-001")
                .userId("1").workspaceRoot("home:1")
                .build();
    }

    @Test
    public void shouldMaterializeSessionFilesIntoWorkspace() throws Exception {
        byte[] textBytes = "# notes\nhello workspace".getBytes(StandardCharsets.UTF_8);
        Mockito.when(fileArtifactPort.openStream("https://file.example.com/notes.md", 60L, 32L * 1024 * 1024))
                .thenAnswer(inv -> new java.io.ByteArrayInputStream(textBytes));

        List<MaterializedSessionFile> reports = materializer.materialize(agentContext, List.of(
                AgentExecutionFile.builder()
                        .fileName("notes.md")
                        .relativePath("notes.md")
                        .slot(1)
                        .assetKind("file")
                        .ossUrl("https://file.example.com/notes.md")
                        .build()
        ));

        Assert.assertEquals(1, reports.size());
        Assert.assertEquals(Status.READY, reports.get(0).status());
        Assert.assertEquals("notes.md", reports.get(0).relativePath());
        Assert.assertEquals(Integer.valueOf(1), reports.get(0).slot());
        Assert.assertEquals("file", reports.get(0).assetKind());
        Assert.assertEquals(Long.valueOf(textBytes.length), reports.get(0).fileSize());
        Path target = workspaceRoot.resolve("notes.md");
        Assert.assertTrue(Files.isRegularFile(target));
        Assert.assertTrue(Files.readString(target, StandardCharsets.UTF_8).contains("hello workspace"));
    }

    @Test
    public void shouldMaterializeBinaryXlsxWithoutUtf8Corruption() throws Exception {
        // minimal ZIP local file header magic used by real .xlsx
        byte[] xlsxMagic = new byte[]{0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x06, 0x00};
        Mockito.when(fileArtifactPort.openStream("https://file.example.com/data.xlsx", 60L, 32L * 1024 * 1024))
                .thenAnswer(inv -> new java.io.ByteArrayInputStream(xlsxMagic));

        List<MaterializedSessionFile> reports = materializer.materialize(agentContext, List.of(
                AgentExecutionFile.builder()
                        .fileName("data.xlsx")
                        .relativePath("data.xlsx")
                        .ossUrl("https://file.example.com/data.xlsx")
                        .build()
        ));

        Assert.assertEquals(1, reports.size());
        Assert.assertEquals(Status.READY, reports.get(0).status());
        Assert.assertEquals("data.xlsx", reports.get(0).relativePath());
        Path target = workspaceRoot.resolve("data.xlsx");
        Assert.assertTrue(Files.isRegularFile(target));
        byte[] onDisk = Files.readAllBytes(target);
        Assert.assertArrayEquals(xlsxMagic, onDisk);
    }

    @Test
    public void shouldRejectPathTraversalName() {
        List<MaterializedSessionFile> reports = materializer.materialize(agentContext, List.of(
                AgentExecutionFile.builder().fileName("../secret.txt").relativePath("../secret.txt").build()
        ));
        Assert.assertEquals(1, reports.size());
        Assert.assertEquals(Status.INVALID_PATH, reports.get(0).status());
        Assert.assertFalse(Files.exists(workspaceRoot.resolve("secret.txt")));
    }

    @Test
    public void shouldPreserveNestedRelativePathAcrossMaterialization() throws Exception {
        byte[] pngBytes = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47};
        Mockito.when(fileArtifactPort.openStream(
                        "https://file.example.com/desktop.png", 60L, 32L * 1024 * 1024))
                .thenAnswer(inv -> new java.io.ByteArrayInputStream(pngBytes));

        List<MaterializedSessionFile> reports = materializer.materialize(agentContext, List.of(
                AgentExecutionFile.builder()
                        .fileName("desktop.png")
                        .relativePath("test-page/screens/desktop.png")
                        .ossUrl("https://file.example.com/desktop.png")
                        .build()
        ));

        Assert.assertEquals(1, reports.size());
        Assert.assertEquals(Status.READY, reports.get(0).status());
        Assert.assertEquals("test-page/screens/desktop.png", reports.get(0).relativePath());
        Assert.assertTrue(Files.isRegularFile(workspaceRoot.resolve("test-page/screens/desktop.png")));
        Assert.assertFalse(Files.exists(workspaceRoot.resolve("desktop.png")));
    }

    @Test
    public void shouldKeepSameNamedFilesInDifferentDirectories() throws Exception {
        Mockito.when(fileArtifactPort.openStream(
                        "https://file.example.com/root-index", 60L, 32L * 1024 * 1024))
                .thenAnswer(inv -> new java.io.ByteArrayInputStream("<html>root</html>".getBytes(StandardCharsets.UTF_8)));
        Mockito.when(fileArtifactPort.openStream(
                        "https://file.example.com/cover-index", 60L, 32L * 1024 * 1024))
                .thenAnswer(inv -> new java.io.ByteArrayInputStream("<html>cover</html>".getBytes(StandardCharsets.UTF_8)));

        List<MaterializedSessionFile> reports = materializer.materialize(agentContext, List.of(
                AgentExecutionFile.builder()
                        .fileName("index.html")
                        .relativePath("index.html")
                        .ossUrl("https://file.example.com/root-index")
                        .build(),
                AgentExecutionFile.builder()
                        .fileName("index.html")
                        .relativePath("cover/index.html")
                        .ossUrl("https://file.example.com/cover-index")
                        .build()
        ));

        Assert.assertEquals(2, reports.size());
        Assert.assertEquals(Status.READY, reports.get(0).status());
        Assert.assertEquals("index.html", reports.get(0).relativePath());
        Assert.assertEquals(Status.READY, reports.get(1).status());
        Assert.assertEquals("cover/index.html", reports.get(1).relativePath());
        Assert.assertEquals("<html>root</html>",
                Files.readString(workspaceRoot.resolve("index.html"), StandardCharsets.UTF_8));
        Assert.assertEquals("<html>cover</html>",
                Files.readString(workspaceRoot.resolve("cover/index.html"), StandardCharsets.UTF_8));
    }

    @Test
    public void shouldRejectTraversalFromRelativePathEvenWhenDisplayNameIsSafe() throws Exception {
        Mockito.when(fileArtifactPort.openStream(
                        "https://file.example.com/secret", 60L, 32L * 1024 * 1024))
                .thenAnswer(inv -> new java.io.ByteArrayInputStream("secret".getBytes(StandardCharsets.UTF_8)));

        List<MaterializedSessionFile> reports = materializer.materialize(agentContext, List.of(
                AgentExecutionFile.builder()
                        .fileName("secret.txt")
                        .relativePath("../secret.txt")
                        .ossUrl("https://file.example.com/secret")
                        .build()
        ));

        Assert.assertEquals(1, reports.size());
        Assert.assertEquals(Status.INVALID_PATH, reports.get(0).status());
        Assert.assertFalse(Files.exists(workspaceRoot.resolve("secret.txt")));
    }

    @Test
    public void shouldRejectMissingRelativePath() {
        List<MaterializedSessionFile> reports = materializer.materialize(agentContext, List.of(
                AgentExecutionFile.builder()
                        .fileName("safe.txt")
                        .ossUrl("https://file.example.com/safe.txt")
                        .build()
        ));

        Assert.assertEquals(1, reports.size());
        Assert.assertEquals(Status.INVALID_PATH, reports.get(0).status());
        Assert.assertEquals("missing_relative_path", reports.get(0).reason());
        Mockito.verifyNoInteractions(fileArtifactPort);
    }

    @Test
    public void shouldReportMissingSourceUrl() {
        List<MaterializedSessionFile> reports = materializer.materialize(agentContext, List.of(
                AgentExecutionFile.builder().fileName("notes.md").relativePath("notes.md").build()
        ));

        Assert.assertEquals(1, reports.size());
        Assert.assertEquals(Status.NO_SOURCE_URL, reports.get(0).status());
        Assert.assertNull(reports.get(0).relativePath());
    }

    @Test
    public void shouldReportDownloadFailure() throws Exception {
        Mockito.when(fileArtifactPort.openStream(
                        "https://file.example.com/broken.pdf", 60L, 32L * 1024 * 1024))
                .thenThrow(new IOException("network down"));

        List<MaterializedSessionFile> reports = materializer.materialize(agentContext, List.of(
                AgentExecutionFile.builder()
                        .fileName("broken.pdf")
                        .relativePath("broken.pdf")
                        .mimeType("application/pdf")
                        .ossUrl("https://file.example.com/broken.pdf")
                        .build()
        ));

        Assert.assertEquals(1, reports.size());
        Assert.assertEquals(Status.DOWNLOAD_FAILED, reports.get(0).status());
        Assert.assertNull(reports.get(0).relativePath());
    }

    @Test
    public void shouldReportOversizedFileWithoutDownloading() {
        List<MaterializedSessionFile> reports = materializer.materialize(agentContext, List.of(
                AgentExecutionFile.builder()
                        .fileName("huge.zip")
                        .relativePath("huge.zip")
                        .fileSize(33 * 1024 * 1024)
                        .ossUrl("https://file.example.com/huge.zip")
                        .build()
        ));

        Assert.assertEquals(1, reports.size());
        Assert.assertEquals(Status.OVERSIZED, reports.get(0).status());
        Mockito.verifyNoInteractions(fileArtifactPort);
    }

    @Test
    public void shouldReportEmptyContent() throws Exception {
        Mockito.when(fileArtifactPort.openStream(
                        "https://file.example.com/empty.txt", 60L, 32L * 1024 * 1024))
                .thenAnswer(inv -> new java.io.ByteArrayInputStream(new byte[0]));

        List<MaterializedSessionFile> reports = materializer.materialize(agentContext, List.of(
                AgentExecutionFile.builder()
                        .fileName("empty.txt")
                        .relativePath("empty.txt")
                        .ossUrl("https://file.example.com/empty.txt")
                        .build()
        ));

        Assert.assertEquals(1, reports.size());
        Assert.assertEquals(Status.EMPTY_CONTENT, reports.get(0).status());
    }

    @Test
    public void shouldAddStableSuffixForDuplicateRelativePathWithinBatch() throws Exception {
        Mockito.when(fileArtifactPort.openStream(
                        "https://file.example.com/first.txt", 60L, 32L * 1024 * 1024))
                .thenAnswer(inv -> new java.io.ByteArrayInputStream("first".getBytes(StandardCharsets.UTF_8)));
        Mockito.when(fileArtifactPort.openStream(
                        "https://file.example.com/second.txt", 60L, 32L * 1024 * 1024))
                .thenAnswer(inv -> new java.io.ByteArrayInputStream("second".getBytes(StandardCharsets.UTF_8)));

        List<MaterializedSessionFile> reports = materializer.materialize(agentContext, List.of(
                AgentExecutionFile.builder()
                        .fileName("first.txt")
                        .slot(1)
                        .assetKind("file")
                        .relativePath("same.txt")
                        .ossUrl("https://file.example.com/first.txt")
                        .build(),
                AgentExecutionFile.builder()
                        .fileName("second.txt")
                        .slot(2)
                        .assetKind("file")
                        .relativePath("same.txt")
                        .ossUrl("https://file.example.com/second.txt")
                        .build()
        ));

        Assert.assertEquals(2, reports.size());
        Assert.assertEquals(Status.READY, reports.get(0).status());
        Assert.assertEquals("same.txt", reports.get(0).relativePath());
        Assert.assertEquals(Status.READY, reports.get(1).status());
        Assert.assertEquals("same-2.txt", reports.get(1).relativePath());
        Assert.assertEquals(Integer.valueOf(2), reports.get(1).slot());
        Assert.assertTrue(Files.isRegularFile(workspaceRoot.resolve("same-2.txt")));
    }

    @Test
    public void shouldReportWriteFailure() throws Exception {
        Files.createDirectories(workspaceRoot.resolve("blocked.txt"));
        Mockito.when(fileArtifactPort.openStream(
                        "https://file.example.com/blocked.txt", 60L, 32L * 1024 * 1024))
                .thenAnswer(inv -> new java.io.ByteArrayInputStream("blocked".getBytes(StandardCharsets.UTF_8)));

        List<MaterializedSessionFile> reports = materializer.materialize(agentContext, List.of(
                AgentExecutionFile.builder()
                        .fileName("blocked.txt")
                        .relativePath("blocked.txt")
                        .ossUrl("https://file.example.com/blocked.txt")
                        .build()
        ));

        Assert.assertEquals(1, reports.size());
        Assert.assertEquals(Status.WRITE_FAILED, reports.get(0).status());
    }

    @Test
    public void shouldReportWorkspaceUnavailablePerFile() {
        AgentContext withoutWorkspace = AgentContext.builder()
                .requestId("req-mat-no-workspace")
                .sessionId("session-mat-no-workspace")
                .build();

        List<MaterializedSessionFile> reports = materializer.materialize(withoutWorkspace, List.of(
                AgentExecutionFile.builder().fileName("a.txt").relativePath("a.txt").build(),
                AgentExecutionFile.builder().fileName("b.txt").relativePath("b.txt").build()
        ));

        Assert.assertEquals(2, reports.size());
        Assert.assertEquals(Status.WORKSPACE_UNAVAILABLE, reports.get(0).status());
        Assert.assertEquals(Status.WORKSPACE_UNAVAILABLE, reports.get(1).status());
    }

    @Test
    public void shouldReportInvalidWorkspaceRootPerFile() {
        AgentContext invalidRoot = AgentContext.builder()
                .requestId("req-mat-invalid-root")
                .sessionId("session-mat-invalid-root")
                .workspaceRoot("bad" + (char) 0 + "root")
                .build();

        List<MaterializedSessionFile> reports = materializer.materialize(invalidRoot, List.of(
                AgentExecutionFile.builder().fileName("a.txt").relativePath("a.txt").build()
        ));

        Assert.assertEquals(1, reports.size());
        Assert.assertEquals(Status.WORKSPACE_UNAVAILABLE, reports.get(0).status());
    }
}
