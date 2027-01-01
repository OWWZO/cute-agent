package org.wwz.ai.domain.agent.runtime.agent;

import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 测试用 Home 文件客户端：registerArtifact/list/delete 落临时目录，
 * 与 ToolObservationBudgetTest 的 FakeHome 同义，供 pipeline 预算测试共用。
 * 观察预算落盘走 Home API 后，测试上下文必须带 userId 与 homeFileClient，
 * 只给 workspaceRoot 会退回截断、拿不到 persisted-output 信封。
 */
final class FakeHomeFileClient implements HomeFileClient {

    private final Path root;

    FakeHomeFileClient(Path root) {
        this.root = root;
    }

    static AgentContext homeContext(Path root) {
        return AgentContext.builder()
                .userId("1").workspaceRoot("home:1")
                .runtimeDependencies(CuteRuntimeDependencies.builder()
                        .homeFileClient(new FakeHomeFileClient(root))
                        .build())
                .build();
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
            List<Entry> entries = new ArrayList<>();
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
    public Map<String, Object> delete(String ownerId, String homePath, String sessionId) {
        try {
            Files.deleteIfExists(root.resolve(homePath));
            return Map.of("homePath", homePath);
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
    public HomeRead read(String ownerId, String path, String cwd, ReadOptions options) {
        throw new UnsupportedOperationException();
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
