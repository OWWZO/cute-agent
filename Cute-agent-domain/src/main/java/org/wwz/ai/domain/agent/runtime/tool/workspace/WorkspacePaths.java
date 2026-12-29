package org.wwz.ai.domain.agent.runtime.tool.workspace;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 解析包含 {@code cute-tool} 的仓库根，避免 JVM {@code user.dir} 在 monorepo 上级启动时
 * 把 skilloutput 写到错误位置（如 {@code ai-agent/cute-tool} 而非 {@code Cute-agent/cute-tool}）。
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

    public static Path skillOutputSessionRoot(String sessionId) {
        return resolveRepoRoot().resolve(CUTE_TOOL).resolve("skilloutput")
                .resolve(sanitizePathSegment(sessionId)).normalize();
    }

    /** 会话 cwd 默认值：相对用户 Home 的逻辑 POSIX 路径。 */
    public static final String DEFAULT_CWD = "workspace";

    /**
     * 所有用户 Home 的默认父目录，与 Python cute-tool {@code CUTE_HOME_ROOT}
     * 默认值一致（{@code <cute-tool>/home-data}，单个用户 Home 为
     * {@code <root>/<owner>/home}）。过渡期 Java 靠物理路径与 Python 共存
     * 同一 Home；阶段3写路径切换后删除物理路径依赖。
     */
    public static Path defaultHomeDataRoot() {
        return resolveRepoRoot().resolve(CUTE_TOOL).resolve("home-data").normalize();
    }

    /** 单个用户 Home 物理根（过渡期）；owner 合法性由调用方先校验。 */
    public static Path homeRootForOwner(Path homeDataRoot, String ownerId) {
        return homeDataRoot.resolve(ownerId).resolve("home").normalize();
    }

    /** 单个路径段的安全化：空值回退 anonymous，去掉 Windows 非法字符。 */
    public static String sanitizePathSegment(String value) {
        String safe = (value == null || value.isBlank()) ? "anonymous" : value;
        return safe.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    /**
     * bash / code_execution 推沙箱用的本地根：优先会话已解析的 workspaceRoot
     *（与 workspace_write 同一目录），未设置时回退 skilloutput/{sessionId}。
     */
    public static Path resolveSandboxRoot(String configuredRoot, String sessionId) {
        if (configuredRoot != null && !configuredRoot.isBlank()) {
            return Path.of(configuredRoot.trim()).toAbsolutePath().normalize();
        }
        return skillOutputSessionRoot(sessionId);
    }

    /**
     * 从共享工作区路径反推文件作用域。父子共享 skilloutput/{rootSession}/，
     * 子会话上下文缺 rootSessionId 时仍可按实际工作区找到同一 scope。
     * 阶段1起 workspaceRoot 为用户 Home（{@code home-data/<owner>/home[/...]}）时
     * 派生 {@code home-<owner>}；显式 rootSessionId 仍优先（见 AgentContext.fileScopeId）。
     */
    public static String fileScopeIdFromWorkspaceRoot(String workspaceRoot) {
        if (workspaceRoot == null || workspaceRoot.isBlank()) {
            return null;
        }
        Path root = Path.of(workspaceRoot.trim()).toAbsolutePath().normalize();
        for (int index = 0; index < root.getNameCount() - 1; index++) {
            String segment = root.getName(index).toString();
            if ("skilloutput".equalsIgnoreCase(segment)) {
                return root.getName(index + 1).toString();
            }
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
