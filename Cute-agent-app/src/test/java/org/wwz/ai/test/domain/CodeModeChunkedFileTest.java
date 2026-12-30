package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;
import org.wwz.ai.infrastructure.codemode.CodeModeExecutionBudget;
import org.wwz.ai.infrastructure.codemode.CodeModeExecutionException;
import org.wwz.ai.infrastructure.codemode.WorkspaceCodeCapability;
import org.wwz.ai.types.agent.config.CodeModeProperties;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * CodeMode 大文件分片读写：单文件上限 300MiB，整串 API 保 32MiB 并显式
 * 报错指路 readChunk/writeChunk；分片走 spool 落盘 + 流式登记，
 * Java/Python/JS 均不整串驻留。300MiB 边界用虚拟文件/分片计数模拟，
 * 不真写满盘。
 */
public class CodeModeChunkedFileTest {

    private static final long MIB = 1024L * 1024L;
    private static final long GIB = 1024L * MIB;
    private static final long LIMIT = 300L * MIB;

    /** Home 替身：小文件存 byte[]，虚拟大文件只记 size+填充字节，流式登记只计数+验哈希。 */
    private static final class FakeHome implements HomeFileClient {
        final Map<String, byte[]> files = new LinkedHashMap<>();
        final Map<String, Long> versions = new LinkedHashMap<>();
        final Map<String, Long> virtualSizes = new LinkedHashMap<>();
        long streamedBytes;
        String streamedHash;
        long streamedMaxBytesParam;

        private String hp(String path, String cwd) {
            if (path.startsWith("workspace/") || path.startsWith("skills/")
                    || path.startsWith(".cute/")) {
                return path;
            }
            return (cwd == null ? "workspace" : cwd) + "/" + path;
        }

        private Long sizeOf(String hp) {
            byte[] b = files.get(hp);
            if (b != null) return (long) b.length;
            return virtualSizes.get(hp);
        }

        @Override
        public HomeStat stat(String ownerId, String path, String cwd) {
            String hp = hp(path, cwd);
            Long size = sizeOf(hp);
            return new HomeStat(ownerId, hp, size != null, size == null ? null : "file",
                    false, size, 0L, null, versions.getOrDefault(hp, 0L), false, 1L);
        }

        @Override
        public HomeRead read(String ownerId, String path, String cwd, ReadOptions options) {
            String hp = hp(path, cwd);
            Long size = sizeOf(hp);
            if (size == null) {
                return new HomeRead(ownerId, hp, false, false, 1L, null, null, null,
                        0L, null, null, null, 0L, 0L, false, null, null, null, null, null);
            }
            long limit = options.limitBytes() == null ? size : options.limitBytes();
            if (limit > HomeFileClient.MAX_READ_LIMIT_BYTES) {
                throw new IllegalStateException("limitBytes exceeds protocol max: " + limit);
            }
            long offset = options.offset() == null ? 0L : options.offset();
            long from = Math.min(offset, size);
            long to = Math.min(size, offset + limit);
            int len = (int) (to - from);
            byte[] part = new byte[len];
            byte[] real = files.get(hp);
            if (real != null) {
                System.arraycopy(real, (int) from, part, 0, len);
            } else {
                java.util.Arrays.fill(part, (byte) 'y');
            }
            boolean truncated = to < size;
            // 模拟 Python：文本回 content，二进制回 contentBase64
            boolean text = true;
            for (byte b : part) {
                if (b < 0x09 || (b > 0x0D && b < 0x20)) { text = false; break; }
            }
            return new HomeRead(ownerId, hp, true, false, 1L, size, 0L, null,
                    versions.getOrDefault(hp, 0L),
                    text ? new String(part, StandardCharsets.UTF_8) : null,
                    text ? null : Base64.getEncoder().encodeToString(part),
                    text ? "utf-8" : "base64", offset,
                    (long) len, truncated, truncated ? to : null,
                    null, null, null, null);
        }

        @Override
        public java.util.List<HomeRead> readBatch(String ownerId, java.util.List<String> paths,
                                                  String cwd, long limitBytes) {
            java.util.List<HomeRead> result = new java.util.ArrayList<>();
            for (String path : paths) {
                result.add(read(ownerId, path, cwd, ReadOptions.bytes(0, limitBytes)));
            }
            return result;
        }

        @Override
        public HomeArtifact registerArtifact(String ownerId, String homePath, byte[] content,
                                             String captureId, String sessionId, String hash) {
            files.put(homePath, content);
            long v = versions.merge(homePath, 1L, Long::sum);
            return new HomeArtifact(homePath, homePath, (long) content.length, hash, v, 1L,
                    null, false);
        }

        @Override
        public HomeArtifact registerArtifactStream(String ownerId, String homePath, Path file,
                                                   long size, String captureId, String sessionId,
                                                   String hash, long maxBytes) {
            streamedMaxBytesParam = maxBytes;
            MessageDigest digest;
            try {
                digest = MessageDigest.getInstance("SHA-256");
                long total = 0L;
                byte[] buffer = new byte[64 * 1024];
                try (InputStream in = Files.newInputStream(file)) {
                    int n;
                    while ((n = in.read(buffer)) != -1) {
                        digest.update(buffer, 0, n);
                        total += n;
                    }
                }
                streamedBytes = total;
                streamedHash = HexFormat.of().formatHex(digest.digest());
                Assert.assertEquals("流式登记字节数必须等于声明 size", size, total);
                Assert.assertEquals("流式登记哈希必须与内容一致", hash, streamedHash);
                if (total <= 2 * MIB) {
                    files.put(homePath, Files.readAllBytes(file));
                } else {
                    virtualSizes.put(homePath, total);
                    files.remove(homePath);
                }
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            long v = versions.merge(homePath, 1L, Long::sum);
            return new HomeArtifact(homePath, homePath, size, hash, v, 1L, null, false);
        }

        @Override public HomeList list(String o, String p, String c, String cur, int l) { throw new UnsupportedOperationException(); }
        @Override public HomeTree tree(String o, String p, String c, Integer d, int e, Long k) { throw new UnsupportedOperationException(); }
        @Override public HomeWrite write(String o, String p, String c, WriteOptions opt) { throw new UnsupportedOperationException(); }
        @Override public HomeEdit edit(String o, String p, String c, EditOptions opt) { throw new UnsupportedOperationException(); }
        @Override public HomeGlob glob(String o, String pat, String p, String c, int m) { throw new UnsupportedOperationException(); }
        @Override public HomeGrep grep(String o, String pat, String p, String c, GrepOptions opt) { throw new UnsupportedOperationException(); }
    }

    private WorkspaceCodeCapability capability(FakeHome home, CodeModeProperties.Workspace limits) {
        AgentContext context = AgentContext.builder()
                .requestId("req-1").sessionId("sess-1").userId("user1")
                .runtimeDependencies(CuteRuntimeDependencies.builder()
                        .homeFileClient(home)
                        .fileRecordPort(new org.wwz.ai.test.domain.support
                                .CuteRuntimeTestSupport.InMemoryFileRecordPort())
                        .build())
                .build();
        return new WorkspaceCodeCapability(context,
                new CodeModeExecutionBudget(120_000L, 8L * GIB), null, limits);
    }

    @Test
    public void defaultsAre300MiBSingleFile() {
        CodeModeProperties properties = new CodeModeProperties();
        Assert.assertEquals(LIMIT, properties.getWorkspace().getMaxReadBytes());
        Assert.assertEquals(LIMIT, properties.getWorkspace().getMaxWriteBytes());
        Assert.assertTrue("累计写入预算必须容得下单个 300MiB 文件",
                properties.getMaxTotalMemoryBytes() >= LIMIT);
        Assert.assertEquals(8 * MIB, WorkspaceCodeCapability.MAX_CHUNK_BYTES);
        Assert.assertEquals(32 * MIB, WorkspaceCodeCapability.MAX_WHOLE_BYTES);
    }

    @Test
    public void writeChunkBeyondStringLimitStreamsAndCommits() throws Exception {
        FakeHome home = new FakeHome();
        WorkspaceCodeCapability cap = capability(home, new CodeModeProperties().getWorkspace());
        String chunk = "x".repeat((int) (8 * MIB));
        MessageDigest expected = MessageDigest.getInstance("SHA-256");
        byte[] chunkBytes = chunk.getBytes(StandardCharsets.UTF_8);
        Map<String, Object> last = null;
        for (int i = 0; i < 9; i++) {
            last = cap.writeChunk(Map.of(
                    "path", "outputs/big.txt", "content", chunk, "offset", i * 8 * MIB));
            expected.update(chunkBytes);
        }
        Assert.assertEquals(72 * MIB, ((Number) last.get("size")).longValue());

        // 未提交先读回尾片（read-your-writes 走 spool 切片，不整读）
        Map<String, Object> tail = cap.readChunk(Map.of(
                "path", "outputs/big.txt", "offset", 72 * MIB - 4, "maxBytes", 8 * MIB));
        Assert.assertEquals("xxxx", tail.get("content"));
        Assert.assertEquals(Boolean.TRUE, tail.get("eof"));

        Map<String, Object> committed = cap.commitWrite(Map.of("path", "outputs/big.txt"));
        Assert.assertEquals(72 * MIB, ((Number) committed.get("bytes")).longValue());
        Assert.assertEquals("sha256:" + HexFormat.of().formatHex(expected.digest()),
                committed.get("version"));
        Assert.assertEquals(72 * MIB, home.streamedBytes);
        Assert.assertEquals(LIMIT, home.streamedMaxBytesParam);

        Map<String, Object> head = cap.readChunk(Map.of(
                "path", "outputs/big.txt", "offset", 0L, "maxBytes", MIB));
        Assert.assertEquals(MIB, ((Number) head.get("bytes")).longValue());
        Assert.assertEquals(Boolean.FALSE, head.get("eof"));
        Assert.assertEquals(MIB, ((Number) head.get("nextOffset")).longValue());
    }

    @Test
    public void writeChunkBoundaryExactOkOverLimitExplicitAndSpoolUnchanged() {
        FakeHome home = new FakeHome();
        CodeModeProperties.Workspace limits = new CodeModeProperties().getWorkspace();
        limits.setMaxWriteBytes(10 * MIB);
        WorkspaceCodeCapability cap = capability(home, limits);

        // 单片超过分片上限：显式报错，不截断
        try {
            cap.writeChunk(Map.of("path", "outputs/a.bin",
                    "content", "x".repeat((int) (8 * MIB + 1)), "offset", 0L));
            Assert.fail("expected chunk limit");
        } catch (CodeModeExecutionException e) {
            Assert.assertEquals("CODE_MODE_FILE_TOO_LARGE", e.getErrorCode().code());
        }
        cap.writeChunk(Map.of("path", "outputs/a.bin",
                "content", "x".repeat((int) (8 * MIB)), "offset", 0L));
        // offset 不连续：显式报错并报期望 offset
        try {
            cap.writeChunk(Map.of("path", "outputs/a.bin", "content", "y", "offset", 0L));
            Assert.fail("expected offset mismatch");
        } catch (CodeModeExecutionException e) {
            Assert.assertEquals("CODE_MODE_INVALID_ARGUMENT", e.getErrorCode().code());
            Assert.assertTrue(e.getMessage().contains(String.valueOf(8 * MIB)));
        }
        cap.writeChunk(Map.of("path", "outputs/a.bin",
                "content", "x".repeat((int) (2 * MIB)), "offset", 8 * MIB));
        // 恰好上限后再写 1 字节：超限显式报错，spool 不变
        try {
            cap.writeChunk(Map.of("path", "outputs/a.bin", "content", "z", "offset", 10 * MIB));
            Assert.fail("expected file limit");
        } catch (CodeModeExecutionException e) {
            Assert.assertEquals("CODE_MODE_FILE_TOO_LARGE", e.getErrorCode().code());
        }
        Map<String, Object> committed = cap.commitWrite(Map.of("path", "outputs/a.bin"));
        Assert.assertEquals(10 * MIB, ((Number) committed.get("bytes")).longValue());
        Assert.assertEquals(10 * MIB, home.streamedBytes);
    }

    @Test
    public void readChunk300MiBBoundarySimulated() {
        FakeHome home = new FakeHome();
        home.virtualSizes.put("workspace/giant.bin", LIMIT);
        home.versions.put("workspace/giant.bin", 1L);
        WorkspaceCodeCapability cap = capability(home, new CodeModeProperties().getWorkspace());

        Map<String, Object> tail = cap.readChunk(Map.of(
                "path", "giant.bin", "offset", LIMIT - 10, "maxBytes", 8 * MIB));
        Assert.assertEquals(10L, ((Number) tail.get("bytes")).longValue());
        Assert.assertEquals("yyyyyyyyyy", tail.get("content"));
        Assert.assertEquals(Boolean.TRUE, tail.get("eof"));
        Assert.assertEquals(LIMIT, ((Number) tail.get("size")).longValue());

        // 整串读 300MiB：显式报错并指路 readChunk，不静默截断
        try {
            cap.readText(Map.of("path", "giant.bin"));
            Assert.fail("expected whole-read limit");
        } catch (CodeModeExecutionException e) {
            Assert.assertEquals("CODE_MODE_FILE_TOO_LARGE", e.getErrorCode().code());
            Assert.assertTrue(e.getMessage().contains("readChunk"));
        }
        // 单片请求超过分片上限：显式报错
        try {
            cap.readChunk(Map.of("path", "giant.bin", "offset", 0L, "maxBytes", 8 * MIB + 1));
            Assert.fail("expected chunk limit");
        } catch (CodeModeExecutionException e) {
            Assert.assertEquals("CODE_MODE_FILE_TOO_LARGE", e.getErrorCode().code());
        }
        // 文件本身超过 300MiB 单文件上限：分片读也显式报错
        home.virtualSizes.put("workspace/giant.bin", LIMIT + 1);
        WorkspaceCodeCapability cap2 = capability(home, new CodeModeProperties().getWorkspace());
        try {
            cap2.readChunk(Map.of("path", "giant.bin", "offset", 0L, "maxBytes", MIB));
            Assert.fail("expected file limit");
        } catch (CodeModeExecutionException e) {
            Assert.assertEquals("CODE_MODE_FILE_TOO_LARGE", e.getErrorCode().code());
        }
    }

    @Test
    public void wholeWriteOver32MiBExplicitErrorPointsToWriteChunk() {
        FakeHome home = new FakeHome();
        WorkspaceCodeCapability cap = capability(home, new CodeModeProperties().getWorkspace());
        try {
            cap.writeText(Map.of("path", "outputs/big.txt",
                    "content", "x".repeat((int) (33 * MIB))));
            Assert.fail("expected whole-write limit");
        } catch (CodeModeExecutionException e) {
            Assert.assertEquals("CODE_MODE_FILE_TOO_LARGE", e.getErrorCode().code());
            Assert.assertTrue(e.getMessage().contains("writeChunk"));
        }
    }

    @Test
    public void readManyOverWholeCapExplicitErrorPointsToReadChunk() {
        FakeHome home = new FakeHome();
        home.virtualSizes.put("workspace/two.bin", 2 * MIB);
        home.versions.put("workspace/two.bin", 1L);
        CodeModeProperties.Workspace limits = new CodeModeProperties().getWorkspace();
        limits.setMaxReadBytes(MIB);
        WorkspaceCodeCapability cap = capability(home, limits);
        try {
            cap.readMany(Map.of("paths", java.util.List.of("two.bin")));
            Assert.fail("expected whole-read limit");
        } catch (CodeModeExecutionException e) {
            Assert.assertEquals("CODE_MODE_FILE_TOO_LARGE", e.getErrorCode().code());
            Assert.assertTrue(e.getMessage().contains("readChunk"));
        }
    }

    @Test
    public void localChunkWriteCommitAndReadSlice() throws IOException {
        Path workspace = Files.createTempDirectory("codemode-chunk-local-");
        AgentContext context = AgentContext.builder()
                .requestId("req-1").sessionId("sess-1").userId("user1")
                .workspaceRoot(workspace.toAbsolutePath().normalize().toString())
                .build();
        WorkspaceCodeCapability cap = new WorkspaceCodeCapability(context,
                new CodeModeExecutionBudget(60_000L, 8L * GIB),
                new WorkspaceService(null, new WorkspacePathGuard(), null, null),
                new CodeModeProperties().getWorkspace());
        String part = Base64.getEncoder().encodeToString(
                "hello-".getBytes(StandardCharsets.UTF_8));
        cap.writeChunk(Map.of("path", "outputs/note.txt", "base64", part, "offset", 0L));
        cap.writeChunk(Map.of("path", "outputs/note.txt", "content", "world", "offset", 6L));
        Map<String, Object> pending = cap.readChunk(Map.of(
                "path", "outputs/note.txt", "offset", 6L, "maxBytes", 1024L));
        Assert.assertEquals("world", pending.get("content"));
        Assert.assertFalse("提交前目标文件不应出现",
                Files.exists(workspace.resolve("outputs/note.txt")));

        Map<String, Object> committed = cap.commitWrite(Map.of("path", "outputs/note.txt"));
        Assert.assertEquals(11L, ((Number) committed.get("bytes")).longValue());
        Assert.assertEquals("hello-world",
                Files.readString(workspace.resolve("outputs/note.txt"), StandardCharsets.UTF_8));
        Map<String, Object> after = cap.readChunk(Map.of(
                "path", "outputs/note.txt", "offset", 0L, "maxBytes", 5L,
                "encoding", "base64"));
        Assert.assertEquals(Base64.getEncoder().encodeToString(
                "hello".getBytes(StandardCharsets.UTF_8)), after.get("base64"));
        cap.discardPendingWrites();
    }

    @Test
    public void flushCommitsPendingAndDiscardDropsPending() {
        FakeHome home = new FakeHome();
        WorkspaceCodeCapability cap = capability(home, new CodeModeProperties().getWorkspace());
        cap.writeChunk(Map.of("path", "outputs/f.txt", "content", "data", "offset", 0L));
        var report = cap.flush();
        Assert.assertEquals(java.util.List.of("workspace/outputs/f.txt"), report.written());
        Assert.assertEquals("data", new String(
                home.files.get("workspace/outputs/f.txt"), StandardCharsets.UTF_8));

        WorkspaceCodeCapability cap2 = capability(home, new CodeModeProperties().getWorkspace());
        cap2.writeChunk(Map.of("path", "outputs/g.txt", "content", "drop", "offset", 0L));
        cap2.discardPendingWrites();
        Assert.assertTrue(cap2.flush().written().isEmpty());
        Assert.assertFalse(home.files.containsKey("workspace/outputs/g.txt"));
    }
}
