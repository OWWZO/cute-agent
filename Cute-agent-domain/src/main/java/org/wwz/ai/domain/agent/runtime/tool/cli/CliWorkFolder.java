package org.wwz.ai.domain.agent.runtime.tool.cli;

import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceFileRegistration;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * CLI 子进程的 Java 本地独立临时工作夹（Java 直读 Home 迁移第三批）。
 * <p>
 * 子进程 cwd 不再是用户 Home 物理目录，而是本工作夹；夹内结构镜像
 * Home 相对路径（{@code workspace/...}、{@code .cute/artifacts/...}），
 * 模型看到的相对路径与同机时代一致。执行前快照、执行后 diff 只在
 * 工作夹内做；产物按相对路径流式传 Python 登记原样落 Home；
 * 登记确认后删工作夹（成功/失败/超时都删，{@link #close()} 幂等）。
 * <p>
 * 执行时需读 Home 已有文件：{@link #pullReferenced(List)} 只拉 argv
 * 里引用到的文件/目录进工作夹，不全量同步 Home。拉取口径：
 * <ul>
 *   <li>输出选项（{@code --output}/{@code --out}/{@code -o} 等）的值
 *       是产物落点，不拉取；</li>
 *   <li>Home 头相对路径（{@code workspace/}、{@code memory/}、
 *       {@code skills/}、{@code .cute/}、{@code MEMORY.md}）引用了
 *       却拉不到（不存在/超限/服务失败）显式报错，不静默空跑；</li>
 *   <li>其它带 {@code /} 的 token 先 stat，存在才拉、不存在按普通
 *       参数忽略（站点路径、URL 等不是文件引用）；</li>
 *   <li>目录拉取跳过黑名单段（node_modules/target/.git/.venv/dist/
 *       build 与 .cute/tmp|trash|worktrees），上限 200 文件 / 256MiB，
 *       超限显式报错。</li>
 * </ul>
 * 拉进来的文件执行后回同步：内容变了流式登记回 Home 原相对路径，
 * 被删了经 Home API 删除；没变不动。静默写工作夹外的文件不捕获
 * （与同机时代写 Home 外不捕获同口径），对账范围收窄到工作夹。
 */
public final class CliWorkFolder implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(CliWorkFolder.class);

    static final int MAX_PULL_FILES = 200;
    static final long MAX_PULL_TOTAL_BYTES = 256L * 1024 * 1024;

    private static final Set<String> OUTPUT_OPTIONS = Set.of(
            "--output", "--out", "-o", "--output-dir", "--output_dir",
            "--output-file", "--output_file", "--outfile");
    private static final Set<String> PULL_DENY_SEGMENTS = Set.of(
            "node_modules", "target", ".git", ".venv", "dist", "build");

    private final AgentContext context;
    private final HomeFileClient homeFileClient;
    private final String ownerId;
    private final Path root;
    /** 已拉取文件：Home 相对路径 -> 拉取时内容哈希（回同步比对用）。 */
    private final Map<String, String> pulledHashes = new LinkedHashMap<>();
    private long pulledBytes;
    private boolean closed;

    private CliWorkFolder(AgentContext context, HomeFileClient homeFileClient,
                          String ownerId, Path root) {
        this.context = context;
        this.homeFileClient = homeFileClient;
        this.ownerId = ownerId;
        this.root = root;
    }

    /**
     * 建工作夹并镜像 Home 骨架（workspace/、.cute/artifacts/ 与会话 cwd）。
     * 无合法 owner 显式报错，不降级回 Home 物理 cwd。Home 服务不可用
     * 时普通命令仍可在工作夹跑（不读已有文件、不产生产物就不依赖
     * Home）；引用 Home 已有文件或登记产物时才显式报错。
     */
    public static CliWorkFolder create(AgentContext context, String captureHint) {
        String ownerId = context == null ? null : StringUtils.trimToNull(context.getUserId());
        if (ownerId == null || !ownerId.matches("[A-Za-z0-9_-]+")) {
            throw new CliWorkFolderException("缺少用户 Home，无法执行 CLI");
        }
        HomeFileClient client = context.getRuntimeDependencies() == null
                ? null : context.getRuntimeDependencies().getHomeFileClient();
        String hint = StringUtils.defaultIfBlank(captureHint, "cli")
                .replaceAll("[^A-Za-z0-9_-]", "_");
        Path root = Path.of(System.getProperty("java.io.tmpdir"), "cute-cli-work",
                hint + "-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12))
                .toAbsolutePath().normalize();
        try {
            Files.createDirectories(root.resolve("workspace"));
            Files.createDirectories(root.resolve(".cute/artifacts"));
            String cwd = StringUtils.defaultIfBlank(context.getCwd(), "workspace")
                    .replace('\\', '/');
            if (!cwd.contains("..") && !cwd.startsWith("/")) {
                Files.createDirectories(root.resolve(cwd).normalize());
            }
        } catch (IOException e) {
            throw new CliWorkFolderException("CLI 工作夹创建失败: " + e.getMessage(), e);
        }
        return new CliWorkFolder(context, client, ownerId, root);
    }

    /** 建工作夹并拉取 argv 引用的已有文件；拉取失败删夹后抛错。 */
    public static CliWorkFolder createAndPull(AgentContext context, String captureHint,
                                              List<String> args) {
        CliWorkFolder folder = create(context, captureHint);
        try {
            folder.pullReferenced(args);
            return folder;
        } catch (RuntimeException e) {
            folder.close();
            throw e;
        }
    }

    public Path root() {
        return root;
    }

    /** 已拉取已有文件的 Home 相对路径（diff 登记时排除，避免重复）。 */
    public Set<String> pulledRelativePaths() {
        return Set.copyOf(pulledHashes.keySet());
    }

    public String rootString() {
        return root.toString();
    }

    /** 按 argv 引用拉取 Home 已有文件/目录进工作夹（口径见类注释）。 */
    public void pullReferenced(List<String> args) {
        if (args == null || args.isEmpty()) {
            return;
        }
        boolean skipNext = false;
        for (String raw : args) {
            if (skipNext) {
                skipNext = false;
                continue;
            }
            if (raw == null) {
                continue;
            }
            String token = raw.trim();
            if (OUTPUT_OPTIONS.contains(token)) {
                skipNext = true;
                continue;
            }
            int eq = token.indexOf('=');
            if (eq > 0 && OUTPUT_OPTIONS.contains(token.substring(0, eq))) {
                continue;
            }
            String candidate = candidatePath(token);
            if (candidate == null) {
                continue;
            }
            pullCandidate(candidate);
        }
    }

    private void pullCandidate(String candidate) {
        if (pulledHashes.containsKey(candidate)) {
            return;
        }
        boolean homeHead = isHomeHead(candidate);
        if (homeFileClient == null || !homeFileClient.isAvailable()) {
            if (homeHead) {
                throw new CliWorkFolderException(
                        "Home 文件服务不可用，无法拉取引用文件: " + candidate);
            }
            return;
        }
        HomeFileClient.HomeStat stat;
        try {
            stat = homeFileClient.stat(ownerId, candidate, "");
        } catch (RuntimeException e) {
            if (homeHead) {
                throw new CliWorkFolderException(
                        "CLI 引用的 Home 文件拉取失败: " + candidate + "（" + e.getMessage() + "）", e);
            }
            return;
        }
        if (stat == null || !stat.exists()) {
            if (homeHead) {
                throw new CliWorkFolderException("CLI 引用的 Home 文件不存在: " + candidate);
            }
            return;
        }
        if (stat.isDir()) {
            pullDirectory(candidate);
        } else {
            pullFile(candidate, stat.size());
        }
    }

    private void pullDirectory(String dir) {
        HomeFileClient.HomeTree tree;
        try {
            tree = homeFileClient.tree(ownerId, dir, "", null, MAX_PULL_FILES + 1, null);
        } catch (RuntimeException e) {
            throw new CliWorkFolderException(
                    "CLI 引用的 Home 目录拉取失败: " + dir + "（" + e.getMessage() + "）", e);
        }
        if (tree == null || tree.entries() == null) {
            throw new CliWorkFolderException("CLI 引用的 Home 目录拉取失败: " + dir);
        }
        if (tree.truncated()) {
            throw new CliWorkFolderException(
                    "CLI 引用的 Home 目录过大，拒绝全量拉取: " + dir);
        }
        for (HomeFileClient.Entry entry : tree.entries()) {
            if (entry == null || entry.isDir() || StringUtils.isBlank(entry.path())) {
                continue;
            }
            String path = entry.path().replace('\\', '/');
            if (isDenied(path) || pulledHashes.containsKey(path)) {
                continue;
            }
            pullFile(path, entry.size());
        }
    }

    private void pullFile(String homePath, Long size) {
        if (pulledHashes.size() >= MAX_PULL_FILES) {
            throw new CliWorkFolderException(
                    "CLI 拉取文件数超过上限 " + MAX_PULL_FILES + ": " + homePath);
        }
        if (size != null && pulledBytes + size > MAX_PULL_TOTAL_BYTES) {
            throw new CliWorkFolderException(
                    "CLI 拉取总大小超过上限 " + MAX_PULL_TOTAL_BYTES + ": " + homePath);
        }
        Path target = root.resolve(homePath).normalize();
        if (!target.startsWith(root)) {
            throw new CliWorkFolderException("CLI 引用路径越界: " + homePath);
        }
        try {
            Files.createDirectories(target.getParent());
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long offset = 0;
            try (var out = Files.newOutputStream(target)) {
                while (true) {
                    HomeFileClient.HomeRead read = homeFileClient.read(ownerId, homePath, "",
                            HomeFileClient.ReadOptions.bytes(offset,
                                    HomeFileClient.MAX_READ_LIMIT_BYTES));
                    if (read == null || !read.exists()) {
                        if (offset == 0) {
                            throw new CliWorkFolderException(
                                    "CLI 引用的 Home 文件不存在: " + homePath);
                        }
                        break;
                    }
                    // Python 读协议：二进制回 contentBase64，文本回 content。
                    byte[] chunk = read.contentBase64() != null
                            ? Base64.getDecoder().decode(read.contentBase64())
                            : StringUtils.defaultString(read.content())
                                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    out.write(chunk);
                    digest.update(chunk);
                    offset += chunk.length;
                    if (!read.truncated() || chunk.length == 0) {
                        break;
                    }
                }
            }
            pulledBytes += offset;
            if (pulledBytes > MAX_PULL_TOTAL_BYTES) {
                throw new CliWorkFolderException(
                        "CLI 拉取总大小超过上限 " + MAX_PULL_TOTAL_BYTES + ": " + homePath);
            }
            pulledHashes.put(homePath,
                    java.util.HexFormat.of().formatHex(digest.digest()));
        } catch (CliWorkFolderException e) {
            throw e;
        } catch (Exception e) {
            throw new CliWorkFolderException(
                    "CLI 引用的 Home 文件拉取失败: " + homePath + "（" + e.getMessage() + "）", e);
        }
    }

    /**
     * 执行后回同步已拉取文件：改了的流式登记回 Home 原相对路径，
     * 删了的经 Home API 删除，没变的不动。失败逐项返回，不吞。
     */
    public List<CliArtifactFailure> syncBackPulled(String commandLabel) {
        List<CliArtifactFailure> failures = new ArrayList<>();
        for (Map.Entry<String, String> entry : pulledHashes.entrySet()) {
            String homePath = entry.getKey();
            Path local = root.resolve(homePath).normalize();
            try {
                if (!Files.isRegularFile(local)) {
                    homeFileClient.delete(ownerId, homePath, context.getSessionId());
                    continue;
                }
                String hash = sha256Hex(local);
                if (hash.equals(entry.getValue())) {
                    continue;
                }
                long size = Files.size(local);
                String captureId = captureIdFor(homePath);
                WorkspaceFileRegistration.LocalFileRegistrationResult result;
                try (InputStream in = Files.newInputStream(local)) {
                    result = WorkspaceFileRegistration.registerHomeStream(
                            context, homePath, in, captureId,
                            Math.max(size, 1), false,
                            context.getCurrentToolArtifactSource());
                }
                if (!result.isSuccess()) {
                    failures.add(CliArtifactFailure.builder()
                            .relativePath(homePath)
                            .reason(CliArtifactFailure.ARTIFACT_REGISTER_FAILED)
                            .message("CLI 修改的已有文件回同步失败: "
                                    + StringUtils.defaultIfBlank(result.getMessage(), result.getReason()))
                            .build());
                }
            } catch (Exception e) {
                failures.add(CliArtifactFailure.builder()
                        .relativePath(homePath)
                        .reason(CliArtifactFailure.ARTIFACT_REGISTER_FAILED)
                        .message("CLI 修改的已有文件回同步失败: " + e.getMessage())
                        .build());
            }
        }
        return failures;
    }

    private String captureIdFor(String homePath) {
        var source = context.getCurrentToolArtifactSource();
        return (source == null ? homePath
                : StringUtils.defaultIfBlank(source.getToolCallId(), homePath))
                + ":" + homePath;
    }

    /** 删工作夹（递归）；成功/失败/超时路径都走这里，幂等。 */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    log.warn("cli work folder cleanup failed: {}", path, e);
                }
            });
        } catch (IOException e) {
            log.warn("cli work folder cleanup failed: {}", root, e);
        }
    }

    /** argv token -> 可能的 Home 相对路径；不是文件引用形态返回 null。 */
    private static String candidatePath(String token) {
        String text = token.replace('\\', '/');
        while (text.startsWith("./")) {
            text = text.substring(2);
        }
        if (text.isBlank() || text.startsWith("-") || text.startsWith("/")
                || text.matches("^[A-Za-z]:.*") || text.contains("://")
                || text.contains("*") || text.contains("?") || text.contains(" ")) {
            return null;
        }
        for (String segment : text.split("/")) {
            if ("..".equals(segment)) {
                return null;
            }
        }
        if (!text.contains("/")) {
            // 裸文件名只认带扩展名且位于 Home 头的（MEMORY.md）；
            // 其余裸词是子命令/站点名，不当文件引用。
            return "MEMORY.md".equals(text) ? text : null;
        }
        return text;
    }

    private static boolean isHomeHead(String path) {
        String head = path.split("/", 2)[0];
        return head.equals("workspace") || head.equals("memory")
                || head.equals("skills") || head.equals(".cute")
                || path.equals("MEMORY.md");
    }

    private static boolean isDenied(String path) {
        String[] segments = path.split("/");
        for (int i = 0; i < segments.length; i++) {
            if (PULL_DENY_SEGMENTS.contains(segments[i])) {
                return true;
            }
            if (".cute".equals(segments[i]) && i + 1 < segments.length
                    && Set.of("tmp", "trash", "worktrees").contains(segments[i + 1])) {
                return true;
            }
        }
        return false;
    }

    private static String sha256Hex(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return java.util.HexFormat.of().formatHex(digest.digest());
    }

    public static final class CliWorkFolderException extends RuntimeException {
        public CliWorkFolderException(String message) {
            super(message);
        }

        public CliWorkFolderException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
