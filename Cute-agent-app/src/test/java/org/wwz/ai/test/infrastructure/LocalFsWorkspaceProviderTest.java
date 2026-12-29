package org.wwz.ai.test.infrastructure;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContent;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceEntry;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceFileAccessDeniedException;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceFileMissingException;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceProvider;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRef;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceTree;
import org.wwz.ai.infrastructure.workspace.LocalFsWorkspaceProvider;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public class LocalFsWorkspaceProviderTest {

    private static final WorkspaceRef REF =
            new WorkspaceRef("local", "session-1");

    @Test
    public void listsFilesAndExcludesInternalDirectories() throws Exception {
        Path root = Files.createTempDirectory("workspace-file-list");
        Files.writeString(root.resolve("report.md"), "hello", StandardCharsets.UTF_8);
        Files.createDirectories(root.resolve("node_modules/pkg"));
        Files.writeString(root.resolve("node_modules/pkg/index.js"), "hidden", StandardCharsets.UTF_8);

        WorkspaceTree tree = provider(root).list(REF, null, 100, 8, false);

        List<String> paths = tree.files().stream()
                .map(WorkspaceEntry::relativePath)
                .toList();
        Assert.assertEquals(List.of("report.md"), paths);
        Assert.assertFalse(tree.truncated());
    }

    @Test
    public void listsOnlyCurrentDirectoryLayerWhenDirectoriesRequested() throws Exception {
        Path root = Files.createTempDirectory("workspace-directory-layer");
        Files.createDirectories(root.resolve("notes/sub"));
        Files.writeString(root.resolve("notes/report.md"), "hello", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("notes/sub/child.md"), "child", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("root.txt"), "root", StandardCharsets.UTF_8);
        Files.createDirectories(root.resolve("node_modules/pkg"));
        Files.writeString(root.resolve("node_modules/pkg/index.js"), "hidden", StandardCharsets.UTF_8);

        WorkspaceTree tree = provider(root).list(REF, null, 100, 1, true);

        List<String> paths = tree.files().stream()
                .map(WorkspaceEntry::relativePath)
                .toList();
        Assert.assertEquals(2, paths.size());
        Assert.assertTrue(paths.contains("notes"));
        Assert.assertTrue(paths.contains("root.txt"));
        WorkspaceEntry notes = tree.files().stream()
                .filter(entry -> "notes".equals(entry.relativePath()))
                .findFirst()
                .orElseThrow();
        Assert.assertTrue(notes.directory());
        Assert.assertNull(notes.contentType());
        Assert.assertFalse(tree.truncated());
    }

    @Test
    public void listsChildDirectoryLayerByPath() throws Exception {
        Path root = Files.createTempDirectory("workspace-directory-child");
        Files.createDirectories(root.resolve("notes/sub"));
        Files.writeString(root.resolve("notes/report.md"), "hello", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("notes/sub/child.md"), "child", StandardCharsets.UTF_8);

        WorkspaceTree tree = provider(root).list(REF, "notes", 100, 1, true);

        List<String> paths = tree.files().stream()
                .map(WorkspaceEntry::relativePath)
                .toList();
        Assert.assertEquals(2, paths.size());
        Assert.assertTrue(paths.contains("notes/report.md"));
        Assert.assertTrue(paths.contains("notes/sub"));
        Assert.assertTrue(tree.files().stream()
                .anyMatch(entry -> "notes/sub".equals(entry.relativePath()) && entry.directory()));
    }

    @Test
    public void doesNotMarkDirectoryLayerTruncatedWhenLimitMatchesExactly() throws Exception {
        Path root = Files.createTempDirectory("workspace-directory-limit");
        Files.createDirectories(root.resolve("alpha"));
        Files.writeString(root.resolve("root.txt"), "root", StandardCharsets.UTF_8);

        WorkspaceTree tree = provider(root).list(REF, null, 2, 1, true);

        Assert.assertEquals(2, tree.files().size());
        Assert.assertFalse(tree.truncated());
    }

    @Test
    public void returnsEmptyTreeWhenWorkspaceRootDoesNotExist() throws Exception {
        Path root = Files.createTempDirectory("workspace-file-absent").resolve("absent");

        WorkspaceTree tree = provider(root).list(REF, null, 100, 8, false);

        Assert.assertTrue(tree.files().isEmpty());
        Assert.assertFalse(tree.truncated());
    }

    @Test(expected = WorkspaceFileAccessDeniedException.class)
    public void rejectsPathTraversal() throws Exception {
        Path root = Files.createTempDirectory("workspace-file-guard");
        provider(root).stat(REF, "../outside.txt");
    }

    @Test
    public void opensFileContent() throws Exception {
        Path root = Files.createTempDirectory("workspace-file-content");
        Files.writeString(root.resolve("report.md"), "hello", StandardCharsets.UTF_8);

        WorkspaceContent content = provider(root).open(REF, "report.md");
        WorkspaceContent.StreamContent stream = (WorkspaceContent.StreamContent) content;

        Assert.assertEquals("report.md", stream.fileName());
        Assert.assertEquals(5L, stream.size());
        Assert.assertTrue(stream.contentType().startsWith("text/markdown"));
        Assert.assertEquals(
                "hello",
                new String(stream.opener().open().readAllBytes(), StandardCharsets.UTF_8)
        );
    }

    @Test
    public void reportsSameVersionForListStatAndOpen() throws Exception {
        Path root = Files.createTempDirectory("workspace-file-version");
        Files.writeString(root.resolve("report.md"), "hello", StandardCharsets.UTF_8);
        LocalFsWorkspaceProvider provider = provider(root);

        WorkspaceEntry listed = provider
                .list(REF, null, 100, 8, false)
                .files()
                .stream()
                .filter(entry -> "report.md".equals(entry.relativePath()))
                .findFirst()
                .orElseThrow();
        WorkspaceEntry stat = provider.stat(REF, "report.md");
        WorkspaceContent content = provider.open(REF, "report.md");

        Assert.assertNotNull(listed.version());
        Assert.assertEquals(listed.version(), stat.version());
        Assert.assertEquals(stat.version(), content.version());
    }

    @Test
    public void versionChangesAfterFileIsModified() throws Exception {
        Path root = Files.createTempDirectory("workspace-file-version-change");
        Path file = root.resolve("report.md");
        Files.writeString(file, "hello", StandardCharsets.UTF_8);
        LocalFsWorkspaceProvider provider = provider(root);
        String before = provider.stat(REF, "report.md").version();

        Files.writeString(file, "hello, workspace", StandardCharsets.UTF_8);
        String after = provider.stat(REF, "report.md").version();

        Assert.assertNotEquals(before, after);
    }

    @Test(expected = WorkspaceFileMissingException.class)
    public void openingMissingFileFails() throws Exception {
        Path root = Files.createTempDirectory("workspace-file-missing");
        provider(root).open(REF, "absent.md");
    }

    @Test
    public void archiveKeepsLegitimateDoubleDotFileName() throws Exception {
        Path root = Files.createTempDirectory("workspace-archive");
        Files.writeString(root.resolve("a..b.txt"), "visible", StandardCharsets.UTF_8);

        Set<String> entries = archiveEntries(provider(root), root);

        Assert.assertTrue(entries.contains("a..b.txt"));
    }

    @Test
    public void archiveSkipsSymbolicLinkThatEscapesWorkspace() throws Exception {
        Path temp = Files.createTempDirectory("workspace-archive-link");
        Path root = Files.createDirectory(temp.resolve("root"));
        Path outside = Files.writeString(
                temp.resolve("outside.txt"), "secret", StandardCharsets.UTF_8);
        try {
            Files.createSymbolicLink(root.resolve("leak.txt"), outside);
        } catch (UnsupportedOperationException | IOException e) {
            org.junit.Assume.assumeNoException("当前文件系统不支持符号链接", e);
        }

        Set<String> entries = archiveEntries(provider(root), root);

        Assert.assertFalse(entries.contains("leak.txt"));
    }

    @Test
    public void archiveZipsNestedFilesWithRelativePaths() throws Exception {
        Path root = Files.createTempDirectory("workspace-archive-nested");
        Files.createDirectories(root.resolve("site/css"));
        Files.writeString(root.resolve("site/index.html"), "<html></html>", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("site/css/style.css"), "body{}", StandardCharsets.UTF_8);

        Set<String> entries = archiveEntries(provider(root), root);

        Assert.assertTrue(entries.contains("site/index.html"));
        Assert.assertTrue(entries.contains("site/css/style.css"));
    }

    @Test
    public void denylistAndSyncSkipNeverListStatOpenOrArchive() throws Exception {
        Path root = Files.createTempDirectory("workspace-denylist");
        Files.createDirectories(root.resolve("workspace/target"));
        Files.writeString(root.resolve("workspace/.env"), "SECRET=x");
        Files.writeString(root.resolve("workspace/ok.txt"), "ok");
        Files.writeString(root.resolve("workspace/target/inner.txt"), "x");
        LocalFsWorkspaceProvider provider = provider(root);

        List<String> paths = provider.list(REF, null, 100, 8, true).files()
                .stream().map(WorkspaceEntry::relativePath).toList();
        Assert.assertTrue(paths.contains("workspace/ok.txt"));
        Assert.assertFalse(paths.toString(), paths.stream()
                .anyMatch(p -> p.contains(".env") || p.contains("target")));
        try {
            provider.stat(REF, "workspace/.env");
            Assert.fail("stat .env must be denied");
        } catch (WorkspaceFileAccessDeniedException expected) {
        }
        try {
            provider.open(REF, "workspace/.env");
            Assert.fail("open .env must be denied");
        } catch (WorkspaceFileAccessDeniedException expected) {
        }
        Set<String> entries = archiveEntries(provider, root);
        Assert.assertTrue(entries.contains("workspace/ok.txt"));
        Assert.assertFalse(entries.toString(), entries.stream()
                .anyMatch(p -> p.contains(".env") || p.contains("target")));
    }

    private static Set<String> archiveEntries(
            LocalFsWorkspaceProvider provider, Path root) throws IOException {
        Assert.assertTrue(Files.isDirectory(root));
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        provider.writeArchive(REF, output);

        Set<String> entries = new HashSet<>();
        try (ZipInputStream zip = new ZipInputStream(
                new ByteArrayInputStream(output.toByteArray()), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                entries.add(entry.getName().replace('\\', '/'));
            }
        }
        return entries;
    }

    private static LocalFsWorkspaceProvider provider(Path root) {
        WorkspaceService workspace = Mockito.mock(WorkspaceService.class);
        Mockito.when(workspace.isEnabled()).thenReturn(true);
        Mockito.when(workspace.resolveSessionWorkspaceRootReadOnly("session-1")).thenReturn(root);
        return new LocalFsWorkspaceProvider(workspace, new WorkspacePathGuard());
    }
}
