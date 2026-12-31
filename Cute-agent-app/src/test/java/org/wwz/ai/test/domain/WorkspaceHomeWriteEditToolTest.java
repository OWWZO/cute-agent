package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.adapter.port.HomeClientException;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerWriteRepository;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceCdTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceEditTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceGlobTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceGrepTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceWriteTool;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 阶段2子段B：write/edit/glob/grep/cd 走 HomeFileClient。
 * Fake 模拟 Python 语义：version CAS、write 冲突 409、edit 冲突重应用。
 */
public class WorkspaceHomeWriteEditToolTest {

    static final class FakeHomeClient implements HomeFileClient {
        private final Path homeData;
        private final Map<String, Long> versions = new ConcurrentHashMap<>();
        private final AtomicLong homeVersion = new AtomicLong();

        FakeHomeClient(Path homeData) {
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
                String logical = logical(ownerId, target);
                return new HomeStat(ownerId, logical, exists,
                        Files.isDirectory(target) ? "dir" : "file",
                        Files.isDirectory(target),
                        exists && !Files.isDirectory(target) ? Files.size(target) : null,
                        exists ? Files.getLastModifiedTime(target).toMillis() : null,
                        null, versions.get(logical), false, homeVersion.get());
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        public HomeMkdir mkdir(String ownerId, String path, String cwd) {
            Path target = resolve(ownerId, path, cwd);
            boolean created = !Files.exists(target);
            try {
                Files.createDirectories(target);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
            return new HomeMkdir(ownerId, logical(ownerId, target), created,
                    homeVersion.get());
        }

        @Override
        public HomeList list(String ownerId, String path, String cwd, String cursor, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public HomeTree tree(String ownerId, String path, String cwd,
                             Integer maxDepth, int maxEntries, Long knownVersion) {
            throw new UnsupportedOperationException();
        }

        @Override
        public HomeRead read(String ownerId, String path, String cwd, ReadOptions options) {
            Path target = resolve(ownerId, path, cwd);
            try {
                byte[] all = Files.readAllBytes(target);
                String logical = logical(ownerId, target);
                return new HomeRead(ownerId, logical, true, false, homeVersion.get(),
                        (long) all.length, Files.getLastModifiedTime(target).toMillis(),
                        null, versions.get(logical),
                        new String(all, StandardCharsets.UTF_8), null, "utf-8",
                        0L, (long) all.length, false, null, null, null, null, null);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        private void checkIfMatch(String logical, Long ifMatch, boolean exists) {
            if (ifMatch == null) {
                return;
            }
            Long current = versions.get(logical);
            boolean conflict = ifMatch == 0 ? exists
                    : !exists || !ifMatch.equals(current);
            if (conflict) {
                throw new HomeClientException(409, "HOME_VERSION_CONFLICT",
                        "File version conflict: " + logical,
                        Map.of("path", logical, "currentVersion",
                                current == null ? -1 : current));
            }
        }

        private long bump(String logical) {
            long version = homeVersion.incrementAndGet();
            versions.put(logical, version);
            return version;
        }

        @Override
        public HomeWrite write(String ownerId, String path, String cwd, WriteOptions options) {
            Path target = resolve(ownerId, path, cwd);
            String logical = logical(ownerId, target);
            boolean exists = Files.exists(target);
            checkIfMatch(logical, options.ifMatch(), exists);
            try {
                String original = exists ? Files.readString(target, StandardCharsets.UTF_8) : null;
                Files.createDirectories(target.getParent());
                Files.writeString(target, options.content(), StandardCharsets.UTF_8);
                long version = bump(logical);
                return new HomeWrite(original == null || original.isEmpty() ? "create" : "update",
                        logical, options.content(), original, List.of(), false,
                        version, null, homeVersion.get(),
                        (long) options.content().getBytes(StandardCharsets.UTF_8).length,
                        Files.getLastModifiedTime(target).toMillis(),
                        "utf-8", "lf", false, false);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        public HomeEdit edit(String ownerId, String path, String cwd, EditOptions options) {
            Path target = resolve(ownerId, path, cwd);
            String logical = logical(ownerId, target);
            boolean exists = Files.exists(target);
            boolean casRetried = false;
            if (options.ifMatch() != null && options.ifMatch() != 0
                    && !options.ifMatch().equals(versions.get(logical))) {
                casRetried = true;
            }
            if (!exists && !options.oldString().isEmpty()) {
                throw new HomeClientException(400, "FILE_NOT_EXIST",
                        "File does not exist: " + logical);
            }
            try {
                String original = exists ? Files.readString(target, StandardCharsets.UTF_8) : "";
                if (!options.oldString().isEmpty() && !original.contains(options.oldString())) {
                    throw new HomeClientException(400, "OLD_STRING_NOT_FOUND",
                            "String to replace not found in file.\nString: " + options.oldString(),
                            Map.of("casRetried", casRetried));
                }
                String updated = options.oldString().isEmpty() ? options.newString()
                        : options.replaceAll()
                        ? original.replace(options.oldString(), options.newString())
                        : original.replaceFirst(
                                java.util.regex.Pattern.quote(options.oldString()),
                                java.util.regex.Matcher.quoteReplacement(options.newString()));
                Files.createDirectories(target.getParent());
                Files.writeString(target, updated, StandardCharsets.UTF_8);
                long version = bump(logical);
                return new HomeEdit(logical, options.oldString(), options.newString(), original,
                        List.of(), false, options.replaceAll(), "exact", 1,
                        version, null, homeVersion.get(),
                        (long) updated.getBytes(StandardCharsets.UTF_8).length,
                        Files.getLastModifiedTime(target).toMillis(),
                        "utf-8", "lf", false, casRetried ? 2 : 1, casRetried, false);
            } catch (HomeClientException e) {
                throw e;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        public HomeGlob glob(String ownerId, String pattern, String path, String cwd,
                             int maxResults) {
            Path dir = resolve(ownerId, path, cwd);
            if (!Files.isDirectory(dir)) {
                throw new HomeClientException(400, "glob_invalid_path",
                        "Glob search path must be a directory: " + logical(ownerId, dir));
            }
            List<String> filenames = new ArrayList<>();
            String suffix = pattern.startsWith("*.") ? pattern.substring(1) : null;
            try (var walk = Files.walk(dir)) {
                walk.filter(Files::isRegularFile).sorted().forEach(file -> {
                    if (suffix == null || file.getFileName().toString().endsWith(suffix)) {
                        filenames.add(logical(ownerId, file));
                    }
                });
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
            return new HomeGlob(1, filenames.size(), filenames, false, pattern,
                    logical(ownerId, dir), homeVersion.get());
        }

        @Override
        public HomeGrep grep(String ownerId, String pattern, String path, String cwd,
                             GrepOptions options) {
            Path dir = resolve(ownerId, path, cwd);
            List<GrepEntry> entries = new ArrayList<>();
            List<String> filenames = new ArrayList<>();
            try (var walk = Files.walk(dir)) {
                for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
                    List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                    boolean matchedFile = false;
                    for (int i = 0; i < lines.size(); i++) {
                        if (lines.get(i).contains(pattern)) {
                            entries.add(new GrepEntry(logical(ownerId, file), i + 1,
                                    lines.get(i), null, null));
                            matchedFile = true;
                        }
                    }
                    if (matchedFile) {
                        filenames.add(logical(ownerId, file));
                    }
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
            boolean content = "content".equals(options.outputMode());
            return new HomeGrep(options.outputMode(), 1, filenames.size(),
                    content ? List.of() : filenames, entries, null,
                    content ? entries.size() : null, entries.size(), false,
                    null, null, "fallback", homeVersion.get());
        }
    }

    private record Fixture(Path homeData, WorkspaceService service,
                           WorkspaceRuntimeOptions options, FakeHomeClient client) {
        AgentContext context(String sessionId, String cwd) throws Exception {
            return AgentContext.builder()
                    .requestId("req-" + sessionId).sessionId(sessionId).userId("user-1")
                    .workspaceRoot(service.resolveAndEnsureHomeRoot("user-1").toString())
                    .cwd(cwd).build();
        }

        Path homeFile(String logical) {
            return homeData.resolve("user-1").resolve("home").resolve(logical);
        }
    }

    private Fixture fixture() throws Exception {
        Path homeData = Files.createTempDirectory("cute-home-write-edit");
        WorkspaceRuntimeOptions options = WorkspaceRuntimeOptions.builder()
                .enabled(true).homeRoot(homeData.toString()).build();
        WorkspaceService service = new WorkspaceService(options, new WorkspacePathGuard(), null,
                new SkillVirtualPaths(SkillRuntimeOptions.builder().enabled(false).build()));
        FakeHomeClient client = new FakeHomeClient(homeData);
        service.setHomeFileClient(client);
        return new Fixture(homeData, service, options, client);
    }

    private static Map<?, ?> data(Object payload) {
        ToolResultPayload result = (ToolResultPayload) payload;
        Assert.assertFalse(String.valueOf(result.getLlmData()),
                Boolean.TRUE.equals(result.getFailed()));
        return (Map<?, ?>) result.getLlmData();
    }

    private static Map<?, ?> failure(Object payload) {
        ToolResultPayload result = (ToolResultPayload) payload;
        Assert.assertTrue(String.valueOf(result.getLlmData()),
                Boolean.TRUE.equals(result.getFailed()));
        return (Map<?, ?>) result.getLlmData();
    }

    @Test
    public void writeEditGlobGrepGoThroughHomeClient() throws Exception {
        Fixture f = fixture();
        AgentContext context = f.context("session-a", "workspace");
        WorkspaceWriteTool write = new WorkspaceWriteTool(f.service(), f.options());
        write.setHomeFileClient(f.client());
        Map<?, ?> written = data(write.execute(
                Map.of("file_path", "note.txt", "content", "alpha\n beta\n"), context));
        Assert.assertEquals("create", written.get("type"));
        // agent 路径是 Home 相对身份（workspace/...），不再 cwd 相对
        Assert.assertEquals("workspace/note.txt", written.get("filePath"));
        Assert.assertTrue(Files.exists(f.homeFile("workspace/note.txt")));

        WorkspaceEditTool edit = new WorkspaceEditTool(f.service(), f.options());
        edit.setHomeFileClient(f.client());
        Map<?, ?> edited = data(edit.execute(Map.of(
                "file_path", "note.txt", "old_string", "alpha", "new_string", "ALPHA"), context));
        Assert.assertEquals("exact", edited.get("matchStrategy"));
        Assert.assertEquals("ALPHA\n beta\n",
                Files.readString(f.homeFile("workspace/note.txt"), StandardCharsets.UTF_8));

        WorkspaceGlobTool glob = new WorkspaceGlobTool(f.service(), f.options());
        glob.setHomeFileClient(f.client());
        Map<?, ?> globbed = data(glob.execute(Map.of("pattern", "*.txt"), context));
        Assert.assertEquals(List.of("workspace/note.txt"), globbed.get("filenames"));

        WorkspaceGrepTool grep = new WorkspaceGrepTool(f.service(), f.options());
        grep.setHomeFileClient(f.client());
        // pattern 带前导空格按字面搜（不 trim）：只命中 " beta" 行
        Map<?, ?> grepped = data(grep.execute(Map.of(
                "pattern", " beta", "output_mode", "content"), context));
        Assert.assertEquals("workspace/note.txt:2: beta", grepped.get("content"));
    }

    @Test
    public void writeWithoutReadAndStaleWriteAreRejected() throws Exception {
        Fixture f = fixture();
        AgentContext a = f.context("session-a", "workspace");
        AgentContext b = f.context("session-b", "workspace");
        WorkspaceWriteTool write = new WorkspaceWriteTool(f.service(), f.options());
        write.setHomeFileClient(f.client());
        data(write.execute(Map.of("file_path", "shared.txt", "content", "v1\n"), a));

        // B 没读过就覆盖：拒绝
        Map<?, ?> notRead = failure(write.execute(
                Map.of("file_path", "shared.txt", "content", "v2\n"), b));
        Assert.assertEquals("write_file_not_read",
                notRead.get("errorCode"));

        // B 读后 A 先改，B 再全量覆盖：冲突报错、不互覆盖
        WorkspaceReadTool read = new WorkspaceReadTool(f.service(), f.options());
        read.setHomeFileClient(f.client());
        data(read.execute(Map.of("file_path", "shared.txt"), b));
        data(write.execute(Map.of("file_path", "shared.txt", "content", "v2-by-a\n"), a));
        Map<?, ?> stale = failure(write.execute(
                Map.of("file_path", "shared.txt", "content", "v3-by-b\n"), b));
        Assert.assertEquals("write_file_stale",
                stale.get("errorCode"));
        Assert.assertEquals("v2-by-a\n",
                Files.readString(f.homeFile("workspace/shared.txt"), StandardCharsets.UTF_8));
    }

    @Test
    public void editCasReappliesOnLatestContent() throws Exception {
        Fixture f = fixture();
        AgentContext a = f.context("session-a", "workspace");
        AgentContext b = f.context("session-b", "workspace");
        WorkspaceWriteTool write = new WorkspaceWriteTool(f.service(), f.options());
        write.setHomeFileClient(f.client());
        data(write.execute(Map.of("file_path", "doc.txt", "content", "one\ntwo\n"), a));

        WorkspaceReadTool read = new WorkspaceReadTool(f.service(), f.options());
        read.setHomeFileClient(f.client());
        data(read.execute(Map.of("file_path", "doc.txt"), b));

        WorkspaceEditTool edit = new WorkspaceEditTool(f.service(), f.options());
        edit.setHomeFileClient(f.client());
        data(edit.execute(Map.of("file_path", "doc.txt",
                "old_string", "one", "new_string", "ONE"), a));
        // B 基于旧 version 编辑另一处：CAS 重应用，两处改动都在
        Map<?, ?> edited = data(edit.execute(Map.of("file_path", "doc.txt",
                "old_string", "two", "new_string", "TWO"), b));
        Assert.assertEquals(Boolean.TRUE, edited.get("casRetried"));
        Assert.assertEquals("ONE\nTWO\n",
                Files.readString(f.homeFile("workspace/doc.txt"), StandardCharsets.UTF_8));
    }

    @Test
    public void cdEntersProjectPersistsAndRejectsEscape() throws Exception {
        Fixture f = fixture();
        Files.createDirectories(f.homeFile("workspace/projects/demo"));
        Map<String, String> persisted = new ConcurrentHashMap<>();
        IExecutionLedgerWriteRepository writeRepo =
                org.mockito.Mockito.mock(IExecutionLedgerWriteRepository.class);
        org.mockito.Mockito.when(writeRepo.updateSessionCwdRel(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString())).thenAnswer(invocation -> {
            persisted.put(invocation.getArgument(0), invocation.getArgument(1));
            return 1;
        });
        f.service().setExecutionLedgerWriteRepository(writeRepo);
        AgentContext context = f.context("session-a", "workspace");
        WorkspaceCdTool cd = new WorkspaceCdTool(f.service(), f.options());
        cd.setHomeFileClient(f.client());

        Map<?, ?> entered = data(cd.execute(Map.of("path", "projects/demo"), context));
        Assert.assertEquals("workspace/projects/demo", entered.get("cwd"));
        Assert.assertEquals(Boolean.TRUE, entered.get("persisted"));
        Assert.assertEquals("workspace/projects/demo", persisted.get("session-a"));
        Assert.assertEquals("workspace/projects/demo", context.getCwd());

        // cd 后相对写落进项目目录
        WorkspaceWriteTool write = new WorkspaceWriteTool(f.service(), f.options());
        write.setHomeFileClient(f.client());
        data(write.execute(Map.of("file_path", "main.txt", "content", "hi\n"), context));
        Assert.assertTrue(Files.exists(f.homeFile("workspace/projects/demo/main.txt")));

        Map<?, ?> up = data(cd.execute(Map.of("path", "../.."), context));
        Assert.assertEquals("workspace", up.get("cwd"));
        Map<?, ?> escape = failure(cd.execute(Map.of("path", "../../.."), context));
        Assert.assertEquals("cd_invalid_path",
                escape.get("errorCode"));
        Assert.assertEquals("workspace", context.getCwd());
    }
}
