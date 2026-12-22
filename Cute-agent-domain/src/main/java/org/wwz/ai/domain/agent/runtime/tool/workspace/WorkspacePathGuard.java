package org.wwz.ai.domain.agent.runtime.tool.workspace;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * 保证候选路径落在允许的根目录内，防止 path traversal。
 * 可读根：workspace + skill；可写根：仅 workspace。
 */
@Component
public class WorkspacePathGuard {

    public Path ensureUnderRoot(Path root, Path candidatePath) {
        if (root == null) {
            throw new WorkspaceAccessException("workspace root is not configured");
        }
        return ensureUnderAnyRoot(List.of(root), candidatePath);
    }

    public Path ensureUnderAnyRoot(Collection<Path> roots, Path candidatePath) {
        if (roots == null || roots.isEmpty()) {
            throw new WorkspaceAccessException("no allowed path roots configured");
        }
        if (candidatePath == null) {
            throw new WorkspaceAccessException("path is required");
        }
        Path normalizedCandidate = candidatePath.toAbsolutePath().normalize();
        // 统一绝对化并归一化后再比较，既处理 .. 路径，也避免相对路径绕过根目录校验。
        for (Path root : roots) {
            if (root == null) {
                continue;
            }
            Path normalizedRoot = root.toAbsolutePath().normalize();
            if (normalizedCandidate.startsWith(normalizedRoot)) {
                return normalizedCandidate;
            }
        }
        // 不对 Agent 暴露宿主绝对路径细节，但给出可执行的修正方向。
        throw new WorkspaceAccessException(
                "path is outside allowed roots. Use a workspace-relative path (for example \"src/app.ts\"); "
                        + "reading also accepts \"skills/<name>/...\".");
    }

    /**
     * 读路径校验：除了字面路径必须在允许根内，还要解析已存在目标的真实路径，
     * 防止工作区内的 symlink/父目录软链把读取带到允许根外。
     */
    public Path ensureReadableUnderAnyRoot(Collection<Path> roots, Path candidatePath) {
        Path normalizedCandidate = ensureUnderAnyRoot(roots, candidatePath);
        Path realCandidate = resolveRealPath(normalizedCandidate);
        for (Path root : roots) {
            if (root == null) {
                continue;
            }
            Path realRoot = resolveRootRealPath(root);
            if (realCandidate.startsWith(realRoot)) {
                return normalizedCandidate;
            }
        }
        throw new WorkspaceAccessException(
                "path is outside allowed roots after resolving symlinks. Use a workspace-relative path "
                        + "inside the workspace or skills/<name>/..., and avoid symlinks that point outside.");
    }

    private static Path resolveRealPath(Path path) {
        Path current = path;
        List<Path> missing = new ArrayList<>();
        while (current != null && !Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
            Path name = current.getFileName();
            if (name == null) {
                break;
            }
            missing.add(name);
            current = current.getParent();
        }
        if (current == null) {
            return path;
        }
        Path real;
        try {
            real = current.toRealPath();
        } catch (IOException e) {
            throw new WorkspaceAccessException(
                    "Unable to resolve real path. Resolve the symlink and pass the real target path explicitly.",
                    e);
        }
        for (int index = missing.size() - 1; index >= 0; index--) {
            real = real.resolve(missing.get(index));
        }
        return real.normalize();
    }

    private static Path resolveRootRealPath(Path root) {
        Path normalized = root.toAbsolutePath().normalize();
        try {
            return normalized.toRealPath();
        } catch (IOException e) {
            return normalized;
        }
    }

    /**
     * 写路径拒绝任何位于目标根内的 symlink 组件，避免父目录软链把临时文件 rename 到工作区外。
     */
    public void ensureNoSymlinkBelow(Path root, Path candidatePath) {
        if (root == null || candidatePath == null) {
            return;
        }
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path normalizedCandidate = candidatePath.toAbsolutePath().normalize();
        if (!normalizedCandidate.startsWith(normalizedRoot)) {
            return;
        }
        Path current = normalizedRoot;
        for (Path component : normalizedRoot.relativize(normalizedCandidate)) {
            current = current.resolve(component);
            if (Files.isSymbolicLink(current)) {
                throw new WorkspaceAccessException(
                        "Refusing to write through symlink path: " + current
                                + ". Resolve the symlink and pass the real target path explicitly.");
            }
        }
    }
}
