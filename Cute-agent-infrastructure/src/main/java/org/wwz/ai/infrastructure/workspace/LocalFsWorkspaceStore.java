package org.wwz.ai.infrastructure.workspace;

import lombok.RequiredArgsConstructor;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceAccessException;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContent;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceEntry;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceFileAccessDeniedException;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceFileMissingException;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePanelVisibility;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceTree;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 本地磁盘读取实现，由 {@link LocalFsWorkspaceProvider} 组合使用。
 *
 * <p>读取侧只读，不创建目录；根目录尚未落盘时列表返回空树，单文件读取返回不存在。</p>
 */
@RequiredArgsConstructor
class LocalFsWorkspaceStore {

    private static final int DEFAULT_LIMIT = 2000;
    private static final int MAX_LIMIT = 5000;
    private static final int DEFAULT_MAX_DEPTH = 12;
    private static final int MAX_MAX_DEPTH = 24;
    /** 只排除明显不该进“会话文件”的内部目录；不按 build/dist 猜测用户产物。 */
    private static final Set<String> IGNORED_DIRS = Set.of(
            ".git", ".svn", ".hg", ".cute", "node_modules", ".venv", "__pycache__", ".cache"
    );

    private final WorkspacePathGuard workspacePathGuard;

    public WorkspaceTree list(Path root,
                              String path,
                              Integer limit,
                              Integer maxDepth,
                              boolean includeDirectories) {
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            return new WorkspaceTree(List.of(), false, 0);
        }
        Path base = resolveInsideRoot(root, path);
        String baseRelative = relativePath(root, base);
        int effectiveLimit = clamp(limit == null ? DEFAULT_LIMIT : limit, 1, MAX_LIMIT);
        int effectiveDepth = clamp(maxDepth == null ? DEFAULT_MAX_DEPTH : maxDepth, 1, MAX_MAX_DEPTH);

        List<WorkspaceEntry> entries = new ArrayList<>();
        if (!Files.isDirectory(base, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isRegularFile(base, LinkOption.NOFOLLOW_LINKS)
                    && WorkspacePanelVisibility.isVisible(
                            relativePath(root, base), relativePath(root, base))) {
                entries.add(toEntry(root, base, readAttributes(base)));
            }
            return new WorkspaceTree(entries, false, entries.size());
        }

        boolean[] truncated = {false};
        Set<String> seenPaths = new HashSet<>();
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
                    if (includeDirectories && !dir.equals(base)) {
                        if (!addEntry(
                                root, dir, attrs, entries, seenPaths, effectiveLimit, truncated, baseRelative)) {
                            return FileVisitResult.TERMINATE;
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (Files.isSymbolicLink(file)) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (attrs.isDirectory()) {
                        if (includeDirectories
                                && !IGNORED_DIRS.contains(file.getFileName().toString())) {
                            if (!addEntry(
                                    root, file, attrs, entries, seenPaths,
                                    effectiveLimit, truncated, baseRelative)) {
                                return FileVisitResult.TERMINATE;
                            }
                        }
                        return FileVisitResult.CONTINUE;
                    }
                    if (!attrs.isRegularFile()) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (!addEntry(
                            root, file, attrs, entries, seenPaths, effectiveLimit, truncated, baseRelative)) {
                        return FileVisitResult.TERMINATE;
                    }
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

    public WorkspaceEntry stat(Path root, String path) {
        if (WorkspacePanelVisibility.isDenied(path)) {
            throw new WorkspaceFileAccessDeniedException("path is denied");
        }
        Path target = resolveInsideRoot(root, path);
        BasicFileAttributes attrs = readAttributes(target);
        if (attrs.isDirectory()) {
            return new WorkspaceEntry(
                    relativePath(root, target),
                    fileName(target),
                    true,
                    0L,
                    attrs.lastModifiedTime().toMillis(),
                    versionOf(attrs),
                    null
            );
        }
        if (!attrs.isRegularFile()) {
            throw new WorkspaceFileMissingException("文件不存在");
        }
        return toEntry(root, target, attrs);
    }

    public WorkspaceContent open(Path root, String path) {
        if (WorkspacePanelVisibility.isDenied(path)) {
            throw new WorkspaceFileAccessDeniedException("path is denied");
        }
        Path target = resolveInsideRoot(root, normalizeRelativePath(path));
        BasicFileAttributes attrs = readAttributes(target);
        if (!attrs.isRegularFile()) {
            throw new WorkspaceFileMissingException("文件不存在");
        }
        Path finalTarget = target;
        return new WorkspaceContent.StreamContent(
                fileName(target),
                attrs.size(),
                contentType(target),
                versionOf(attrs),
                () -> Files.newInputStream(finalTarget)
        );
    }

    private WorkspaceEntry toEntry(Path root, Path file, BasicFileAttributes attrs) {
        boolean directory = attrs.isDirectory();
        return new WorkspaceEntry(
                relativePath(root, file),
                fileName(file),
                directory,
                directory ? 0L : attrs.size(),
                attrs.lastModifiedTime().toMillis(),
                versionOf(attrs),
                directory ? null : contentType(file)
        );
    }

    private boolean addEntry(Path root,
                             Path path,
                             BasicFileAttributes attrs,
                             List<WorkspaceEntry> entries,
                             Set<String> seenPaths,
                             int limit,
                             boolean[] truncated,
                             String baseRelative) {
        String relativePath = relativePath(root, path);
        if (relativePath == null) {
            return true;
        }
        if (!WorkspacePanelVisibility.isVisible(relativePath, baseRelative)) {
            return true;
        }
        if (!seenPaths.add(relativePath)) {
            return true;
        }
        if (entries.size() >= limit) {
            truncated[0] = true;
            return false;
        }
        entries.add(toEntry(root, path, attrs));
        return true;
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

    private static BasicFileAttributes readAttributes(Path file) {
        try {
            return Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException e) {
            throw new WorkspaceFileMissingException("文件或目录不存在");
        }
    }

    /**
     * 轻量内容版本：不读文件内容，只依赖大小、修改时间和文件身份。
     *
     * <p>同一个路径只要版本变化，内容 URL 就变化，浏览器缓存自然失效；版本不变时
     * 可以安全地长期缓存。远端实现可以返回自己的 etag / revision。</p>
     */
    private static String versionOf(BasicFileAttributes attrs) {
        Object fileKey = attrs.fileKey();
        int keyHash = fileKey == null ? 0 : String.valueOf(fileKey).hashCode();
        return Long.toHexString(attrs.lastModifiedTime().toMillis())
                + "-" + Long.toHexString(attrs.size())
                + "-" + Integer.toHexString(keyHash);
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
