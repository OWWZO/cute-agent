package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.infrastructure.codemode.CodeModeExecutionBudget;
import org.wwz.ai.infrastructure.codemode.WorkspaceCodeCapability;
import org.wwz.ai.types.agent.config.CodeModeProperties;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阶段3阻断8：CodeMode flush if-match 逐项冲突 + readMany 真批量。
 */
public class CodeModeHomeFlushBatchTest {

    /** 内存 Home 替身：version 每次落盘 +1，外部改动走 externalPut。 */
    static final class FakeHome implements HomeFileClient {
        final Map<String, byte[]> files = new LinkedHashMap<>();
        final Map<String, Long> versions = new LinkedHashMap<>();
        int readCalls;
        int batchCalls;

        void externalPut(String homePath, String content) {
            files.put(homePath, content.getBytes(StandardCharsets.UTF_8));
            versions.merge(homePath, 1L, Long::sum);
        }

        String text(String homePath) {
            byte[] b = files.get(homePath);
            return b == null ? null : new String(b, StandardCharsets.UTF_8);
        }

        private String hp(String path, String cwd) {
            if (path.startsWith("workspace/") || path.startsWith("skills/")
                    || path.startsWith(".cute/")) {
                return path;
            }
            return (cwd == null ? "workspace" : cwd) + "/" + path;
        }

        @Override
        public HomeStat stat(String ownerId, String path, String cwd) {
            String hp = hp(path, cwd);
            byte[] b = files.get(hp);
            return new HomeStat(ownerId, hp, b != null, b == null ? null : "file",
                    false, b == null ? null : (long) b.length, 0L, null,
                    versions.getOrDefault(hp, 0L), false, 1L);
        }

        /** 与 Python MAX_LIMIT_BYTES 一致：单次 limitBytes 超 16MiB 直接拒绝。 */
        static final long PYTHON_MAX_LIMIT_BYTES = 16L * 1024 * 1024;

        private HomeRead slice(String ownerId, String hp, byte[] b, long offset, long limit) {
            if (limit > PYTHON_MAX_LIMIT_BYTES) {
                throw new IllegalStateException("limitBytes exceeds max "
                        + PYTHON_MAX_LIMIT_BYTES + ": " + limit);
            }
            int from = (int) Math.min(offset, b.length);
            int to = (int) Math.min(b.length, offset + limit);
            byte[] part = java.util.Arrays.copyOfRange(b, from, to);
            boolean truncated = to < b.length;
            return new HomeRead(ownerId, hp, true, false, 1L, (long) b.length, 0L, null,
                    versions.getOrDefault(hp, 0L), null,
                    Base64.getEncoder().encodeToString(part), null, offset,
                    (long) part.length, truncated, truncated ? (long) to : null,
                    null, null, null, null);
        }

        @Override
        public HomeRead read(String ownerId, String path, String cwd, ReadOptions options) {
            readCalls++;
            String hp = hp(path, cwd);
            byte[] b = files.get(hp);
            if (b == null) {
                return new HomeRead(ownerId, hp, false, false, 1L, null, null, null,
                        0L, null, null, null, 0L, 0L, false, null, null, null, null, null);
            }
            long offset = options.offset() == null ? 0L : options.offset();
            long limit = options.limitBytes() == null ? b.length : options.limitBytes();
            return slice(ownerId, hp, b, offset, limit);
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
        public java.util.List<HomeRead> readBatch(String ownerId, java.util.List<String> paths,
                                                  String cwd, long limitBytes) {
            batchCalls++;
            java.util.List<HomeRead> result = new java.util.ArrayList<>();
            for (String path : paths) {
                String hp = hp(path, cwd);
                byte[] b = files.get(hp);
                if (b == null) {
                    result.add(new HomeRead(ownerId, hp, false, false, 1L, null, null,
                            null, 0L, null, null, null, 0L, 0L, false, null, null,
                            null, null, null));
                } else {
                    result.add(slice(ownerId, hp, b, 0L, limitBytes));
                }
            }
            return result;
        }

        @Override public HomeList list(String o, String p, String c, String cur, int l) { throw new UnsupportedOperationException(); }
        @Override public HomeTree tree(String o, String p, String c, Integer d, int e, Long k) { throw new UnsupportedOperationException(); }
        @Override public HomeWrite write(String o, String p, String c, WriteOptions opt) { throw new UnsupportedOperationException(); }
        @Override public HomeEdit edit(String o, String p, String c, EditOptions opt) { throw new UnsupportedOperationException(); }
        @Override public HomeGlob glob(String o, String pat, String p, String c, int m) { throw new UnsupportedOperationException(); }
        @Override public HomeGrep grep(String o, String pat, String p, String c, GrepOptions opt) { throw new UnsupportedOperationException(); }
    }

    private WorkspaceCodeCapability capability(FakeHome home) {
        AgentContext context = AgentContext.builder()
                .requestId("req-1").sessionId("sess-1").userId("user1")
                .runtimeDependencies(CuteRuntimeDependencies.builder()
                        .homeFileClient(home)
                        .fileRecordPort(new org.wwz.ai.test.domain.support
                                .CuteRuntimeTestSupport.InMemoryFileRecordPort())
                        .build())
                .build();
        return new WorkspaceCodeCapability(context,
                new CodeModeExecutionBudget(30_000L, 64L * 1024 * 1024),
                null, new CodeModeProperties().getWorkspace());
    }

    @Test
    public void flushConflictDoesNotOverwriteExternalChangeButOthersSucceed() {
        FakeHome home = new FakeHome();
        home.externalPut("workspace/a.txt", "old-a");
        home.externalPut("workspace/b.txt", "old-b");
        WorkspaceCodeCapability cap = capability(home);
        cap.readText(Map.of("path", "a.txt"));
        cap.readText(Map.of("path", "b.txt"));
        cap.writeText(Map.of("path", "a.txt", "content", "new-a"));
        cap.writeText(Map.of("path", "b.txt", "content", "new-b"));
        // 执行期间外部改动 a.txt
        home.externalPut("workspace/a.txt", "external-a");

        var report = cap.flush();

        Assert.assertEquals("external-a", home.text("workspace/a.txt"));
        Assert.assertEquals("new-b", home.text("workspace/b.txt"));
        Assert.assertEquals(1, report.conflicts().size());
        Assert.assertEquals("workspace/a.txt", report.conflicts().get(0).path());
        Assert.assertEquals(List.of("workspace/b.txt"), report.written());
    }

    @Test
    public void flushNewFileCreatedExternallyDuringExecutionConflicts() {
        FakeHome home = new FakeHome();
        WorkspaceCodeCapability cap = capability(home);
        cap.writeText(Map.of("path", "c.txt", "content", "mine"));
        home.externalPut("workspace/c.txt", "theirs");

        var report = cap.flush();

        Assert.assertEquals("theirs", home.text("workspace/c.txt"));
        Assert.assertEquals(1, report.conflicts().size());
        Assert.assertTrue(report.written().isEmpty());
    }

    @Test
    public void defaultReadOverPythonCapChunksAndReadsFullFile() {
        FakeHome home = new FakeHome();
        int size = 17 * 1024 * 1024 + 123;
        byte[] big = new byte[size];
        java.util.Arrays.fill(big, (byte) 'x');
        big[size - 1] = (byte) 'y';
        home.files.put("workspace/big.bin", big);
        home.versions.put("workspace/big.bin", 1L);
        WorkspaceCodeCapability cap = capability(home);

        Map<String, Object> one = cap.readBytes(Map.of("path", "big.bin"));
        Assert.assertEquals(size, one.get("bytes"));
        byte[] decoded = Base64.getDecoder().decode((String) one.get("base64"));
        Assert.assertEquals((byte) 'y', decoded[size - 1]);

        WorkspaceCodeCapability cap2 = capability(home);
        Map<String, Object> many = cap2.readMany(Map.of("paths", List.of("big.bin")));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> files = (List<Map<String, Object>>) many.get("files");
        Assert.assertEquals(size, files.get(0).get("chars"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void readManyUsesSingleBatchCall() {
        FakeHome home = new FakeHome();
        home.externalPut("workspace/a.txt", "A");
        home.externalPut("workspace/b.txt", "B");
        home.externalPut("workspace/c.txt", "C");
        WorkspaceCodeCapability cap = capability(home);

        Map<String, Object> result = cap.readMany(Map.of("paths", List.of("a.txt", "b.txt", "c.txt")));

        Assert.assertEquals(3, result.get("count"));
        List<Map<String, Object>> files = (List<Map<String, Object>>) result.get("files");
        Assert.assertEquals("A", files.get(0).get("content"));
        Assert.assertEquals("C", files.get(2).get("content"));
        Assert.assertEquals("readMany 必须一次批量调用，不得逐文件 read", 0, home.readCalls);
        Assert.assertEquals(1, home.batchCalls);
    }
}
