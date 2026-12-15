package org.wwz.ai.test.infrastructure;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceFileAccessDeniedException;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceFileMissingException;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceStore;
import org.wwz.ai.infrastructure.workspace.LocalFsWorkspaceStore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class LocalFsWorkspaceStoreTest {

    @Test
    public void listsFilesAndExcludesInternalDirectories() throws Exception {
        Path root = Files.createTempDirectory("workspace-file-list");
        Files.writeString(root.resolve("report.md"), "hello", StandardCharsets.UTF_8);
        Files.createDirectories(root.resolve("node_modules/pkg"));
        Files.writeString(root.resolve("node_modules/pkg/index.js"), "hidden", StandardCharsets.UTF_8);

        WorkspaceStore.WorkspaceTree tree = store(root).list("session-1", null, 100, 8);

        List<String> paths = tree.files().stream()
                .map(WorkspaceStore.WorkspaceEntry::relativePath)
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

        WorkspaceStore.WorkspaceTree tree =
                store(root).list("session-1", null, 100, 1, true);

        List<String> paths = tree.files().stream()
                .map(WorkspaceStore.WorkspaceEntry::relativePath)
                .toList();
        Assert.assertEquals(2, paths.size());
        Assert.assertTrue(paths.contains("notes"));
        Assert.assertTrue(paths.contains("root.txt"));
        WorkspaceStore.WorkspaceEntry notes = tree.files().stream()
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

        WorkspaceStore.WorkspaceTree tree =
                store(root).list("session-1", "notes", 100, 1, true);

        List<String> paths = tree.files().stream()
                .map(WorkspaceStore.WorkspaceEntry::relativePath)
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

        WorkspaceStore.WorkspaceTree tree =
                store(root).list("session-1", null, 2, 1, true);

        Assert.assertEquals(2, tree.files().size());
        Assert.assertFalse(tree.truncated());
    }

    @Test
    public void returnsEmptyTreeWhenWorkspaceRootDoesNotExist() throws Exception {
        Path root = Files.createTempDirectory("workspace-file-absent").resolve("absent");

        WorkspaceStore.WorkspaceTree tree = store(root).list("session-1", null, 100, 8);

        Assert.assertTrue(tree.files().isEmpty());
        Assert.assertFalse(tree.truncated());
    }

    @Test(expected = WorkspaceFileAccessDeniedException.class)
    public void rejectsPathTraversal() throws Exception {
        Path root = Files.createTempDirectory("workspace-file-guard");
        store(root).stat("session-1", "../outside.txt");
    }

    @Test
    public void opensFileContent() throws Exception {
        Path root = Files.createTempDirectory("workspace-file-content");
        Files.writeString(root.resolve("report.md"), "hello", StandardCharsets.UTF_8);

        WorkspaceStore.WorkspaceContent content =
                store(root).open("session-1", "report.md");

        Assert.assertEquals("report.md", content.fileName());
        Assert.assertEquals(5L, content.size());
        Assert.assertTrue(content.contentType().startsWith("text/markdown"));
        Assert.assertEquals(
                "hello",
                new String(content.resource().getInputStream().readAllBytes(), StandardCharsets.UTF_8)
        );
    }

    @Test
    public void reportsSameVersionForListStatAndOpen() throws Exception {
        Path root = Files.createTempDirectory("workspace-file-version");
        Files.writeString(root.resolve("report.md"), "hello", StandardCharsets.UTF_8);
        LocalFsWorkspaceStore store = store(root);

        WorkspaceStore.WorkspaceEntry listed = store
                .list("session-1", null, 100, 8)
                .files()
                .stream()
                .filter(entry -> "report.md".equals(entry.relativePath()))
                .findFirst()
                .orElseThrow();
        WorkspaceStore.WorkspaceEntry stat = store.stat("session-1", "report.md");
        WorkspaceStore.WorkspaceContent content = store.open("session-1", "report.md");

        Assert.assertNotNull(listed.version());
        Assert.assertEquals(listed.version(), stat.version());
        Assert.assertEquals(stat.version(), content.version());
    }

    @Test
    public void versionChangesAfterFileIsModified() throws Exception {
        Path root = Files.createTempDirectory("workspace-file-version-change");
        Path file = root.resolve("report.md");
        Files.writeString(file, "hello", StandardCharsets.UTF_8);
        LocalFsWorkspaceStore store = store(root);
        String before = store.stat("session-1", "report.md").version();

        Files.writeString(file, "hello, workspace", StandardCharsets.UTF_8);
        String after = store.stat("session-1", "report.md").version();

        Assert.assertNotEquals(before, after);
    }

    @Test(expected = WorkspaceFileMissingException.class)
    public void openingMissingFileFails() throws Exception {
        Path root = Files.createTempDirectory("workspace-file-missing");
        store(root).open("session-1", "absent.md");
    }

    private static LocalFsWorkspaceStore store(Path root) {
        WorkspaceService workspace = Mockito.mock(WorkspaceService.class);
        Mockito.when(workspace.isEnabled()).thenReturn(true);
        Mockito.when(workspace.resolveSessionWorkspaceRootReadOnly("session-1")).thenReturn(root);
        return new LocalFsWorkspaceStore(workspace, new WorkspacePathGuard());
    }
}
