package org.wwz.ai.domain.agent.runtime.tool.workspace;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerWriteRepository;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillDefinition;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRegistry;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 解析并初始化会话工作区；路径支持虚拟 {@code skills/} → runtime skill 库。
 * <p>
 * 阶段1（共享 Home）：有 userId 时工作区根为该用户 Home 物理根
 * （{@code <homeRoot>/<userId>/home}，与 Python 默认一致），所有会话共享；
 * 会话只保留 cwd 指针（相对 Home 的逻辑 POSIX 路径）。阶段2子段B起 workspace 读写搜索工具走 Home API；CLI 等其余文件通道
 * 过渡期仍走本地物理路径与 Python 共存同一 Home，后续阶段逐个切 Home API 后
 * 删除物理路径依赖。无 userId 时降级旧会话根（skilloutput/{rootSessionId}）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WorkspaceService {

    private final WorkspaceRuntimeOptions workspaceRuntimeOptions;
    private final WorkspacePathGuard workspacePathGuard;
    private final SkillRegistry skillRegistry;
    private final SkillVirtualPaths skillVirtualPaths;

    /**
     * 血缘上溯用。用 setter 注入而非构造参数：本类有 18 个测试直接 new 4 参构造，
     * 加构造参数会让它们全部要改，而它们都不关心血缘。为 null 时退化为「自己的目录」。
     */
    private IExecutionLedgerReadRepository executionLedgerReadRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setExecutionLedgerReadRepository(IExecutionLedgerReadRepository repository) {
        this.executionLedgerReadRepository = repository;
    }

    /** cwd 写入用（阶段2子段B）：setter 注入同上。 */
    private IExecutionLedgerWriteRepository executionLedgerWriteRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setExecutionLedgerWriteRepository(IExecutionLedgerWriteRepository repository) {
        this.executionLedgerWriteRepository = repository;
    }

    /**
     * 持久化会话 cwd 指针（updateSessionCwdRel 的生产入口）：
     * workspace_cd 工具与手动切换接口共用。仓储缺失/会话行不存在时
     * 返回 false（内存 cwd 仍生效），不抛异常拖垮工具调用。
     */
    public boolean updateSessionCwd(String sessionId, String cwdRel) {
        String normalized = normalizeCwd(cwdRel);
        if (StringUtils.isBlank(sessionId) || normalized == null
                || executionLedgerWriteRepository == null) {
            return false;
        }
        try {
            return executionLedgerWriteRepository.updateSessionCwdRel(sessionId, normalized) > 0;
        } catch (RuntimeException e) {
            log.warn("update session cwd_rel failed, sessionId={}", sessionId, e);
            return false;
        }
    }

    public boolean isEnabled() {
        return workspaceRuntimeOptions != null && workspaceRuntimeOptions.isEnabled();
    }

    public Path resolveAndEnsureRoot(String sessionId) {
        Path root = resolveRoot(sessionId);
        try {
            Files.createDirectories(root);
        } catch (IOException e) {
            throw new WorkspaceAccessException("failed to create workspace root: " + root, e);
        }
        return root;
    }

    public Path resolveRoot(String sessionId) {
        if (!isEnabled()) {
            throw new WorkspaceAccessException("workspace tools are disabled");
        }
        String template = workspaceRuntimeOptions.getRootTemplate();
        if (StringUtils.isBlank(template) || isDefaultSkillOutputTemplate(template)) {
            return WorkspacePaths.skillOutputSessionRoot(sessionId);
        }
        String expanded = expandTemplate(template, sessionId);
        return Path.of(expanded).toAbsolutePath().normalize();
    }

    /** owner 格式与 Python Home API 一致：{@code [A-Za-z0-9_-]+}。 */
    private static final java.util.regex.Pattern OWNER_ID_PATTERN =
            java.util.regex.Pattern.compile("[A-Za-z0-9_-]+");

    /** 校验 owner（userId）格式；不合规直接报错，不降级乱拼路径。 */
    public static String requireValidOwnerId(String userId) {
        String owner = StringUtils.trimToEmpty(userId);
        if (!OWNER_ID_PATTERN.matcher(owner).matches()) {
            throw new WorkspaceAccessException("invalid home ownerId: " + userId);
        }
        return owner;
    }

    public static boolean isValidOwnerId(String userId) {
        return userId != null && OWNER_ID_PATTERN.matcher(userId.trim()).matches();
    }

    /** Home 逻辑标识（owner + cwd 语义的根标识，不含宿主机路径）。 */
    public String homeLogicalId(String userId) {
        return "home:" + requireValidOwnerId(userId);
    }

    /**
     * 按 userId 解析用户 Home 物理根（过渡期）：{@code <homeRoot>/<userId>/home}，
     * homeRoot 配置默认与 Python {@code CUTE_HOME_ROOT} 默认一致。
     * 阶段3写路径切换后删除物理路径依赖，只保留逻辑标识 + Home API。
     */
    public Path resolveHomeRoot(String userId) {
        String owner = requireValidOwnerId(userId);
        return WorkspacePaths.homeRootForOwner(resolveHomeDataRoot(), owner);
    }

    /** Home 父目录：配置项可覆盖，支持 {repoRoot} 占位；空白回退 Python 默认。 */
    public Path resolveHomeDataRoot() {
        String configured = workspaceRuntimeOptions == null
                ? null : workspaceRuntimeOptions.getHomeRoot();
        if (StringUtils.isBlank(configured)) {
            return WorkspacePaths.defaultHomeDataRoot();
        }
        String expanded = configured.trim()
                .replace("{repoRoot}", WorkspacePaths.resolveRepoRoot().toString())
                .replace("${user.dir}", WorkspacePaths.resolveRepoRoot().toString());
        return Path.of(expanded).toAbsolutePath().normalize();
    }

    /** 解析并确保 Home 根与默认 cwd 目录存在（写/CLI 过渡期共存同一 Home）。 */
    public Path resolveAndEnsureHomeRoot(String userId) {
        Path home = resolveHomeRoot(userId);
        try {
            Files.createDirectories(home.resolve(WorkspacePaths.DEFAULT_CWD));
        } catch (IOException e) {
            throw new WorkspaceAccessException("failed to create home root: " + home, e);
        }
        return home;
    }

    /** workspaceRoot 是否正是该 userId 的 Home 物理根（工具层判断 Home 模式）。 */
    public boolean isHomeRoot(String userId, String workspaceRoot) {
        if (!isValidOwnerId(userId) || StringUtils.isBlank(workspaceRoot)) {
            return false;
        }
        try {
            return resolveHomeRoot(userId).equals(
                    Path.of(workspaceRoot.trim()).toAbsolutePath().normalize());
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * 解析「该会话应使用的工作区根」：有 userId 时为用户 Home（所有会话共享，
     * 子会话天然同根）；无 userId 时沿血缘查会话 owner，查不到降级旧会话根
     * （skilloutput/{rootSessionId}，上溯失败降级自身目录，不抛异常）。
     */
    public Path resolveSessionHomeRoot(String sessionId, String userId) {
        if (StringUtils.isNotBlank(userId)) {
            return resolveAndEnsureHomeRoot(userId);
        }
        String owner = lookupSessionOwnerId(sessionId);
        if (StringUtils.isNotBlank(owner)) {
            return resolveAndEnsureHomeRoot(owner);
        }
        return resolveAndEnsureRoot(resolveRootSessionId(sessionId));
    }

    /**
     * 只读解析：不创建目录。按 session 查 userId → Home 根，读不到 user
     * 降级旧会话根。
     *
     * <p>公开的文件内容 URL 没有登录态，不能因为一个不存在的 sessionId 就在磁盘上
     * 建出空目录；读取侧必须只读。</p>
     */
    public Path resolveSessionWorkspaceRootReadOnly(String sessionId) {
        String owner = lookupSessionOwnerId(sessionId);
        if (StringUtils.isNotBlank(owner)) {
            return resolveHomeRoot(owner);
        }
        return resolveRoot(resolveRootSessionId(sessionId));
    }

    /**
     * 解析会话 cwd（相对 Home 的逻辑 POSIX 路径）：自身 cwd_rel 为空时沿
     * parent/root 血缘继承，全部为空默认 {@code workspace}。
     * cwd_rel 走专用容错查询，迁移未执行时回退默认，不拖垮装配。
     */
    public String resolveSessionCwd(String sessionId) {
        if (StringUtils.isBlank(sessionId) || executionLedgerReadRepository == null) {
            return WorkspacePaths.DEFAULT_CWD;
        }
        String current = sessionId;
        Set<String> visited = new HashSet<>();
        while (StringUtils.isNotBlank(current) && visited.add(current)) {
            DialogueSession session = safeQuerySession(current);
            String cwdRel = session == null ? null : session.getCwdRel();
            if (StringUtils.isBlank(cwdRel)) {
                cwdRel = safeQueryCwdRel(current);
            }
            String normalized = normalizeCwd(cwdRel);
            if (normalized != null) {
                return normalized;
            }
            if (session == null) {
                break;
            }
            String parent = StringUtils.defaultIfBlank(
                    session.getParentSessionId(), null);
            if (parent == null && StringUtils.isNotBlank(session.getRootSessionId())
                    && !session.getRootSessionId().equals(current)) {
                parent = session.getRootSessionId();
            }
            current = parent;
        }
        return WorkspacePaths.DEFAULT_CWD;
    }

    /**
     * 归一化 cwd：逻辑 POSIX 相对路径，折叠 {@code .} 与空段；
     * 绝对路径 / 盘符 / {@code ..} 逃逸 / NUL 一律视为无效返回 null（调用方回退默认）。
     */
    public static String normalizeCwd(String cwd) {
        if (StringUtils.isBlank(cwd)) {
            return null;
        }
        String text = cwd.trim().replace('\\', '/');
        if (text.startsWith("/") || text.startsWith("~")
                || text.matches("^[A-Za-z]:.*") || text.indexOf('\0') >= 0) {
            return null;
        }
        java.util.Deque<String> stack = new java.util.ArrayDeque<>();
        for (String segment : text.split("/")) {
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                if (stack.isEmpty()) {
                    return null;
                }
                stack.removeLast();
            } else {
                stack.addLast(segment);
            }
        }
        return stack.isEmpty() ? null : String.join("/", stack);
    }

    /** 沿血缘查会话 owner：自身 userId 为空时上溯父/root。查不到返回 null。 */
    public String lookupSessionOwnerId(String sessionId) {
        if (StringUtils.isBlank(sessionId) || executionLedgerReadRepository == null) {
            return null;
        }
        String current = sessionId;
        Set<String> visited = new HashSet<>();
        while (StringUtils.isNotBlank(current) && visited.add(current)) {
            DialogueSession session = safeQuerySession(current);
            if (session == null) {
                return null;
            }
            if (StringUtils.isNotBlank(session.getUserId())) {
                return session.getUserId();
            }
            String parent = StringUtils.defaultIfBlank(session.getParentSessionId(), null);
            if (parent == null && StringUtils.isNotBlank(session.getRootSessionId())
                    && !session.getRootSessionId().equals(current)) {
                parent = session.getRootSessionId();
            }
            current = parent;
        }
        return null;
    }

    private DialogueSession safeQuerySession(String sessionId) {
        try {
            return executionLedgerReadRepository.querySessionEntity(sessionId);
        } catch (RuntimeException e) {
            log.warn("query session for home/cwd resolution failed, sessionId={}", sessionId, e);
            return null;
        }
    }

    private String safeQueryCwdRel(String sessionId) {
        try {
            return executionLedgerReadRepository.querySessionCwdRel(sessionId);
        } catch (RuntimeException e) {
            log.warn("query session cwd_rel failed, fallback to default cwd, sessionId={}", sessionId, e);
            return null;
        }
    }

    /**
     * 解析会话树根 ID，供工作区 watcher 路由到同一份 canonical root。
     * 查询失败或会话不存在时退化为自身，不创建目录。
     */
    public String resolveSessionRootSessionId(String sessionId) {
        return resolveRootSessionId(sessionId);
    }

    private String resolveRootSessionId(String sessionId) {
        if (StringUtils.isBlank(sessionId) || executionLedgerReadRepository == null) {
            return sessionId;
        }
        String current = sessionId;
        Set<String> visited = new HashSet<>();
        while (StringUtils.isNotBlank(current) && visited.add(current)) {
            DialogueSession session = executionLedgerReadRepository.querySessionEntity(current);
            if (session == null) {
                return current;
            }
            if (StringUtils.isNotBlank(session.getRootSessionId())) {
                // 快速路径：root_session_id 已回填，一次查询到底
                return session.getRootSessionId();
            }
            String parent = session.getParentSessionId();
            if (StringUtils.isBlank(parent)) {
                return current;
            }
            current = parent;
        }
        return sessionId;
    }

    /**
     * 读/list/glob/grep：虚拟 skills/ 直达库；否则 workspace + 已注册 skill 真实路径。
     */
    public Path resolveAllowedPath(Path workspaceRoot, String rawPath) {
        return resolveAllowedPath(workspaceRoot, workspaceRoot, rawPath);
    }

    /**
     * 相对路径以 {@code baseRoot}（会话 cwd 物理目录）为基准解析，
     * 守卫边界仍是 {@code workspaceRoot}（Home 根）：{@code ..} 只能在 Home 内移动。
     * 过渡期本地工具（write/edit/glob/grep）与 Home API 读路径共用同一 cwd 语义。
     */
    public Path resolveAllowedPath(Path workspaceRoot, Path baseRoot, String rawPath) {
        validateConcretePath(rawPath);
        Optional<Path> virtual = skillVirtualPaths == null
                ? Optional.empty()
                : skillVirtualPaths.tryResolve(rawPath);
        if (virtual.isPresent()) {
            return workspacePathGuard.ensureReadableUnderAnyRoot(
                    listReadableRoots(workspaceRoot), virtual.get());
        }
        Path candidate = resolveCandidate(baseRoot, rawPath);
        return workspacePathGuard.ensureReadableUnderAnyRoot(
                listReadableRoots(workspaceRoot), candidate);
    }

    /**
     * 写/edit：虚拟 skills/ 可写全局库；否则仅会话 workspace。
     */
    public Path resolveWritablePath(Path workspaceRoot, String rawPath) {
        return resolveWritablePath(workspaceRoot, workspaceRoot, rawPath);
    }

    /** 同 {@link #resolveAllowedPath(Path, Path, String)}：cwd 为基准、Home 为界。 */
    public Path resolveWritablePath(Path workspaceRoot, Path baseRoot, String rawPath) {
        validateConcretePath(rawPath);
        Optional<Path> virtual = skillVirtualPaths == null
                ? Optional.empty()
                : skillVirtualPaths.tryResolve(rawPath);
        if (virtual.isPresent()) {
            Path target = virtual.get();
            Path libraryRoot = skillVirtualPaths.libraryRootOrNull();
            if (libraryRoot != null) {
                workspacePathGuard.ensureNoSymlinkBelow(libraryRoot, target);
            } else if (Files.isSymbolicLink(target)) {
                throw new WorkspaceAccessException(
                        "Refusing to write through symlink path: " + target
                                + ". Resolve the symlink and pass the real target path explicitly.");
            }
            return target;
        }
        Path candidate = resolveCandidate(baseRoot, rawPath);
        Path validated = workspacePathGuard.ensureUnderRoot(workspaceRoot, candidate);
        workspacePathGuard.ensureNoSymlinkBelow(workspaceRoot, validated);
        return validated;
    }

    public List<Path> listReadableRoots(Path workspaceRoot) {
        Set<Path> roots = new LinkedHashSet<>();
        if (workspaceRoot != null) {
            roots.add(workspaceRoot.toAbsolutePath().normalize());
        }
        Path lib = skillVirtualPaths == null ? null : skillVirtualPaths.libraryRootOrNull();
        if (lib != null) {
            roots.add(lib);
        }
        if (skillRegistry != null && skillRegistry.isEnabled()) {
            for (SkillDefinition skill : skillRegistry.listSkills()) {
                if (skill == null || skill.getBasePath() == null) {
                    continue;
                }
                roots.add(skill.getBasePath().toAbsolutePath().normalize());
            }
        }
        return new ArrayList<>(roots);
    }

    /**
     * 绝对路径 → Agent 可见的虚拟/相对路径。
     * 库内 → {@code skills/...}；会话工作区内 → 相对 cwd；其它 → 仅文件名（不暴露宿主路径）。
     */
    public String toAgentVisiblePath(Path workspaceRoot, Path absolutePath) {
        return toAgentVisiblePath(workspaceRoot, workspaceRoot, absolutePath);
    }

    /**
     * Agent 可见路径以 {@code baseRoot}（会话 cwd）为基准：cwd 内为相对路径、
     * cwd 本身为 {@code .}、Home 内 cwd 外为 {@code ../...}（可原样传回工具）；
     * 库内为 {@code skills/...}；其它仅文件名（不暴露宿主路径）。
     */
    public String toAgentVisiblePath(Path workspaceRoot, Path baseRoot, Path absolutePath) {
        if (absolutePath == null) {
            return null;
        }
        Path abs = absolutePath.toAbsolutePath().normalize();
        Path lib = skillVirtualPaths == null ? null : skillVirtualPaths.libraryRootOrNull();
        if (lib != null && abs.startsWith(lib)) {
            String rel = lib.relativize(abs).toString().replace('\\', '/');
            return rel.isEmpty() ? SkillVirtualPaths.PREFIX : SkillVirtualPaths.PREFIX_SLASH + rel;
        }
        if (workspaceRoot != null) {
            Path ws = workspaceRoot.toAbsolutePath().normalize();
            if (abs.startsWith(ws)) {
                Path base = baseRoot == null ? ws : baseRoot.toAbsolutePath().normalize();
                String rel = base.relativize(abs).toString().replace('\\', '/');
                return rel.isEmpty() ? "." : rel;
            }
        }
        Path name = abs.getFileName();
        return name == null ? "path" : name.toString();
    }

    private Path resolveCandidate(Path workspaceRoot, String rawPath) {
        if (StringUtils.isBlank(rawPath)) {
            throw new WorkspaceAccessException("path is required");
        }
        Path candidate = Path.of(rawPath.trim());
        if (!candidate.isAbsolute()) {
            if (workspaceRoot == null) {
                throw new WorkspaceAccessException("workspace root is not configured");
            }
            candidate = workspaceRoot.resolve(candidate);
        }
        return candidate;
    }

    private void validateConcretePath(String rawPath) {
        if (StringUtils.isBlank(rawPath)) {
            throw new WorkspaceAccessException("path is required");
        }
        if (rawPath.indexOf('\0') >= 0) {
            throw new WorkspaceAccessException("path contains invalid NUL character");
        }
        if (rawPath.matches(".*[*?\\[\\]].*")) {
            throw new WorkspaceAccessException(
                    "path must be a concrete file or directory, not a wildcard pattern: " + rawPath
                            + ". Put wildcard matching in pattern and pass only a directory or file path in path.");
        }
    }

    private boolean isDefaultSkillOutputTemplate(String template) {
        String normalized = template.replace('\\', '/');
        return normalized.contains("cute-tool/skilloutput")
                || normalized.contains("{repoRoot}")
                || normalized.contains("${user.dir}");
    }

    private String expandTemplate(String template, String sessionId) {
        String safeSessionId = StringUtils.defaultIfBlank(sessionId, "anonymous")
                .replaceAll("[\\\\/:*?\"<>|]", "_");
        String repoRoot = WorkspacePaths.resolveRepoRoot().toString();
        return template
                .replace("{sessionId}", safeSessionId)
                .replace("{repoRoot}", repoRoot)
                .replace("${user.dir}", repoRoot)
                .replace("${java.io.tmpdir}", System.getProperty("java.io.tmpdir", "."));
    }
}
