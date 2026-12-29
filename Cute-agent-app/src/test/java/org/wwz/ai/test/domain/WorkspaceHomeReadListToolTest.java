package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.adapter.port.HomeClientException;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentContextFactory;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceListTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRef;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceWriteTool;
import org.wwz.ai.infrastructure.workspace.LocalFsWorkspaceProvider;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 阶段1读路径：read/list 走 HomeFileClient（cwd 为基准），
 * 本地 write 与 Home read 同一 cwd 语义互通；无 userId 走旧本地路径。
 */
public class WorkspaceHomeReadListToolTest {

    /** 模拟 Python Home 服务：homeData/<owner>/home + cwd 相对解析。 */
    static final class FsHomeClient implements HomeFileClient {
        private final Path homeData;

        FsHomeClient(Path homeData) {
            this.homeData = homeData;
        }

        private Path resolve(String ownerId, String path, String cwd) {
            Path home = homeData.resolve(ownerId).resolve("home");
            Path base = cwd == null || cwd.isBlank() ? home : home.resolve(cwd);
            Path target = path == null || path.isBlank() || ".".equals(path)
                    ? base : base.resolve(path);
            return target.normalize();
        }

        private String logical(String ownerId, Path target) {
            Path home = homeData.resolve(ownerId).resolve("home");
            return home.relativize(target).toString().replace('\\', '/');
        }

        @Override
        public HomeStat stat(String ownerId, String path, String cwd) {
            Path target = resolve(ownerId, path, cwd);
            boolean exists = Files.exists(target);
            try {
                return new HomeStat(ownerId, logical(ownerId, target), exists,
                        Files.isDirectory(target) ? "dir" : "file",
                        Files.isDirectory(target),
                        exists && !Files.isDirectory(target) ? Files.size(target) : null,
                        exists ? Files.getLastModifiedTime(target).toMillis() : null,
                        null, null, false, 1L);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        public HomeList list(String ownerId, String path, String cwd, String cursor, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public HomeTree tree(String ownerId, String path, String cwd,
                             Integer maxDepth, int maxEntries, Long knownVersion) {
            Path dir = resolve(ownerId, path, cwd);
            if (!Files.isDirectory(dir)) {
                throw new HomeClientException(400, "HOME_NOT_DIR", "path is not a directory");
            }
            List<Entry> entries = new ArrayList<>();
            try (var walk = Files.walk(dir, maxDepth == null ? 2 : maxDepth)) {
                walk.filter(p -> !p.equals(dir)).sorted().forEach(p -> {
                    try {
                        entries.add(new Entry(p.getFileName().toString(), logical(ownerId, p),
                                Files.isDirectory(p) ? "dir" : "file", Files.isDirectory(p),
                                Files.isDirectory(p) ? null : Files.size(p),
                                Files.getLastModifiedTime(p).toMillis(), null, null, null,
                                false, dir.relativize(p).getNameCount()));
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
            boolean truncated = entries.size() > maxEntries;
            return new HomeTree(ownerId, logical(ownerId, dir), false,
                    truncated ? entries.subList(0, maxEntries) : entries, truncated, 1L);
        }

        @Override
        public HomeRead read(String ownerId, String path, String cwd, ReadOptions options) {
            Path target = resolve(ownerId, path, cwd);
            try {
                byte[] all = Files.readAllBytes(target);
                long offset = options.offset() == null ? 0 : options.offset();
                long limit = options.limitBytes() == null ? all.length : options.limitBytes();
                int from = (int) Math.min(offset, all.length);
                int to = (int) Math.min(all.length, from + limit);
                byte[] slice = java.util.Arrays.copyOfRange(all, from, to);
                String content;
                String base64 = null;
                try {
                    content = new String(slice, StandardCharsets.UTF_8);
                    if (!java.util.Arrays.equals(
                            content.getBytes(StandardCharsets.UTF_8), slice)) {
                        throw new IllegalArgumentException("not utf8");
                    }
                } catch (RuntimeException e) {
                    content = null;
                    base64 = java.util.Base64.getEncoder().encodeToString(slice);
                }
                return new HomeRead(ownerId, logical(ownerId, target), true, false, 1L,
                        (long) all.length, Files.getLastModifiedTime(target).toMillis(),
                        null, null, content, base64, base64 == null ? "utf-8" : "base64",
                        offset, (long) slice.length, to < all.length,
                        to < all.length ? (long) to : null, null, null, null, null);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
        @Override
        public HomeWrite write(String ownerId, String path, String cwd, WriteOptions options) {
            throw new UnsupportedOperationException();
        }

        @Override
        public HomeEdit edit(String ownerId, String path, String cwd, EditOptions options) {
            throw new UnsupportedOperationException();
        }

        @Override
        public HomeGlob glob(String ownerId, String pattern, String path, String cwd,
                             int maxResults) {
            throw new UnsupportedOperationException();
        }

        @Override
        public HomeGrep grep(String ownerId, String pattern, String path, String cwd,
                             GrepOptions options) {
            throw new UnsupportedOperationException();
        }
    }

    private WorkspaceService newService(Path homeData, WorkspaceRuntimeOptions options) {
        return new WorkspaceService(options, new WorkspacePathGuard(), null,
                new SkillVirtualPaths(SkillRuntimeOptions.builder().enabled(false).build()));
    }

    @Test
    public void readAndListGoThroughHomeClientWithCwdBase() throws Exception {
        Path homeData = Files.createTempDirectory("cute-home-read");
        Path demo = homeData.resolve("user-1").resolve("home")
                .resolve("workspace").resolve("projects").resolve("demo");
        Files.createDirectories(demo);
        Files.writeString(demo.resolve("note.txt"), "hello-home\nsecond\n", StandardCharsets.UTF_8);

        WorkspaceRuntimeOptions options = WorkspaceRuntimeOptions.builder()
                .enabled(true).homeRoot(homeData.toString()).build();
        WorkspaceService service = newService(homeData, options);
        WorkspaceReadTool readTool = new WorkspaceReadTool(service, options);
        readTool.setHomeFileClient(new FsHomeClient(homeData));
        WorkspaceListTool listTool = new WorkspaceListTool(service, options);
        listTool.setHomeFileClient(new FsHomeClient(homeData));

        AgentContext context = AgentContext.builder()
                .requestId("req-home").sessionId("session-a").userId("user-1")
                .workspaceRoot(service.resolveHomeRoot("user-1").toString())
                .cwd("workspace/projects/demo")
                .build();

        ToolResultPayload payload = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "note.txt"), context);
        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals("note.txt", data.get("filePath"));
        Assert.assertTrue(String.valueOf(data.get("content")).contains("hello-home"));

        // 第二次读命中 unchanged（已读登记 mtime/size 一致）
        ToolResultPayload again = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "note.txt"), context);
        Map<?, ?> againData = (Map<?, ?>) again.getLlmData();
        Assert.assertEquals("file_unchanged", againData.get("type"));

        ToolResultPayload listPayload = (ToolResultPayload) listTool.execute(
                Map.of(), context);
        Assert.assertFalse(Boolean.TRUE.equals(listPayload.getFailed()));
        Map<?, ?> listData = (Map<?, ?>) listPayload.getLlmData();
        Assert.assertEquals(".", listData.get("path"));
        List<?> entries = (List<?>) listData.get("entries");
        Assert.assertEquals(1, entries.size());
        Assert.assertEquals("note.txt", ((Map<?, ?>) entries.get(0)).get("path"));

        // 缺失文件错误文案与旧路径一致
        ToolResultPayload missing = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "nope.txt"), context);
        Assert.assertTrue(Boolean.TRUE.equals(missing.getFailed()));
    }

    @Test
    public void localWriteAndHomeReadShareCwdSemantics() throws Exception {
        Path homeData = Files.createTempDirectory("cute-home-write-read");
        WorkspaceRuntimeOptions options = WorkspaceRuntimeOptions.builder()
                .enabled(true).homeRoot(homeData.toString()).build();
        WorkspaceService service = newService(homeData, options);
        Path home = service.resolveAndEnsureHomeRoot("user-2");
        AgentContext context = AgentContext.builder()
                .requestId("req-wr").sessionId("session-b").userId("user-2")
                .workspaceRoot(home.toString()).cwd("workspace").build();

        WorkspaceWriteTool writeTool = new WorkspaceWriteTool(service, options);
        ToolResultPayload written = (ToolResultPayload) writeTool.execute(
                Map.of("file_path", "draft.txt", "content", "from-write\n"), context);
        Assert.assertFalse(String.valueOf(written.getLlmData()),
                Boolean.TRUE.equals(written.getFailed()));
        Assert.assertTrue("written=" + written.getLlmData() + " home=" + home,
                Files.exists(home.resolve("workspace").resolve("draft.txt")));

        // 另一会话读同一 Home（同会话 write 后 read 会命中 file_unchanged）
        AgentContext otherSession = AgentContext.builder()
                .requestId("req-rd").sessionId("session-c").userId("user-2")
                .workspaceRoot(home.toString()).cwd("workspace").build();
        WorkspaceReadTool readTool = new WorkspaceReadTool(service, options);
        readTool.setHomeFileClient(new FsHomeClient(homeData));
        ToolResultPayload read = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "draft.txt"), otherSession);
        Assert.assertFalse(Boolean.TRUE.equals(read.getFailed()));
        Assert.assertTrue(String.valueOf(((Map<?, ?>) read.getLlmData()).get("content"))
                .contains("from-write"));
    }

    @Test
    public void withoutUserIdFallsBackToLocalPath() throws Exception {
        Path workspaceRoot = Files.createTempDirectory("cute-home-fallback");
        Files.writeString(workspaceRoot.resolve("local.txt"), "local-only\n", StandardCharsets.UTF_8);
        WorkspaceRuntimeOptions options = WorkspaceRuntimeOptions.builder()
                .enabled(true).rootTemplate(workspaceRoot.toString()).build();
        WorkspaceService service = newService(workspaceRoot, options);
        WorkspaceReadTool readTool = new WorkspaceReadTool(service, options);
        readTool.setHomeFileClient(new FsHomeClient(workspaceRoot));

        ToolResultPayload payload = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "local.txt"), AgentContext.builder()
                        .requestId("req-local").sessionId("sess-local")
                        .workspaceRoot(workspaceRoot.toString()).build());
        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        Assert.assertTrue(String.valueOf(((Map<?, ?>) payload.getLlmData()).get("content"))
                .contains("local-only"));
    }

    @Test
    public void filePanelSeesSameHomeAcrossSessions() throws Exception {
        Path homeData = Files.createTempDirectory("cute-home-panel");
        Path workspace = homeData.resolve("user-3").resolve("home").resolve("workspace");
        Files.createDirectories(workspace);
        Files.writeString(workspace.resolve("shared.txt"), "shared", StandardCharsets.UTF_8);
        WorkspaceRuntimeOptions options = WorkspaceRuntimeOptions.builder()
                .enabled(true).homeRoot(homeData.toString()).build();
        WorkspaceService service = newService(homeData, options);
        org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository ledger =
                org.mockito.Mockito.mock(
                        org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository.class);
        org.mockito.Mockito.when(ledger.querySessionEntity("session-a")).thenReturn(
                org.wwz.ai.domain.agent.ledger.entity.DialogueSession.builder()
                        .sessionId("session-a").userId("user-3").build());
        org.mockito.Mockito.when(ledger.querySessionEntity("session-b")).thenReturn(
                org.wwz.ai.domain.agent.ledger.entity.DialogueSession.builder()
                        .sessionId("session-b").userId("user-3").build());
        service.setExecutionLedgerReadRepository(ledger);
        LocalFsWorkspaceProvider provider =
                new LocalFsWorkspaceProvider(service, new WorkspacePathGuard());
        try {
            var treeA = provider.list(new WorkspaceRef("local", "session-a", "session-a"),
                    "workspace", 100, 2, true);
            var treeB = provider.list(new WorkspaceRef("local", "session-b", "session-b"),
                    "workspace", 100, 2, true);
            Assert.assertTrue(treeA.files().stream()
                    .anyMatch(e -> e.relativePath().endsWith("shared.txt")));
            Assert.assertTrue(treeB.files().stream()
                    .anyMatch(e -> e.relativePath().endsWith("shared.txt")));
        } finally {
            provider.destroy();
        }
    }

    @Test
    public void cwdInheritedByForkAndSubAgent() {
        AgentContext parent = AgentContext.builder()
                .requestId("req-parent").sessionId("session-parent").userId("user-1")
                .workspaceRoot("/tmp/home").cwd("workspace/projects/demo").build();
        Assert.assertEquals("workspace/projects/demo",
                parent.forkForParallelTask("task").getCwd());
        AgentContext child = SubAgentContextFactory.create(
                parent, "prompt", "desc", null, "agent-1", "general");
        Assert.assertEquals("workspace/projects/demo", child.getCwd());
        Assert.assertEquals("workspace", AgentContext.builder().build().getCwd());
    }
}
