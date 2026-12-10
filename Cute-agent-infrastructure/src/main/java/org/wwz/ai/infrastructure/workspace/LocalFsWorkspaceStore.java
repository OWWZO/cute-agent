package org.wwz.ai.infrastructure.workspace;

import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceAccessException;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceFileAccessDeniedException;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceFileMissingException;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceStore;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 本地磁盘实现：workspace 根由 {@link WorkspaceService} 按会话血缘解析。
 *
 * <p>读取侧只读，不创建目录；根目录尚未落盘时列表返回空树，单文件读取返回不存在。</p>
 */
@Component
@RequiredArgsConstructor
public class LocalFsWorkspaceStore implements WorkspaceStore {

    private static final int DEFAULT_LIMIT = 2000;
    private static final int MAX_LIMIT = 5000;
    private static final int DEFAULT_MAX_DEPTH = 12;
    private static final int MAX_MAX_DEPTH = 24;
    /** 只排除明显不该进“会话文件”的内部目录；不按 build/dist 猜测用户产物。 */
    private static final Set<String> IGNORED_DIRS = Set.of(
            ".git", ".svn", ".hg", ".cute", "node_modules", ".venv", "__pycache__", ".cache"
    );

    private final WorkspaceService workspaceService;
    private final WorkspacePathGuard workspacePathGuard;

    @Override
    public WorkspaceTree list(String sessionId, String path, Integer limit, Integer maxDepth) {
        Path root = requireRoot(sessionId);
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            return new WorkspaceTree(List.of(), false, 0);
        }
        Path base = resolveInsideRoot(root, path);
        int effectiveLimit = clamp(limit == null ? DEFAULT_LIMIT : limit, 1, MAX_LIMIT);
        int effectiveDepth = clamp(maxDepth == null ? DEFAULT_MAX_DEPTH : maxDepth, 1, MAX_MAX_DEPTH);

        List<WorkspaceEntry> entries = new ArrayList<>();
        if (!Files.isDirectory(base, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isRegularFile(base, LinkOption.NOFOLLOW_LINKS)) {
                entries.add(toEntry(root, base));
            }
            return new WorkspaceTree(entries, false, entries.size());
        }

        boolean[] truncated = {false};
        try {
            Files.walkFileTree(base, Set.of(), effectiveDepth, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (Files.isSymbolicLink(dir)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    if (!dir.equals(base) && IGNORED_DIRS.contains(dir.getFileName().toString())) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (entries.size() >= effectiveLimit) {
                        truncated[0] = true;
                        return FileVisitResult.TERMINATE;
                    }
                    if (!attrs.isRegularFile() || Files.isSymbolicLink(file)) {
                        return FileVisitResult.CONTINUE;
                    }
                    entries.add(toEntry(root, file));
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new IllegalStateException("工作区文件树读取失败", e);
        }
        entries.sort(Comparator
                .comparingLong(WorkspaceEntry::modifiedAt)
                .thenComparing(WorkspaceEntry::relativePath));
        return new WorkspaceTree(entries, truncated[0], entries.size());
    }

    @Override
    public WorkspaceEntry stat(String sessionId, String path) {
        Path root = requireRoot(sessionId);
        Path target = resolveInsideRoot(root, path);
        if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
            return new WorkspaceEntry(
                    relativePath(root, target),
                    fileName(target),
                    true,
                    0L,
                    modifiedAt(target),
                    null
            );
        }
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new WorkspaceFileMissingException("文件不存在");
        }
        return toEntry(root, target);
    }

    @Override
    public WorkspaceContent open(String sessionId, String path) {
        Path root = requireRoot(sessionId);
        Path target = resolveInsideRoot(root, normalizeRelativePath(path));
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new WorkspaceFileMissingException("文件不存在");
        }
        return new WorkspaceContent(
                fileName(target),
                fileSize(target),
                contentType(target),
                new FileSystemResource(target)
        );
    }

    private WorkspaceEntry toEntry(Path root, Path file) {
        return new WorkspaceEntry(
                relativePath(root, file),
                fileName(file),
                false,
                fileSize(file),
                modifiedAt(file),
                contentType(file)
        );
    }

    private Path requireRoot(String sessionId) {
        if (!workspaceService.isEnabled()) {
            throw new IllegalStateException("工作区未启用");
        }
        return workspaceService.resolveSessionWorkspaceRootReadOnly(sessionId);
    }

    private Path resolveInsideRoot(Path root, String rawPath) {
        Path candidate = rawPath == null || rawPath.isBlank()
                ? root
                : root.resolve(normalizeRelativePath(rawPath));
        Path guarded;
        try {
            guarded = workspacePathGuard.ensureUnderRoot(root, candidate);
        } catch (WorkspaceAccessException e) {
            throw new WorkspaceFileAccessDeniedException("路径越界");
        }
        try {
            Path realRoot = root.toRealPath();
            Path realTarget = guarded.toRealPath();
            if (!realTarget.startsWith(realRoot)) {
                throw new WorkspaceFileAccessDeniedException("路径越界");
            }
            return realTarget;
        } catch (IOException e) {
            // 文件可能刚被删除，或尚未落盘；交给调用方按“不存在”处理。
            throw new WorkspaceFileMissingException("文件或目录不存在");
        }
    }

    private static String normalizeRelativePath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return "";
        }
        String normalized = rawPath.replace('\\', '/').trim();
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        return normalized;
    }

    private static String relativePath(Path root, Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    private static String fileName(Path file) {
        Path name = file.getFileName();
        return name == null ? "" : name.toString();
    }

    private static long fileSize(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            return 0L;
        }
    }

    private static long modifiedAt(Path file) {
        try {
            return Files.getLastModifiedTime(file).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }

    private static String contentType(Path file) {
        String name = fileName(file).toLowerCase(Locale.ROOT);
        if (name.endsWith(".html") || name.endsWith(".htm")) return "text/html; charset=utf-8";
        if (name.endsWith(".css")) return "text/css; charset=utf-8";
        if (name.endsWith(".js") || name.endsWith(".mjs")) return "text/javascript; charset=utf-8";
        if (name.endsWith(".json")) return "application/json; charset=utf-8";
        if (name.endsWith(".md") || name.endsWith(".markdown")) return "text/markdown; charset=utf-8";
        if (name.endsWith(".txt") || name.endsWith(".log")) return "text/plain; charset=utf-8";
        if (name.endsWith(".svg")) return "image/svg+xml";
        if (name.endsWith(".png")) return "image/png";
        if (name.endsWith(".jpg") || name.endsWith(".jpeg")) return "image/jpeg";
        if (name.endsWith(".gif")) return "image/gif";
        if (name.endsWith(".webp")) return "image/webp";
        if (name.endsWith(".pdf")) return "application/pdf";
        try {
            String probed = Files.probeContentType(file);
            return probed == null ? "application/octet-stream" : probed;
        } catch (IOException e) {
            return "application/octet-stream";
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
