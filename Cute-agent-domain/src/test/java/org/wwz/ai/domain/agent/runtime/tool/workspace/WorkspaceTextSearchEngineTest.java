package org.wwz.ai.domain.agent.runtime.tool.workspace;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Grep 主引擎（打包 ripgrep）与完整 Java fallback 的结果一致性测试。
 */
public class WorkspaceTextSearchEngineTest {

    private Path root;

    @Before
    public void setUp() throws Exception {
        root = Files.createTempDirectory("cute-grep-engine");
        Files.createDirectories(root.resolve("src"));
        Files.createDirectories(root.resolve(".git"));
        Files.writeString(root.resolve("src/A.java"),
                "alpha beta\nbeta beta\nlast line\n", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("src/a.ts"),
                "alpha\nbeta\n", StandardCharsets.UTF_8);
        Files.writeString(root.resolve(".git/secret.java"),
                "beta\n", StandardCharsets.UTF_8);
        Files.write(root.resolve("binary.dat"), new byte[]{'b', 'e', 't', 'a', 0, 'x'});
        Files.writeString(root.resolve("long.txt"), "x".repeat(600_000) + "beta\n",
                StandardCharsets.UTF_8);
        setMtime(root.resolve("src/A.java"), 2_000L);
        setMtime(root.resolve("src/a.ts"), 1_000L);
    }

    @Test
    public void contentModeMatchesBetweenRipgrepAndJavaFallback() {
        WorkspaceTextSearchEngine.Request request = new WorkspaceTextSearchEngine.Request(
                root.resolve("src"), "beta", null, "content",
                0, 0, null, true, false, false, null, 0, null, false);

        WorkspaceTextSearchEngine.Result primary = WorkspaceTextSearchEngine.search(request, false);
        WorkspaceTextSearchEngine.Result fallback = WorkspaceTextSearchEngine.search(request, true);

        Assert.assertEquals("content", primary.mode());
        Assert.assertEquals(primary.numMatches(), fallback.numMatches());
        Assert.assertEquals(2, primary.files().size());
        Assert.assertEquals(3, primary.entries().size());
        Assert.assertEquals(fallback.files().stream().map(Path::getFileName).toList(),
                primary.files().stream().map(Path::getFileName).toList());
        Assert.assertEquals(fallback.entries().stream()
                        .map(entry -> entry.path().getFileName() + ":" + entry.lineNumber() + ":" + entry.text())
                        .sorted()
                        .toList(),
                primary.entries().stream()
                        .map(entry -> entry.path().getFileName() + ":" + entry.lineNumber() + ":" + entry.text())
                        .sorted()
                        .toList());
    }

    @Test
    public void supportsOnlyMatchingCountPaginationAndMultiline() {
        WorkspaceTextSearchEngine.Request onlyMatching = request(root.resolve("src"), "beta", "content",
                false, true, false, 0, null, false);
        WorkspaceTextSearchEngine.Result fallback = WorkspaceTextSearchEngine.search(onlyMatching, true);
        WorkspaceTextSearchEngine.Result primary = WorkspaceTextSearchEngine.search(onlyMatching, false);
        Assert.assertEquals(fallback.entries().size(), primary.entries().size());
        Assert.assertEquals(4, primary.entries().size());
        Assert.assertEquals(fallback.numMatches(), primary.numMatches());
        Assert.assertEquals(fallback.truncated(), primary.truncated());
        Assert.assertEquals(fallback.appliedLimit(), primary.appliedLimit());
        Assert.assertEquals(fallback.appliedOffset(), primary.appliedOffset());

        WorkspaceTextSearchEngine.Request count = request(root, "beta", "count",
                true, false, false, 0, null, false);
        WorkspaceTextSearchEngine.Result countPrimary = WorkspaceTextSearchEngine.search(count, false);
        WorkspaceTextSearchEngine.Result countFallback = WorkspaceTextSearchEngine.search(count, true);
        Assert.assertEquals(3, countPrimary.files().size());
        Assert.assertEquals(countFallback.numMatches(), countPrimary.numMatches());
        Assert.assertEquals(countFallback.entries().size(), countPrimary.entries().size());

        WorkspaceTextSearchEngine.Request paged = request(root, "beta", "files_with_matches",
                true, false, false, 1, 1, false);
        WorkspaceTextSearchEngine.Result pagedPrimary = WorkspaceTextSearchEngine.search(paged, false);
        WorkspaceTextSearchEngine.Result pagedFallback = WorkspaceTextSearchEngine.search(paged, true);
        Assert.assertEquals(1, pagedPrimary.files().size());
        Assert.assertEquals(pagedFallback.files().size(), pagedPrimary.files().size());
        Assert.assertTrue(pagedPrimary.truncated());
        Assert.assertEquals(Integer.valueOf(1), pagedPrimary.appliedLimit());
        Assert.assertEquals(Integer.valueOf(1), pagedPrimary.appliedOffset());

        WorkspaceTextSearchEngine.Request multiline = new WorkspaceTextSearchEngine.Request(
                root.resolve("src/A.java"), "alpha\\s+beta", null, "content",
                0, 0, null, true, false, false, null, 0, null, true);
        WorkspaceTextSearchEngine.Result multiPrimary = WorkspaceTextSearchEngine.search(multiline, false);
        WorkspaceTextSearchEngine.Result multiFallback = WorkspaceTextSearchEngine.search(multiline, true);
        Assert.assertEquals(multiFallback.numMatches(), multiPrimary.numMatches());
        Assert.assertEquals(1, multiPrimary.numMatches());
    }

    @Test
    public void globTypeCaseAndInvalidPatternAreConsistent() {
        WorkspaceTextSearchEngine.Request typed = request(root, "alpha", "files_with_matches",
                true, false, false, 0, null, false);
        WorkspaceTextSearchEngine.Request javaOnly = new WorkspaceTextSearchEngine.Request(
                typed.path(), typed.pattern(), "**/*.java", "files_with_matches",
                0, 0, null, true, false, false, "java", 0, null, false);
        WorkspaceTextSearchEngine.Result typedPrimary = WorkspaceTextSearchEngine.search(javaOnly, false);
        WorkspaceTextSearchEngine.Result typedFallback = WorkspaceTextSearchEngine.search(javaOnly, true);
        Assert.assertEquals(typedFallback.files().size(), typedPrimary.files().size());
        Assert.assertEquals(1, typedPrimary.files().size());
        Assert.assertEquals("A.java", typedPrimary.files().get(0).getFileName().toString());

        WorkspaceTextSearchEngine.Request insensitive = new WorkspaceTextSearchEngine.Request(
                root, "ALPHA", null, "files_with_matches",
                0, 0, null, true, false, true, null, 0, null, false);
        Assert.assertEquals(2, WorkspaceTextSearchEngine.search(insensitive, false).files().size());
        Assert.assertEquals(2, WorkspaceTextSearchEngine.search(insensitive, true).files().size());

        for (boolean fallback : new boolean[]{false, true}) {
            try {
                WorkspaceTextSearchEngine.search(new WorkspaceTextSearchEngine.Request(
                        root, "[", null, "files_with_matches",
                        0, 0, null, true, false, false, null, 0, null, false), fallback);
                Assert.fail("invalid regex must fail");
            } catch (WorkspaceTextSearchEngine.SearchException e) {
                Assert.assertEquals("grep_invalid_pattern", e.code());
            }
        }
    }

    @Test
    public void skipsBinaryAndVcsAndHandlesLongLines() {
        WorkspaceTextSearchEngine.Request request = request(root, "beta", "files_with_matches",
                true, false, false, 0, null, false);
        WorkspaceTextSearchEngine.Result primary = WorkspaceTextSearchEngine.search(request, false);
        WorkspaceTextSearchEngine.Result fallback = WorkspaceTextSearchEngine.search(request, true);
        Set<String> names = new HashSet<>();
        primary.files().forEach(path -> names.add(path.getFileName().toString()));
        Assert.assertFalse(names.contains("binary.dat"));
        Assert.assertFalse(names.contains("secret.java"));
        Assert.assertTrue(names.contains("long.txt"));
        Assert.assertEquals(names, new HashSet<>(fallback.files().stream()
                .map(path -> path.getFileName().toString()).toList()));
    }

    @Test
    public void coversEveryBundledTypeMapping() {
        Path types = root.resolve("types");
        Set<String> extensions = new HashSet<>();
        for (List<String> values : WorkspaceTextSearchEngine.TYPE_EXTENSION_MAP.values()) {
            extensions.addAll(values);
        }
        try {
            Files.createDirectories(types);
            for (String extension : extensions) {
                Files.writeString(types.resolve("sample" + extension), "needle\n", StandardCharsets.UTF_8);
            }
            Files.writeString(types.resolve("sample.unknown"), "needle\n", StandardCharsets.UTF_8);
            for (String type : WorkspaceTextSearchEngine.TYPE_EXTENSION_MAP.keySet()) {
                WorkspaceTextSearchEngine.Request request = new WorkspaceTextSearchEngine.Request(
                        types, "needle", null, "files_with_matches",
                        0, 0, null, true, false, false, type, 0, null, false);
                WorkspaceTextSearchEngine.Result result = WorkspaceTextSearchEngine.search(request, true);
                Assert.assertFalse("type=" + type, result.files().isEmpty());
            }
            WorkspaceTextSearchEngine.Result unknown = WorkspaceTextSearchEngine.search(
                    new WorkspaceTextSearchEngine.Request(
                            types, "needle", null, "files_with_matches",
                            0, 0, null, true, false, false, "unknown", 0, null, false),
                    true);
            Assert.assertEquals(1, unknown.files().size());
            Assert.assertEquals("sample.unknown", unknown.files().get(0).getFileName().toString());
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @Test
    public void contextTakesPriorityAndGlobSemanticsMatchZcode() throws Exception {
        Path filterDir = root.resolve("filter");
        Files.createDirectories(filterDir);
        Files.writeString(filterDir.resolve("a.java"), "needle\n", StandardCharsets.UTF_8);
        Files.writeString(filterDir.resolve("b.ts"), "needle\n", StandardCharsets.UTF_8);
        Files.writeString(filterDir.resolve("c.md"), "needle\n", StandardCharsets.UTF_8);

        WorkspaceTextSearchEngine.Request commaGlob = new WorkspaceTextSearchEngine.Request(
                filterDir, "needle", "*.java,*.ts", "files_with_matches",
                0, 0, null, true, false, false, null, 0, null, false);
        Assert.assertEquals(
                List.of("a.java", "b.ts"),
                WorkspaceTextSearchEngine.search(commaGlob, false).files().stream()
                        .map(path -> path.getFileName().toString())
                        .sorted()
                        .toList());
        Assert.assertTrue("Java fallback treats the whole glob string as one pattern",
                WorkspaceTextSearchEngine.search(commaGlob, true).files().isEmpty());

        WorkspaceTextSearchEngine.Request braceGlob = new WorkspaceTextSearchEngine.Request(
                filterDir, "needle", "*.{java,ts}", "files_with_matches",
                0, 0, null, true, false, false, null, 0, null, false);
        for (boolean fallback : new boolean[]{false, true}) {
            Assert.assertEquals(
                    List.of("a.java", "b.ts"),
                    WorkspaceTextSearchEngine.search(braceGlob, fallback).files().stream()
                            .map(path -> path.getFileName().toString())
                            .sorted()
                            .toList());
        }

        Path contextFile = root.resolve("context.txt");
        Files.writeString(contextFile,
                "line1\nhit line\nline3\nline4\nline5\n", StandardCharsets.UTF_8);
        WorkspaceTextSearchEngine.Request overridden = new WorkspaceTextSearchEngine.Request(
                contextFile, "hit", null, "content",
                0, 0, 2, true, false, false, null, 0, null, false);
        WorkspaceTextSearchEngine.Result overriddenPrimary =
                WorkspaceTextSearchEngine.search(overridden, false);
        WorkspaceTextSearchEngine.Result overriddenFallback =
                WorkspaceTextSearchEngine.search(overridden, true);
        Assert.assertEquals(4, overriddenPrimary.entries().size());
        Assert.assertEquals(4, overriddenFallback.entries().size());
        Assert.assertEquals(overriddenFallback.entries().get(0).lineNumber(),
                overriddenPrimary.entries().get(0).lineNumber());

        WorkspaceTextSearchEngine.Request afterOverride = new WorkspaceTextSearchEngine.Request(
                contextFile, "hit", null, "content",
                0, 2, 1, true, false, false, null, 0, null, false);
        WorkspaceTextSearchEngine.Result afterPrimary =
                WorkspaceTextSearchEngine.search(afterOverride, false);
        WorkspaceTextSearchEngine.Result afterFallback =
                WorkspaceTextSearchEngine.search(afterOverride, true);
        Assert.assertEquals(3, afterPrimary.entries().size());
        Assert.assertEquals(3, afterFallback.entries().size());
        Assert.assertEquals(
                afterFallback.entries().stream().map(WorkspaceTextSearchEngine.Entry::lineNumber).toList(),
                afterPrimary.entries().stream().map(WorkspaceTextSearchEngine.Entry::lineNumber).toList());
    }

    @Test
    public void preservesEntryOrderInsteadOfResorting() {
        Path first = root.resolve("src/A.java");
        Path second = root.resolve("src/a.ts");
        List<WorkspaceTextSearchEngine.Entry> entries = List.of(
                new WorkspaceTextSearchEngine.Entry(second, 2, "beta", true, null),
                new WorkspaceTextSearchEngine.Entry(first, 1, "beta", true, null));
        WorkspaceTextSearchEngine.Request request = request(root.resolve("src"), "beta", "content",
                true, false, false, 0, null, false);

        WorkspaceTextSearchEngine.Result result = WorkspaceTextSearchEngine.finishResult(
                root, "beta", "content", System.currentTimeMillis(), request, List.of(),
                entries, 2);

        Assert.assertEquals(List.of(second, first),
                result.entries().stream().map(WorkspaceTextSearchEngine.Entry::path).toList());
    }

    @Test
    public void cancellationStopsJavaFallback() {
        AtomicInteger checks = new AtomicInteger();
        WorkspaceTextSearchEngine.SearchControl control = new WorkspaceTextSearchEngine.SearchControl(
                () -> checks.incrementAndGet() > 3, 30_000L);
        try {
            WorkspaceTextSearchEngine.search(request(root, "beta", "files_with_matches",
                    true, false, false, 0, null, false), true, control);
            Assert.fail("cancelled search must fail");
        } catch (WorkspaceTextSearchEngine.SearchException e) {
            Assert.assertEquals("grep_cancelled", e.code());
        }
        Assert.assertTrue(checks.get() >= 4);
    }

    @Test
    public void cancellationAndTimeoutTerminateRipgrepProcess() throws Exception {
        AtomicBoolean cancelled = new AtomicBoolean(false);
        Process cancelledProcess = new ProcessBuilder(
                "powershell", "-NoProfile", "-Command", "Start-Sleep -Seconds 10").start();
        Thread canceller = new Thread(() -> {
            try {
                Thread.sleep(200);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            cancelled.set(true);
        });
        canceller.start();
        long startedAt = System.nanoTime();
        try {
            WorkspaceTextSearchEngine.runProcess(
                    Path.of("unused"), List.of(), root,
                    new WorkspaceTextSearchEngine.SearchControl(cancelled::get, 10_000L),
                    builder -> cancelledProcess);
            Assert.fail("cancelled process must fail");
        } catch (WorkspaceTextSearchEngine.SearchException e) {
            Assert.assertEquals("grep_cancelled", e.code());
        }
        canceller.join();
        Assert.assertFalse(cancelledProcess.isAlive());
        Assert.assertTrue((System.nanoTime() - startedAt) / 1_000_000L < 5_000L);

        Process timedOutProcess = new ProcessBuilder(
                "powershell", "-NoProfile", "-Command", "Start-Sleep -Seconds 10").start();
        startedAt = System.nanoTime();
        try {
            WorkspaceTextSearchEngine.runProcess(
                    Path.of("unused"), List.of(), root,
                    new WorkspaceTextSearchEngine.SearchControl(() -> false, 250L),
                    builder -> timedOutProcess);
            Assert.fail("timed out process must fail");
        } catch (WorkspaceTextSearchEngine.SearchException e) {
            Assert.assertEquals("grep_timeout", e.code());
        }
        Assert.assertFalse(timedOutProcess.isAlive());
        Assert.assertTrue((System.nanoTime() - startedAt) / 1_000_000L < 5_000L);
    }

    @Test
    public void streamCollectorDecodesUtf8AcrossChunkBoundary() {
        String expected = "a".repeat(8191) + "中😀";
        byte[] bytes = expected.getBytes(StandardCharsets.UTF_8);
        InputStream chunked = new InputStream() {
            private int position;

            @Override
            public int read() {
                return position < bytes.length ? bytes[position++] & 0xff : -1;
            }

            @Override
            public int read(byte[] buffer, int offset, int length) {
                if (position >= bytes.length) {
                    return -1;
                }
                int count = Math.min(8192, Math.min(length, bytes.length - position));
                System.arraycopy(bytes, position, buffer, offset, count);
                position += count;
                return count;
            }
        };
        WorkspaceTextSearchEngine.StreamCollector collector =
                new WorkspaceTextSearchEngine.StreamCollector(chunked);
        collector.run();

        Assert.assertEquals(expected, collector.text());
    }

    @Test
    public void ripgrepContentDecodesChineseAndEmoji() throws Exception {
        Path file = root.resolve("unicode.txt");
        Files.writeString(file, "中文😀\n", StandardCharsets.UTF_8);
        WorkspaceTextSearchEngine.Result result = WorkspaceTextSearchEngine.search(
                new WorkspaceTextSearchEngine.Request(
                        file, "中文", null, "content",
                        0, 0, null, true, false, false, null, 0, null, false),
                false);
        Assert.assertEquals(1, result.entries().size());
        Assert.assertEquals("中文😀", result.entries().get(0).text());
    }

    @Test
    public void primaryEngineRejectsRustUnsupportedLookahead() {
        try {
            WorkspaceTextSearchEngine.search(new WorkspaceTextSearchEngine.Request(
                    root.resolve("src/A.java"), "alpha(?=\\s)", null, "files_with_matches",
                    0, 0, null, true, false, false, null, 0, null, false), false);
            Assert.fail("bundled ripgrep should reject lookahead, proving primary engine is active");
        } catch (WorkspaceTextSearchEngine.SearchException e) {
            Assert.assertEquals("grep_invalid_pattern", e.code());
        }
        WorkspaceTextSearchEngine.Result fallback = WorkspaceTextSearchEngine.search(
                new WorkspaceTextSearchEngine.Request(
                        root.resolve("src/A.java"), "alpha(?=\\s)", null, "files_with_matches",
                        0, 0, null, true, false, false, null, 0, null, false), true);
        Assert.assertEquals(1, fallback.files().size());
    }

    private static WorkspaceTextSearchEngine.Request request(
            Path path, String pattern, String mode, boolean showLineNumbers,
            boolean onlyMatching, boolean ignoreCase, Integer headLimit,
            Integer offset, boolean multiline) {
        return new WorkspaceTextSearchEngine.Request(
                path, pattern, null, mode, 0, 0, null,
                showLineNumbers, onlyMatching, ignoreCase, null, headLimit, offset, multiline);
    }

    private static void setMtime(Path path, long millis) throws Exception {
        Files.setLastModifiedTime(path, FileTime.fromMillis(millis));
    }
}
