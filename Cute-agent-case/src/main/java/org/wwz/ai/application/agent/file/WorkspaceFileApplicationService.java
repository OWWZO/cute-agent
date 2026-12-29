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

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setHomeFileClient(HomeFileClient homeFileClient) {
        this.homeFileClient = homeFileClient;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setWorkspaceService(WorkspaceService workspaceService) {
        this.workspaceService = workspaceService;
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
        conversationSessionAuthorizationService.ensureExistingSessionAccessible(userId, sessionId);
        WorkspaceRef ref = workspaceContext.ref(sessionId);
        WorkspaceTree tree = provider(sessionId).list(
                ref, path, limit, maxDepth, includeDirectories);
        List<WorkspaceFileEntry> entries = tree.files().stream()
                .map(entry -> toEntry(sessionId, entry))
                .toList();
        return new WorkspaceFileTree(entries, tree.truncated(), tree.total());
    }

    public WorkspaceFileEntry stat(String userId, String sessionId, String path) {
        conversationSessionAuthorizationService.ensureExistingSessionAccessible(userId, sessionId);
        return toEntry(sessionId, provider(sessionId).stat(workspaceContext.ref(sessionId), path));
    }

    /**
     * 返回工作区里的真实文件内容。
     *
     * <p>内容 URL 不带 token：拿到 sessionId + 精确相对路径即可读取，方便 iframe /
     * img / 外部分享直接打开。具体是本地流式返回还是远端代理，由 {@link WorkspaceProvider}
     * 的实现决定。</p>
     */
    public WorkspaceFileContent openContent(String sessionId, String path) {
        WorkspaceContent content = provider(sessionId).open(workspaceContext.ref(sessionId), path);
        return new WorkspaceFileContent(content);
    }

    private WorkspaceProvider provider(String sessionId) {
        WorkspaceRef ref = workspaceContext.ref(sessionId);
        return workspaceProviderRegistry.resolve(ref.providerId());
    }

    private WorkspaceFileEntry toEntry(String sessionId, WorkspaceEntry entry) {
        String contentUrl = entry.directory()
                ? null
                : buildContentUrl(sessionId, entry.relativePath(), entry.version());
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
    }

    @lombok.Data
    @lombok.Builder
    public static class WorkspaceFileTree {
        private List<WorkspaceFileEntry> files;
        private boolean truncated;
        private int total;
    }

    public record WorkspaceFileContent(WorkspaceContent content) {
    }
}
