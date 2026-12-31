package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.tool.ToolObservationBudget;
import org.wwz.ai.domain.agent.runtime.tool.ToolObservationSerializer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * 预算层契约：超限落盘并给可续读信封；落盘失败退回截断，绝不丢内容。
 */
public class ToolObservationBudgetTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void oversizedOutputIsPersistedAsEnvelope() throws Exception {
        Path root = folder.newFolder("ws").toPath();
        AgentContext context = homeContext(root);
        String body = "x".repeat(40_000);

        String result = apply(context, "workspace_grep", body);

        Assert.assertTrue(result.contains("<persisted-output>"));
        Assert.assertTrue(result.contains("</persisted-output>"));
        Assert.assertTrue(result.contains(".cute/observations/"));
        Assert.assertTrue(result.contains("workspace_grep-"));
        Assert.assertTrue(result.contains("workspace_read({ file_path:"));
        Assert.assertTrue(result.contains("exec_command/E2B cannot see .cute/"));
        Assert.assertTrue("信封长度应远小于原文", result.length() < 3_000);

        try (Stream<Path> files = Files.list(root.resolve(".cute/observations"))) {
            Path saved = files.findFirst().orElseThrow();
            Assert.assertEquals(body, Files.readString(saved, StandardCharsets.UTF_8));
        }
    }

    @Test
    public void withinBudgetPassesThrough() throws Exception {
        Path root = folder.newFolder("ws").toPath();
        AgentContext context = homeContext(root);
        String body = "y".repeat(100);

        Assert.assertEquals(body, apply(context, "workspace_grep", body));
    }

    @Test
    public void chineseTextIsMeasuredInUtf8BytesNotChars() throws Exception {
        Path root = folder.newFolder("ws-cjk").toPath();
        AgentContext context = homeContext(root);
        // 30,000 个汉字 = 90,000 字节，名义上限 30,000 字节必须落盘。
        String body = "中".repeat(30_000);

        String result = apply(context, "workspace_grep", body);

        Assert.assertTrue("中文按字符计量会漏判", result.contains("<persisted-output>"));
        try (Stream<Path> files = Files.list(root.resolve(".cute/observations"))) {
            Path saved = files.findFirst().orElseThrow();
            Assert.assertEquals(90_000, Files.size(saved));
        }
    }

    @Test
    public void envelopeReportsActualByteSize() throws Exception {
        Path root = folder.newFolder("ws-cjk-kb").toPath();
        AgentContext context = homeContext(root);
        String body = "中".repeat(20_000);

        String result = apply(context, "workspace_grep", body);

        Assert.assertTrue("信封 KB 必须来自字节数，而不是字符数", result.contains("(58 KB)"));
    }

    @Test
    public void truncationNeverSplitsMultiByteCharacter() {
        String text = "中".repeat(20_000);

        String truncated = ToolObservationBudget.truncateToUtf8Bytes(text, 1_000);

        Assert.assertTrue(ToolObservationBudget.utf8Length(truncated) <= 1_000);
        Assert.assertFalse("不得出现替换字符", truncated.contains("\uFFFD"));
    }

    @Test
    public void mediaTotalBudgetOmitsOverflowBlocks() {
        AgentContext context = AgentContext.builder().build();
        // 每块 8MB（单块合规），8 块合计 64MB，超过默认 40MB 总预算。
        java.util.List<org.wwz.ai.domain.agent.runtime.llm.content.ModelContentBlock> blocks =
                new java.util.ArrayList<>();
        blocks.add(new org.wwz.ai.domain.agent.runtime.llm.content.TextBlock("caption"));
        for (int i = 0; i < 8; i++) {
            blocks.add(new org.wwz.ai.domain.agent.runtime.llm.content.ImageBlock(
                    "image/png", dataUrlOfBytes(8 * 1024 * 1024), null));
        }

        String text = ToolObservationBudget.apply(
                context, "some_tool",
                org.wwz.ai.domain.agent.runtime.llm.content.ModelContent.of(blocks)).text();

        Assert.assertTrue(text.contains("caption"));
        Assert.assertTrue("超出总量的块必须留下占位说明", text.contains("total media budget"));
    }

    @Test
    public void fiveMegabyteReadImageIsNotReplacedByPlaceholder() {
        AgentContext context = AgentContext.builder().build();
        String dataUrl = "data:image/png;base64," + "A".repeat(5 * 1024 * 1024);
        org.wwz.ai.domain.agent.runtime.llm.content.ModelContent content =
                org.wwz.ai.domain.agent.runtime.llm.content.ModelContent.of(
                        java.util.List.of(new org.wwz.ai.domain.agent.runtime.llm.content.ImageBlock(
                                "image/png", dataUrl, null)));

        org.wwz.ai.domain.agent.runtime.llm.content.ModelContent bounded = ToolObservationBudget.apply(
                context, "workspace_read", content);

        Assert.assertEquals(1, bounded.blocks().size());
        Assert.assertTrue(bounded.blocks().get(0)
                instanceof org.wwz.ai.domain.agent.runtime.llm.content.ImageBlock);
    }

    private static String dataUrlOfBytes(int bytes) {
        int base64Chars = ((bytes + 2) / 3) * 4;
        return "data:image/png;base64," + "A".repeat(base64Chars);
    }

    @Test
    public void unregisteredToolUsesDefaultCap() throws Exception {
        Path root = folder.newFolder("ws").toPath();
        AgentContext context = homeContext(root);
        String body = "z".repeat(ToolObservationBudget.DEFAULT_CAP + 5_000);

        String result = apply(context, "some_other_tool", body);

        // 未登记投影器的工具也必须落盘：它们只有全局 maxObserve 兜底，单次几十 KB 会反复重放进上下文。
        Assert.assertTrue(result.contains("<persisted-output>"));
        Assert.assertTrue(result.contains("some_other_tool-"));
    }

    @Test
    public void missingWorkspaceFallsBackToTruncation() {
        AgentContext context = AgentContext.builder().build();
        String body = "q".repeat(40_000);

        String result = apply(context, "workspace_grep", body);

        Assert.assertTrue(result.endsWith(ToolObservationSerializer.TRUNCATION_NOTICE));
        Assert.assertEquals(ToolObservationBudget.GREP_GLOB_LIST_CAP, result.length());
    }

    @Test
    public void concurrentPersistDoesNotOverwrite() throws Exception {
        Path root = folder.newFolder("ws").toPath();
        AgentContext context = homeContext(root);
        String first = "a".repeat(40_000);
        String second = "b".repeat(40_000);

        String firstResult = apply(context, "workspace_grep", first);
        String secondResult = apply(context, "workspace_grep", second);

        Assert.assertNotEquals(firstResult, secondResult);
        Path dir = root.resolve(".cute/observations");
        try (Stream<Path> files = Files.list(dir)) {
            Assert.assertEquals(2, files.count());
        }
        // 信封里给的是工作区相对路径（模型正是拿它去 workspace_read），所以从 root 解析。
        Assert.assertTrue(Files.readString(root.resolve(pathOf(firstResult)), StandardCharsets.UTF_8)
                .startsWith("aaa"));
        Assert.assertTrue(Files.readString(root.resolve(pathOf(secondResult)), StandardCharsets.UTF_8)
                .startsWith("bbb"));
    }

    private static Path pathOf(String envelope) {
        int start = envelope.indexOf("saved to: ") + "saved to: ".length();
        return Path.of(envelope.substring(start, envelope.indexOf('\n', start)));
    }

    @Test
    public void readHasLargerBudgetThanGrep() throws Exception {
        Path root = folder.newFolder("ws").toPath();
        AgentContext context = homeContext(root);
        String body = "r".repeat(25_000);

        Assert.assertEquals(body, apply(context, "workspace_read", body));
    }

    @Test
    public void truncationNoticeTellsModelHowToContinue() {
        Assert.assertTrue(ToolObservationSerializer.TRUNCATION_NOTICE.contains(
                "workspace_read(file_path, offset, limit)"));
    }

    @Test
    public void maliciousToolNameCannotEscapeObservationDir() throws Exception {
        Path root = folder.newFolder("ws-escape").toPath();
        AgentContext context = homeContext(root);
        String body = "e".repeat(40_000);

        String result = apply(context, "../../escape", body);

        Assert.assertTrue(result.contains("<persisted-output>"));
        Assert.assertFalse("信封不得包含穿越路径", result.contains("../../"));
        Path dir = root.resolve(".cute/observations");
        try (Stream<Path> files = Files.list(dir)) {
            Path saved = files.findFirst().orElseThrow();
            Assert.assertEquals(dir.normalize(), saved.getParent().normalize());
            Assert.assertTrue("文件名应来自清洗后的工具名", saved.getFileName().toString().startsWith("escape-"));
        }
        // 工作区之外不应出现以工具名命名的文件。
        Assert.assertFalse(Files.exists(root.getParent().resolve("escape.txt")));
        Assert.assertFalse(Files.exists(root.getParent().getParent().resolve("escape.txt")));
    }

    /** Home 模式上下文：观察经 Home API 落 root/.cute/observations。 */
    private static AgentContext homeContext(Path root) {
        return AgentContext.builder()
                .userId("1").workspaceRoot("home:1")
                .runtimeDependencies(
                        org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies.builder()
                                .homeFileClient(new FakeHome(root))
                                .build())
                .build();
    }

    /** 测试用 Home 替身：registerArtifact/list/delete 落临时目录，语义对齐 Python。 */
    private static final class FakeHome
            implements org.wwz.ai.domain.agent.adapter.port.HomeFileClient {
        private final Path root;

        FakeHome(Path root) {
            this.root = root;
        }

        @Override
        public HomeArtifact registerArtifact(String ownerId, String homePath,
                                             byte[] content, String captureId,
                                             String sessionId, String hash) {
            try {
                Path target = root.resolve(homePath);
                Files.createDirectories(target.getParent());
                Files.write(target, content);
                return new HomeArtifact(homePath, target.getFileName().toString(),
                        (long) content.length, hash, 1L, 1L, "text/plain", false);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        public HomeList list(String ownerId, String path, String cwd,
                             String cursor, int limit) {
            try {
                Path dir = root.resolve(path);
                java.util.List<Entry> entries = new java.util.ArrayList<>();
                if (Files.isDirectory(dir)) {
                    try (Stream<Path> files = Files.list(dir)) {
                        for (Path file : files.toList()) {
                            entries.add(new Entry(file.getFileName().toString(),
                                    path + "/" + file.getFileName(), "file",
                                    Files.isDirectory(file), Files.size(file),
                                    Files.getLastModifiedTime(file).toMillis(),
                                    null, null, null, false, 1));
                        }
                    }
                }
                return new HomeList(ownerId, path, false, entries, null, 1L);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        public java.util.Map<String, Object> delete(String ownerId, String homePath,
                                                    String sessionId) {
            try {
                Files.deleteIfExists(root.resolve(homePath));
                return java.util.Map.of("homePath", homePath);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        public HomeStat stat(String ownerId, String path, String cwd) {
            throw new UnsupportedOperationException();
        }

        @Override
        public HomeTree tree(String ownerId, String path, String cwd,
                             Integer maxDepth, int maxEntries, Long knownVersion) {
            throw new UnsupportedOperationException();
        }

        @Override
        public HomeRead read(String ownerId, String path, String cwd,
                             ReadOptions options) {
            throw new UnsupportedOperationException();
        }

        @Override
        public HomeWrite write(String ownerId, String path, String cwd,
                               WriteOptions options) {
            throw new UnsupportedOperationException();
        }

        @Override
        public HomeEdit edit(String ownerId, String path, String cwd,
                             EditOptions options) {
            throw new UnsupportedOperationException();
        }

        @Override
        public HomeGlob glob(String ownerId, String pattern, String path,
                             String cwd, int maxResults) {
            throw new UnsupportedOperationException();
        }

        @Override
        public HomeGrep grep(String ownerId, String pattern, String path,
                             String cwd, GrepOptions options) {
            throw new UnsupportedOperationException();
        }
    }

    private static String apply(AgentContext context, String toolName, String text) {
        return ToolObservationBudget.apply(context, toolName, ModelContent.text(text)).text();
    }
}
