package org.wwz.ai.application.agent.file;

import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceStore;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 工作区文件读取面：左侧文件树、单文件 stat、文件内容预览。
 *
 * <p>存储实现由 {@link WorkspaceStore} 决定：本地磁盘、远端沙箱或对象存储都可以替换，
 * 这一层只负责会话授权，并把存储事实映射成带内容 URL 的响应。</p>
 */
@Service
@RequiredArgsConstructor
public class WorkspaceFileApplicationService {

    private final ConversationSessionAuthorizationService conversationSessionAuthorizationService;
    private final WorkspaceStore workspaceStore;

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
        WorkspaceStore.WorkspaceTree tree = workspaceStore.list(
                sessionId, path, limit, maxDepth, includeDirectories);
        List<WorkspaceFileEntry> entries = tree.files().stream()
                .map(entry -> toEntry(sessionId, entry))
                .toList();
        return new WorkspaceFileTree(entries, tree.truncated(), tree.total());
    }

    public WorkspaceFileEntry stat(String userId, String sessionId, String path) {
        conversationSessionAuthorizationService.ensureExistingSessionAccessible(userId, sessionId);
        return toEntry(sessionId, workspaceStore.stat(sessionId, path));
    }

    /**
     * 返回工作区里的真实文件内容。
     *
     * <p>内容 URL 不带 token：拿到 sessionId + 精确相对路径即可读取，方便 iframe /
     * img / 外部分享直接打开。具体是本地流式返回还是远端代理，由 {@link WorkspaceStore}
     * 的实现决定。</p>
     */
    public WorkspaceFileContent openContent(String sessionId, String path) {
        WorkspaceStore.WorkspaceContent content = workspaceStore.open(sessionId, path);
        return new WorkspaceFileContent(
                content.fileName(),
                content.size(),
                content.contentType(),
                content.version(),
                content.resource()
        );
    }

    private WorkspaceFileEntry toEntry(String sessionId, WorkspaceStore.WorkspaceEntry entry) {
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

    public record WorkspaceFileContent(
            String fileName,
            long size,
            String contentType,
            String version,
            Resource resource
    ) {
    }
}
