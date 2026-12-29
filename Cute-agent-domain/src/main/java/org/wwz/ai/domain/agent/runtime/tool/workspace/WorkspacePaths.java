package org.wwz.ai.domain.agent.runtime.tool.workspace;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Home 物理路径解析（同机本地通道用）：workspaceRoot 本身是逻辑标识
 * {@code home:<userId>}，真正需要本地文件系统的消费方经这里按 owner
 * 派生物理 Home 根。双机部署时这些消费方须与 Python 同机或改走 Home API，
 * 见部署清单。
 */
public final class WorkspacePaths {

    private static final String CUTE_TOOL = "cute-tool";
    private static final String REPO_DIR_NAME = "Cute-agent";
    private static final String APP_MODULE = "Cute-agent-app";

    private WorkspacePaths() {
    }

    /**
     * 返回应作为 {@code ${user.dir}} 展开结果的仓库根目录（其下应有 cute-tool）。
     * <p>
     * 优先识别 monorepo 根（同时存在 cute-tool 与 Cute-agent-app），
     * 避免父目录下另有同名 cute-tool 时误写。
     */
    public static Path resolveRepoRoot() {
        Path start = Path.of(System.getProperty("user.dir", ".")).toAbsolutePath().normalize();
        for (Path cursor = start; cursor != null; cursor = cursor.getParent()) {
            Path nested = cursor.resolve(REPO_DIR_NAME);
            if (isMonorepoRoot(nested)) {
                return nested.normalize();
            }
            if (isMonorepoRoot(cursor)) {
                return cursor.normalize();
            }
        }
        for (Path cursor = start; cursor != null; cursor = cursor.getParent()) {
            if (Files.isDirectory(cursor.resolve(CUTE_TOOL))) {
                return cursor.normalize();
            }
        }
        return start;
    }

    /** 会话 cwd 默认值：相对用户 Home 的逻辑 POSIX 路径。 */
    public static final String DEFAULT_CWD = "workspace";

    /**
     * 所有用户 Home 的父目录：环境变量 {@code CUTE_HOME_ROOT} 优先
     * （与 Python cute-tool 同名同义，部署须钉死绝对路径），
     * 缺省 {@code <cute-tool>/home-data}。
     */
    public static Path homeDataRoot() {
        String env = System.getenv("CUTE_HOME_ROOT");
        if (env != null && !env.isBlank()) {
            return Path.of(env.trim()).toAbsolutePath().normalize();
        }
        return resolveRepoRoot().resolve(CUTE_TOOL).resolve("home-data").normalize();
    }

    public static Path defaultHomeDataRoot() {
        return homeDataRoot();
    }

    /** 单个用户 Home 物理根；owner 合法性由调用方先校验。 */
    public static Path homePhysicalRoot(String ownerId) {
        return homeRootForOwner(homeDataRoot(), ownerId);
    }
    public static Path homeRootForOwner(Path homeDataRoot, String ownerId) {
        return homeDataRoot.resolve(ownerId).resolve("home").normalize();
    }

    /** 单个路径段的安全化：空值回退 anonymous，去掉 Windows 非法字符。 */
    public static String sanitizePathSegment(String value) {
        String safe = (value == null || value.isBlank()) ? "anonymous" : value;
        return safe.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    /**
     * 从 workspaceRoot 反推文件作用域：逻辑标识 {@code home:<owner>}
     * 或物理 Home 路径（{@code home-data/<owner>/home[/...]}）派生
     * {@code home-<owner>}；显式 rootSessionId 仍优先。
     */
    public static String fileScopeIdFromWorkspaceRoot(String workspaceRoot) {
        if (workspaceRoot == null || workspaceRoot.isBlank()) {
            return null;
        }
        String trimmed = workspaceRoot.trim();
        if (trimmed.startsWith("home:") && trimmed.length() > 5) {
            return "home-" + trimmed.substring(5);
        }
        Path root = Path.of(trimmed).toAbsolutePath().normalize();
        for (int index = 0; index < root.getNameCount() - 1; index++) {
            String segment = root.getName(index).toString();
            if ("home-data".equalsIgnoreCase(segment)
                    && index + 2 < root.getNameCount()
                    && "home".equalsIgnoreCase(root.getName(index + 2).toString())) {
                return "home-" + root.getName(index + 1).toString();
            }
        }
        return null;
    }

    private static boolean isMonorepoRoot(Path path) {
        return path != null
                && Files.isDirectory(path)
                && Files.isDirectory(path.resolve(CUTE_TOOL))
                && Files.isDirectory(path.resolve(APP_MODULE));
    }
}
