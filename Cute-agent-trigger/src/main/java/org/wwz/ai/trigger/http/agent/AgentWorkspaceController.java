package org.wwz.ai.trigger.http.agent;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.core.io.InputStreamResource;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.application.agent.file.WorkspaceArchiveApplicationService;
import org.wwz.ai.application.agent.file.WorkspaceFileApplicationService;
import org.wwz.ai.application.agent.authorization.SessionOwnershipDeniedException;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceFileAccessDeniedException;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceFileMissingException;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContent;
import org.wwz.ai.types.agent.user.UserRequestContext;
import org.wwz.ai.types.enums.ResponseCode;

import jakarta.servlet.http.HttpServletResponse;

import jakarta.annotation.Resource;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 会话工作区文件面：面板树、stat、内容与整包 zip。
 *
 * <p>路径口径（阶段2子段C）：所有 {@code path} 参数与响应
 * {@code relativePath} 都是 homePath——相对用户 Home 的逻辑 POSIX 路径
 * （如 {@code workspace/reports/a.md}），不是 cwd 相对、也不是宿主机
 * 绝对路径。{@code sessionId} 只作归属定位（查 owner 的 Home），
 * 同一用户跨会话文件用同一 homePath 即可达；签名 URL 阶段3/5 再引入。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/agent/workspace")
public class AgentWorkspaceController {

    @Resource
    private WorkspaceArchiveApplicationService workspaceArchiveApplicationService;

    @Resource
    private WorkspaceFileApplicationService workspaceFileApplicationService;

    @Resource
    private org.wwz.ai.application.agent.file.HomeFileTransferApplicationService transferService;

    /**
     * 拉取式面板树（阶段5）：带 knownVersion 且未变回 304（ETag 即
     * homeVersion），不重拉树；变了回整层目录 + 最新 homeVersion。
     */
    @GetMapping("/files/tree")
    public ResponseEntity<Response<WorkspaceFileTreeRespVO>> tree(
            @RequestParam("sessionId") String sessionId,
            @RequestParam(name = "path", required = false) String path,
            @RequestParam(name = "limit", required = false) Integer limit,
            @RequestParam(name = "maxDepth", required = false) Integer maxDepth,
            @RequestParam(name = "includeDirectories", required = false,
                    defaultValue = "false") boolean includeDirectories,
            @RequestParam(name = "knownVersion", required = false) Long knownVersion) {
        try {
            WorkspaceFileApplicationService.WorkspaceFileTree tree =
                    workspaceFileApplicationService.listTree(
                            UserRequestContext.requireUserId(),
                            sessionId,
                            path,
                            limit,
                            maxDepth,
                            includeDirectories,
                            knownVersion);
            if (tree == null) {
                return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                        .header(HttpHeaders.ETAG, "\"" + knownVersion + "\"")
                        .header(HttpHeaders.CACHE_CONTROL, "private, no-cache")
                        .build();
            }
            ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                    .header(HttpHeaders.CACHE_CONTROL, "private, no-cache");
            if (tree.getHomeVersion() != null) {
                builder.header(HttpHeaders.ETAG, "\"" + tree.getHomeVersion() + "\"");
            }
            return builder.body(Response.<WorkspaceFileTreeRespVO>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(WorkspaceFileTreeRespVO.builder()
                            .files(tree.getFiles().stream().map(this::toFileRespVO).toList())
                            .truncated(tree.isTruncated())
                            .total(tree.getTotal())
                            .homeVersion(tree.getHomeVersion())
                            .build())
                    .build());
        } catch (WorkspaceFileMissingException e) {
            return ResponseEntity.ok(Response.<WorkspaceFileTreeRespVO>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info("文件或目录不存在")
                    .build());
        } catch (Exception e) {
            log.warn("workspace tree failed sessionId={}: {}", sessionId, e.getMessage());
            return ResponseEntity.ok(Response.<WorkspaceFileTreeRespVO>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(e.getMessage())
                    .build());
        }
    }

    /**
     * 懒加载一层（阶段5追加）：只回 path 目录的一层子项（目录带
     * hasChildren/childCount、黑名单不展示、cursor 分页截断）；
     * 带 knownVersion 未变回 304，前端复用已缓存层不重拉。
     */
    @GetMapping("/files/list")
    public ResponseEntity<Response<WorkspaceFileLayerRespVO>> listLayer(
            @RequestParam("sessionId") String sessionId,
            @RequestParam(name = "path", required = false) String path,
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "limit", required = false) Integer limit,
            @RequestParam(name = "knownVersion", required = false) Long knownVersion) {
        try {
            WorkspaceFileApplicationService.WorkspaceFileLayer layer =
                    workspaceFileApplicationService.listLayer(
                            UserRequestContext.requireUserId(),
                            sessionId, path, cursor, limit, knownVersion);
            if (layer == null) {
                return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                        .header(HttpHeaders.ETAG, "\"" + knownVersion + "\"")
                        .header(HttpHeaders.CACHE_CONTROL, "private, no-cache")
                        .build();
            }
            return ResponseEntity.ok()
                    .header(HttpHeaders.ETAG, "\"" + layer.homeVersion() + "\"")
                    .header(HttpHeaders.CACHE_CONTROL, "private, no-cache")
                    .body(Response.<WorkspaceFileLayerRespVO>builder()
                            .code(ResponseCode.SUCCESS.getCode())
                            .info(ResponseCode.SUCCESS.getInfo())
                            .data(WorkspaceFileLayerRespVO.builder()
                                    .path(layer.path())
                                    .files(layer.files().stream()
                                            .map(this::toFileRespVO).toList())
                                    .nextCursor(layer.nextCursor())
                                    .truncated(layer.truncated())
                                    .homeVersion(layer.homeVersion())
                                    .build())
                            .build());
        } catch (Exception e) {
            log.warn("workspace list layer failed sessionId={} path={}: {}",
                    sessionId, path, e.getMessage());
            return ResponseEntity.ok(Response.<WorkspaceFileLayerRespVO>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(e.getMessage())
                    .build());
        }
    }

    /**
     * Home 版本探针（阶段5）：面板开着时前端每 3~5 秒带 knownVersion
     * 探一次，未变 304、变了回最新 homeVersion 触发重拉树。
     * 版本号汇总所有会话/子 Agent 的写入，不靠任何 Agent 的流。
     */
    @GetMapping("/home-version")
    public ResponseEntity<Response<java.util.Map<String, Long>>> homeVersion(
            @RequestParam("sessionId") String sessionId,
            @RequestParam(name = "knownVersion", required = false) Long knownVersion) {
        try {
            long version = workspaceFileApplicationService.homeVersion(
                    UserRequestContext.requireUserId(), sessionId);
            if (knownVersion != null && knownVersion == version) {
                return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                        .header(HttpHeaders.ETAG, "\"" + version + "\"")
                        .header(HttpHeaders.CACHE_CONTROL, "private, no-cache")
                        .build();
            }
            return ResponseEntity.ok()
                    .header(HttpHeaders.ETAG, "\"" + version + "\"")
                    .header(HttpHeaders.CACHE_CONTROL, "private, no-cache")
                    .body(Response.<java.util.Map<String, Long>>builder()
                            .code(ResponseCode.SUCCESS.getCode())
                            .info(ResponseCode.SUCCESS.getInfo())
                            .data(java.util.Map.of("homeVersion", version))
                            .build());
        } catch (Exception e) {
            log.warn("workspace home-version probe failed sessionId={}: {}",
                    sessionId, e.getMessage());
            return ResponseEntity.ok(Response.<java.util.Map<String, Long>>builder()
                    .code(ResponseCode.UN_ERROR.getCode()).info(e.getMessage()).build());
        }
    }

    /** 当前会话 cwd（相对 Home 逻辑路径）。 */
    @GetMapping("/cwd")
    public Response<java.util.Map<String, String>> cwd(
            @RequestParam("sessionId") String sessionId) {
        try {
            String cwd = workspaceFileApplicationService.getCwd(
                    UserRequestContext.requireUserId(), sessionId);
            return Response.<java.util.Map<String, String>>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(java.util.Map.of("sessionId", sessionId, "cwd", cwd))
                    .build();
        } catch (Exception e) {
            log.warn("workspace cwd get failed sessionId={}: {}", sessionId, e.getMessage());
            return Response.<java.util.Map<String, String>>builder()
                    .code(ResponseCode.UN_ERROR.getCode()).info(e.getMessage()).build();
        }
    }

    /** 手动切换会话 cwd（进入项目）：cwd 为 Home 相对逻辑路径。 */
    @PatchMapping("/cwd")
    public Response<java.util.Map<String, String>> changeCwd(
            @RequestParam("sessionId") String sessionId,
            @RequestParam("cwd") String cwd) {
        try {
            String target = workspaceFileApplicationService.changeCwd(
                    UserRequestContext.requireUserId(), sessionId, cwd);
            return Response.<java.util.Map<String, String>>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(java.util.Map.of("sessionId", sessionId, "cwd", target))
                    .build();
        } catch (Exception e) {
            log.warn("workspace cwd change failed sessionId={} cwd={}: {}",
                    sessionId, cwd, e.getMessage());
            return Response.<java.util.Map<String, String>>builder()
                    .code(ResponseCode.UN_ERROR.getCode()).info(e.getMessage()).build();
        }
    }

    @GetMapping("/files/stat")
    public Response<WorkspaceFileRespVO> stat(
            @RequestParam("sessionId") String sessionId,
            @RequestParam("path") String path) {
        try {
            return Response.<WorkspaceFileRespVO>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(toFileRespVO(workspaceFileApplicationService.stat(
                            UserRequestContext.requireUserId(), sessionId, path)))
                    .build();
        } catch (WorkspaceFileMissingException e) {
            return Response.<WorkspaceFileRespVO>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info("文件不存在")
                    .build();
        } catch (Exception e) {
            log.warn("workspace stat failed sessionId={} path={}: {}", sessionId, path, e.getMessage());
            return Response.<WorkspaceFileRespVO>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(e.getMessage())
                    .build();
        }
    }

    /**
     * 签名预览入口（阶段3）：旧 sessionId 公开 URL 已下线。
     * 前端相对路径补前缀指向这里（homePreviewUrl 唯一前缀契约）：
     * 带 preview 票据或登录态才放行，302 到 Python 签名 URL 直连读取，
     * 文件字节不经 Java；无票无登录直接 401。
     */
    @GetMapping("/{sessionId}/content")
    public ResponseEntity<org.springframework.core.io.Resource> content(
            @PathVariable("sessionId") String sessionId,
            @RequestParam("path") String path,
            @RequestParam(name = "download", required = false) Boolean download,
            @RequestParam(name = "v", required = false) String version,
            @RequestParam(name = "rev", required = false) String revision,
            @RequestHeader(name = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch,
            @RequestParam(name = "ticket", required = false) String ticket) {
        if (StringUtils.hasText(ticket)) {
            return redirectTo(transferService.previewUrlWithTicket(ticket));
        }
        String userId = UserRequestContext.currentUserId();
        if (!StringUtils.hasText(userId)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        try {
            workspaceFileApplicationService.stat(userId, sessionId, path);
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        return redirectTo(transferService.signedPreviewUrl(userId, path, version));
    }

    public ResponseEntity<org.springframework.core.io.Resource> content(
            String sessionId,
            String path,
            Boolean download,
            String version,
            String ifNoneMatch) {
        return contentInternal(sessionId, path, download, version, null, ifNoneMatch);
    }

    private ResponseEntity<org.springframework.core.io.Resource> contentInternal(
            String sessionId,
            String path,
            Boolean download,
            String version,
            String revision,
            String ifNoneMatch) {
        try {
            WorkspaceFileApplicationService.WorkspaceFileContent content =
                    workspaceFileApplicationService.openContent(sessionId, path);
            WorkspaceContent payload = content.content();
            if (payload instanceof WorkspaceContent.RedirectContent redirect) {
                return redirectTo(redirect.location());
            }
            if (payload instanceof WorkspaceContent.SignedUrlContent signedUrl) {
                return redirectTo(signedUrl.url());
            }
            WorkspaceContent.StreamContent stream = (WorkspaceContent.StreamContent) payload;
            String currentVersion = stream.version();
            String etag = "\"" + currentVersion + "\"";
            String encoded = URLEncoder.encode(stream.fileName(), StandardCharsets.UTF_8)
                    .replace("+", "%20");
            String disposition = (Boolean.TRUE.equals(download) ? "attachment" : "inline")
                    + "; filename*=UTF-8''" + encoded;

            boolean versionMatches = StringUtils.hasText(version)
                    && version.equals(currentVersion);
            boolean forcedRevision = StringUtils.hasText(revision);
            String cacheControl = versionMatches && !forcedRevision
                    ? "private, max-age=31536000, immutable"
                    : "private, no-cache";

            if (!forcedRevision && matchesEtag(ifNoneMatch, etag)) {
                return ResponseEntity.status(304)
                        .header(HttpHeaders.CACHE_CONTROL, cacheControl)
                        .header(HttpHeaders.ETAG, etag)
                        .header("X-Workspace-Version", currentVersion)
                        .build();
            }

            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, disposition)
                    .header(HttpHeaders.CACHE_CONTROL, cacheControl)
                    .header(HttpHeaders.ETAG, etag)
                    .header("X-Workspace-Version", currentVersion)
                    .contentLength(stream.size())
                    .contentType(parseMediaType(stream.contentType()))
                    .body(new InputStreamResource(stream.opener().open()));
        } catch (WorkspaceFileAccessDeniedException e) {
            return ResponseEntity.status(403).build();
        } catch (WorkspaceFileMissingException e) {
            return ResponseEntity.notFound().build();
        } catch (Exception e) {
            log.warn("workspace content failed sessionId={} path={}: {}", sessionId, path, e.getMessage());
            return ResponseEntity.internalServerError().build();
        }
    }

    private static ResponseEntity<org.springframework.core.io.Resource> redirectTo(String location) {
        return ResponseEntity.status(HttpStatus.FOUND)
                .header(HttpHeaders.CACHE_CONTROL, "private, no-cache")
                .header(HttpHeaders.LOCATION, location)
                .build();
    }

    @GetMapping("/{sessionId}/archive")
    public void downloadArchive(@PathVariable("sessionId") String sessionId,
                                HttpServletResponse response) {
        if (!StringUtils.hasText(sessionId)) {
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            return;
        }
        String safeName = sessionId.replaceAll("[\\\\/:*?\"<>|]", "_");
        String encoded = URLEncoder.encode("workspace-" + safeName + ".zip", StandardCharsets.UTF_8)
                .replace("+", "%20");
        response.setContentType("application/zip");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"workspace.zip\"; filename*=UTF-8''" + encoded);
        try {
            workspaceArchiveApplicationService.writeArchive(
                    UserRequestContext.requireUserId(),
                    sessionId,
                    response.getOutputStream());
            response.flushBuffer();
        } catch (SessionOwnershipDeniedException e) {
            log.warn("workspace archive denied sessionId={}", sessionId);
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        } catch (IllegalArgumentException e) {
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
        } catch (IllegalStateException e) {
            log.warn("workspace archive unavailable sessionId={}: {}", sessionId, e.getMessage());
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        } catch (Exception e) {
            log.error("workspace archive failed sessionId={}", sessionId, e);
            if (!response.isCommitted()) {
                response.setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
            }
        }
    }

    private WorkspaceFileRespVO toFileRespVO(WorkspaceFileApplicationService.WorkspaceFileEntry entry) {
        return WorkspaceFileRespVO.builder()
                .relativePath(entry.getRelativePath())
                .name(entry.getName())
                .directory(entry.isDirectory())
                .size(entry.getSize())
                .modifiedAt(entry.getModifiedAt())
                .version(entry.getVersion())
                .contentType(entry.getContentType())
                .previewUrl(entry.getPreviewUrl())
                .downloadUrl(entry.getDownloadUrl())
                .hasChildren(entry.getHasChildren())
                .childCount(entry.getChildCount())
                .build();
    }

    private static boolean matchesEtag(String ifNoneMatch, String etag) {
        if (!StringUtils.hasText(ifNoneMatch)) {
            return false;
        }
        String normalized = ifNoneMatch.trim();
        if ("*".equals(normalized)) {
            return true;
        }
        for (String candidate : normalized.split(",")) {
            String value = candidate.trim();
            if (value.startsWith("W/")) {
                value = value.substring(2).trim();
            }
            if (etag.equals(value)) {
                return true;
            }
        }
        return false;
    }

    private static MediaType parseMediaType(String contentType) {
        try {
            return MediaType.parseMediaType(contentType);
        } catch (Exception e) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }

    @lombok.Data
    @lombok.Builder
    public static class WorkspaceFileRespVO {
        private String relativePath;
        private String name;
        private boolean directory;
        private long size;
        private long modifiedAt;
        private String version;
        private String contentType;
        private String previewUrl;
        private String downloadUrl;
        private Boolean hasChildren;
        private Integer childCount;
    }

    @lombok.Data
    @lombok.Builder
    public static class WorkspaceFileLayerRespVO {
        private String path;
        private List<WorkspaceFileRespVO> files;
        private String nextCursor;
        private boolean truncated;
        private Long homeVersion;
    }

    @lombok.Data
    @lombok.Builder
    public static class WorkspaceFileTreeRespVO {
        private List<WorkspaceFileRespVO> files;
        private boolean truncated;
        private int total;
        private Long homeVersion;
    }
}
