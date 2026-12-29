package org.wwz.ai.application.agent.file;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContent;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContext;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceEntry;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceProvider;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRef;
import org.wwz.ai.domain.agent.adapter.port.HomeClientException;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePaths;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceTree;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 工作区文件读取面：左侧文件树、单文件 stat、文件内容预览。
 *
 * <p>存储实现由 {@link WorkspaceProvider} 决定：本地磁盘、远端沙箱或对象存储都可以替换，
 * 这一层只负责会话授权，并把存储事实映射成带内容 URL 的响应。</p>
 *
 * <p>路径口径（阶段2子段C）：入参 {@code path} 与出参 {@code relativePath}
 * 都是 homePath（Home 相对逻辑 POSIX 路径，如 {@code workspace/reports/a.md}）；
 * 内容 URL 由后端按 homePath 拼，前端只消费 previewUrl/downloadUrl，
 * 不再自拼。响应形状不变。</p>
 */
@Service
@RequiredArgsConstructor
public class WorkspaceFileApplicationService {

    private final ConversationSessionAuthorizationService conversationSessionAuthorizationService;
    private final WorkspaceProviderRegistry workspaceProviderRegistry;
    private final WorkspaceContext workspaceContext;

    /** cwd 切换用（阶段2子段B）：setter 注入，避免改构造器签名。 */
    private HomeFileClient homeFileClient;
    private WorkspaceService workspaceService;
    private HomeFileTransferApplicationService transferService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setHomeFileClient(HomeFileClient homeFileClient) {
        this.homeFileClient = homeFileClient;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setWorkspaceService(WorkspaceService workspaceService) {
        this.workspaceService = workspaceService;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTransferService(HomeFileTransferApplicationService transferService) {
        this.transferService = transferService;
    }

    /** 当前会话 cwd（相对 Home 的逻辑路径，默认 workspace）。 */
    public String getCwd(String userId, String sessionId) {
        conversationSessionAuthorizationService.ensureExistingSessionAccessible(userId, sessionId);
        return workspaceService == null
                ? WorkspacePaths.DEFAULT_CWD : workspaceService.resolveSessionCwd(sessionId);
    }

    /**
     * 手动切换会话 cwd（进入项目）：{@code cwd} 为 Home 相对逻辑路径
     * （如 {@code workspace/projects/demo}），必须是 Home 内已存在目录；
     * 落 {@code dialogue_session.cwd_rel}，下一轮装配与子 Agent 继承。
     * 前端文件面板（子段C）调此接口，不直接写库。
     */
    public String changeCwd(String userId, String sessionId, String cwd) {
        conversationSessionAuthorizationService.ensureExistingSessionAccessible(userId, sessionId);
        String normalized = WorkspaceService.normalizeCwd(cwd);
        if (normalized == null) {
            throw new IllegalArgumentException(
                    "cwd must be a Home-relative directory such as workspace/projects/demo");
        }
        if (homeFileClient == null || !homeFileClient.isAvailable() || workspaceService == null) {
            throw new IllegalStateException("Home file service unavailable");
        }
        HomeFileClient.HomeStat stat;
        try {
            stat = homeFileClient.stat(userId, normalized, null);
        } catch (HomeClientException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
        if (!stat.exists() || !stat.isDir()) {
            throw new IllegalArgumentException("cwd is not an existing directory: " + normalized);
        }
        String target = WorkspaceService.normalizeCwd(stat.path());
        if (target == null || !workspaceService.updateSessionCwd(sessionId, target)) {
            throw new IllegalStateException("failed to persist cwd for session " + sessionId);
        }
        return target;
    }

    public WorkspaceFileTree listTree(String userId,
                                      String sessionId,
                                      String path,
                                      Integer limit,
                                      Integer maxDepth) {
        return listTree(userId, sessionId, path, limit, maxDepth, false);
    }

    public WorkspaceFileTree listTree(String userId,
                                      String sessionId,
                                      String path,
                                      Integer limit,
                                      Integer maxDepth,
                                      boolean includeDirectories) {
        return listTree(userId, sessionId, path, limit, maxDepth,
                includeDirectories, null);
    }

    /**
     * 拉取式面板树（阶段5，5.9）：带 {@code knownVersion} 时先比对
     * Home 总版本号，未变返回 {@code null}（调用方回 HTTP 304，不重拉树）；
     * 变了或没带版本才列目录，响应带最新 {@code homeVersion} 作下次探针基线。
     * 版本号汇总主 Agent、子 Agent 与其他会话的全部写入，不靠任何 Agent 的流。
     */
    public WorkspaceFileTree listTree(String userId,
                                      String sessionId,
                                      String path,
                                      Integer limit,
                                      Integer maxDepth,
                                      boolean includeDirectories,
                                      Long knownVersion) {
        conversationSessionAuthorizationService.ensureExistingSessionAccessible(userId, sessionId);
        if (homeFileClient == null || !homeFileClient.isAvailable()) {
            throw new IllegalStateException("Home file service unavailable");
        }
        Long homeVersion = currentHomeVersion(userId);
        if (knownVersion != null && knownVersion.equals(homeVersion)) {
            return null;
        }
        // Tree reads through the Home API, the same source as listLayer:
        // one visibility rule (Python denylist + sync scope) for the
        // panel, and no local-disk scan that breaks once Java and the
        // Home node are separate machines. The Java-side filter below
        // is defense in depth so a denied/skip entry can never mint a
        // preview ticket even against an older Python.
        int maxEntries = limit == null ? 2000
                : Math.max(1, Math.min(limit, 5000));
        HomeFileClient.HomeTree tree = homeFileClient.tree(
                userId, path == null ? "" : path, "", maxDepth, maxEntries,
                null);
        if (tree == null) {
            return null;
        }
        List<WorkspaceFileEntry> entries = tree.entries().stream()
                .filter(entry -> includeDirectories || !entry.isDir())
                .filter(entry -> isPanelVisible(entry.path(), path))
                .map(entry -> toEntry(userId, sessionId, entry))
                .toList();
        return new WorkspaceFileTree(entries, tree.truncated(),
                entries.size(), tree.homeVersion());
    }

    /**
     * Home 版本探针（阶段5）：只问版本号变没变，Python 侧一次
     * seq 索引查询（stat 响应带 homeVersion）。面板开着时前端
     * 每 3~5 秒探一次，关面板/空闲停探针。
     */
    public long homeVersion(String userId, String sessionId) {
        conversationSessionAuthorizationService.ensureExistingSessionAccessible(userId, sessionId);
        Long version = currentHomeVersion(userId);
        if (version == null) {
            throw new IllegalStateException("Home file service unavailable");
        }
        return version;
    }

    /**
     * 懒加载一层（阶段5追加）：面板只拉当前展开目录的一层子项，
     * 复用 Home API list 语义（黑名单目录不展示、目录带
     * hasChildren/childCount、cursor 分页）。带 knownVersion 且
     * 未变、且非翻页时返回 null（调用方回 304，复用已缓存层）；
     * 探针发现全局版本变化后前端只重拉已展开层，未展开不拉。
     */
    public WorkspaceFileLayer listLayer(String userId,
                                        String sessionId,
                                        String path,
                                        String cursor,
                                        Integer limit,
                                        Long knownVersion) {
        conversationSessionAuthorizationService.ensureExistingSessionAccessible(userId, sessionId);
        if (homeFileClient == null || !homeFileClient.isAvailable()) {
            throw new IllegalStateException("Home file service unavailable");
        }
        if (knownVersion != null && !StringUtils.hasText(cursor)
                && knownVersion.equals(currentHomeVersion(userId))) {
            return null;
        }
        int pageSize = limit == null ? 500 : Math.max(1, Math.min(limit, 500));
        // path 是 Home 相对逻辑路径，cwd 传空串表示从 Home 根解析。
        HomeFileClient.HomeList list = homeFileClient.list(
                userId, path == null ? "" : path, "", cursor, pageSize);
        List<WorkspaceFileEntry> entries = list.entries().stream()
                .filter(entry -> isPanelVisible(entry.path(), path))
                .map(entry -> toEntry(userId, sessionId, entry))
                .toList();
        return new WorkspaceFileLayer(list.path(), entries, list.nextCursor(),
                list.nextCursor() != null, list.homeVersion());
    }

    private WorkspaceFileEntry toEntry(String userId, String sessionId,
                                       HomeFileClient.Entry entry) {
        String contentUrl = entry.isDir()
                ? null
                : previewUrl(userId, sessionId, entry.path(),
                        entry.version() == null ? null : String.valueOf(entry.version()));
        return WorkspaceFileEntry.builder()
                .relativePath(entry.path())
                .name(entry.name())
                .directory(entry.isDir())
                .size(entry.size() == null ? 0 : entry.size())
                .modifiedAt(entry.mtimeMs() == null ? 0 : entry.mtimeMs())
                .version(entry.version() == null ? null : String.valueOf(entry.version()))
                .contentType(null)
                .previewUrl(contentUrl)
                .downloadUrl(contentUrl == null ? null : contentUrl + "&download=1")
                .hasChildren(entry.hasChildren())
                .childCount(entry.childCount())
                .build();
    }

    /** Home 服务不可用时返回 null：树照常拉（无版本基线），探针如实报错。 */
    /** Delegates to the shared panel visibility rule (denylist + sync scope). */
    static boolean isPanelVisible(String homePath, String basePath) {
        return org.wwz.ai.domain.agent.runtime.tool.workspace
                .WorkspacePanelVisibility.isVisible(homePath, basePath);
    }

    private Long currentHomeVersion(String userId) {
        if (homeFileClient == null || !homeFileClient.isAvailable()) {
            return null;
        }
        return homeFileClient.stat(userId, "", null).homeVersion();
    }

    public WorkspaceFileEntry stat(String userId, String sessionId, String path) {
        conversationSessionAuthorizationService.ensureExistingSessionAccessible(userId, sessionId);
        if (org.wwz.ai.domain.agent.runtime.tool.workspace
                .WorkspacePanelVisibility.isDenied(path)) {
            throw new org.wwz.ai.domain.agent.runtime.tool.workspace
                    .WorkspaceFileAccessDeniedException("path is denied");
        }
        return toEntry(userId, sessionId, provider(sessionId).stat(workspaceContext.ref(sessionId), path));
    }

    /**
     * 返回工作区里的真实文件内容。
     *
     * <p>内容入口只认 preview 票据（阶段3），通过后 302 到
     * Python 签名 URL 直连读取，文件字节不经 Java。</p>
     */
    public WorkspaceFileContent openContent(String sessionId, String path) {
        WorkspaceContent content = provider(sessionId).open(workspaceContext.ref(sessionId), path);
        return new WorkspaceFileContent(content);
    }

    private WorkspaceProvider provider(String sessionId) {
        WorkspaceRef ref = workspaceContext.ref(sessionId);
        return workspaceProviderRegistry.resolve(ref.providerId());
    }

    private WorkspaceFileEntry toEntry(String userId, String sessionId, WorkspaceEntry entry) {
        String contentUrl = entry.directory()
                ? null
                : previewUrl(userId, sessionId, entry.relativePath(), entry.version());
        return WorkspaceFileEntry.builder()
                .relativePath(entry.relativePath())
                .name(entry.name())
                .directory(entry.directory())
                .size(entry.size())
                .modifiedAt(entry.modifiedAt())
                .version(entry.version())
                .contentType(entry.contentType())
                .previewUrl(contentUrl)
                .downloadUrl(contentUrl == null ? null : contentUrl + "&download=1")
                .build();
    }

    /**
     * Data-carried preview URL must reach Python directly: a browser fetch
     * that starts cross-origin (API origin) and then 302-redirects to the
     * Python origin gets its Origin tainted to an opaque value, Python's
     * CORS whitelist then returns no ACAO and Markdown/text previews fail
     * with "Failed to fetch" even though curl sees 200. Signed direct URL
     * (stage 3 contract) avoids the redirect hop; content endpoint remains
     * only for bare relative-path references resolved same-origin.
     */
    private String previewUrl(String userId, String sessionId,
                              String homePath, String version) {
        if (transferService != null) {
            return transferService.signedPreviewUrl(userId, homePath, version);
        }
        return buildContentUrl(sessionId, homePath, version);
    }

    private static String buildContentUrl(String sessionId, String relativePath, String version) {
        return "/api/agent/workspace/" + encodePathSegment(sessionId) + "/content?path="
                + encodeQueryValue(relativePath)
                + (StringUtils.hasText(version)
                ? "&v=" + encodeQueryValue(version)
                : "");
    }

    private static String encodePathSegment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String encodeQueryValue(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    @lombok.Data
    @lombok.Builder
    public static class WorkspaceFileEntry {
        private String relativePath;
        private String name;
        private boolean directory;
        private long size;
        private long modifiedAt;
        private String version;
        private String contentType;
        private String previewUrl;
        private String downloadUrl;
        /** 目录可见子项提示（懒加载一层才有；文件/未知为 null）。 */
        private Boolean hasChildren;
        private Integer childCount;
    }

    /** 懒加载一层结果：nextCursor 非空即本层被截断、可继续翻页。 */
    public record WorkspaceFileLayer(String path,
                                     List<WorkspaceFileEntry> files,
                                     String nextCursor,
                                     boolean truncated,
                                     long homeVersion) {
    }

    @lombok.Data
    @lombok.Builder
    public static class WorkspaceFileTree {
        private List<WorkspaceFileEntry> files;
        private boolean truncated;
        private int total;
        /** Home 总版本号（探针基线）；Home 服务不可用时为 null。 */
        private Long homeVersion;
    }

    public record WorkspaceFileContent(WorkspaceContent content) {
    }
}
