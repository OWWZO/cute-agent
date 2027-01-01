package org.wwz.ai.domain.agent.runtime.tool.workspace;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.adapter.port.FileArtifactPort;
import org.wwz.ai.domain.agent.runtime.artifact.WorkspaceRelativePath;
import org.wwz.ai.domain.agent.runtime.command.AgentExecutionFile;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;

import java.io.InputStream;
import java.io.PushbackInputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * 将会话上传附件物化到 Home 的 workspace 目录，使 agent 能通过 workspace_* 工具读取。
 * 失败只记日志，不阻断主链路。
 * <p>
 * 第二批起附件下载流直传 Python 落 Home（cwd + 原相对路径，
 * 如 workspace/uploads/...），Java 不写临时文件、不整包进内存、
 * 不直写 Home 物理目录。必须按二进制流转发：xlsx/pdf/图片等
 * 不能用 UTF-8 文本读写，否则 ZIP 包会损坏。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WorkspaceSessionFileMaterializer {

    private static final long READ_TIMEOUT_SECONDS = 60L;
    private static final int MAX_FILE_BYTES = 32 * 1024 * 1024;

    private final WorkspaceService workspaceService;
    private final FileArtifactPort fileArtifactPort;

    public List<MaterializedSessionFile> materialize(AgentContext agentContext,
                                                     List<AgentExecutionFile> sessionFiles) {
        List<AgentExecutionFile> files = sessionFiles == null
                ? List.of()
                : sessionFiles.stream().filter(Objects::nonNull).toList();
        List<MaterializedSessionFile> reports = new ArrayList<>(files.size());
        if (files.isEmpty()) {
            return reports;
        }
        if (agentContext == null) {
            return workspaceUnavailable(files, "missing_context");
        }
        if (!workspaceService.isEnabled()) {
            return workspaceUnavailable(files, "workspace_disabled");
        }
        var homeFileClient = workspaceService.getHomeFileClient();
        if (!WorkspaceService.isValidOwnerId(agentContext.getUserId())
                || homeFileClient == null || !homeFileClient.isAvailable()) {
            return workspaceUnavailable(files, "home_unavailable");
        }
        String cwd = WorkspaceService.normalizeCwd(agentContext.getCwd());
        String cwdRel = cwd == null ? WorkspacePaths.DEFAULT_CWD : cwd;

        Set<String> usedPaths = new HashSet<>();
        for (AgentExecutionFile sessionFile : files) {
            String displayName = resolveDisplayName(sessionFile);
            PathResolution pathResolution = resolveSafeRelativePath(agentContext, sessionFile, usedPaths);
            if (pathResolution.relativePath() == null) {
                reports.add(failed(sessionFile, pathResolution.failureStatus(), pathResolution.reason()));
                continue;
            }
            String relativePath = pathResolution.relativePath();
            String sourceUrl = firstNonBlank(
                    sessionFile.getOssUrl(),
                    sessionFile.getOriginOssUrl(),
                    sessionFile.getDomainUrl(),
                    sessionFile.getOriginDomainUrl(),
                    sessionFile.getOriginFileUrl()
            );
            if (StringUtils.isBlank(sourceUrl)) {
                log.info("{} skip materialize without url, relativePath={}",
                        agentContext.getRequestId(), relativePath);
                reports.add(failed(sessionFile, MaterializedSessionFile.Status.NO_SOURCE_URL,
                        "missing_source_url"));
                continue;
            }
            Long declaredSize = sessionFile.getFileSize() == null
                    ? null
                    : sessionFile.getFileSize().longValue();
            if (declaredSize != null && declaredSize > MAX_FILE_BYTES) {
                log.warn("{} materialize skip oversized file, relativePath={}, size={}",
                        agentContext.getRequestId(), relativePath, declaredSize);
                reports.add(report(sessionFile, displayName, null, resolveMimeType(sessionFile),
                        declaredSize, MaterializedSessionFile.Status.OVERSIZED, "file_too_large"));
                continue;
            }
            String homePath = cwdRel + "/" + relativePath;
            long materializedSize;
            InputStream download;
            try {
                // 始终二进制下载流，避免 xlsx/pdf/png 被当文本 UTF-8 转码损坏；
                // relativePath 是逻辑身份，目录层级必须保留，否则 HTML/CSS 相对引用会失效。
                download = fileArtifactPort.openStream(
                        sourceUrl, READ_TIMEOUT_SECONDS, MAX_FILE_BYTES);
            } catch (Exception e) {
                boolean oversized = e.getMessage() != null
                        && e.getMessage().contains("exceeds limit");
                log.warn("{} materialize session file {} failed, relativePath={}",
                        agentContext.getRequestId(),
                        oversized ? "oversized" : "download", relativePath, e);
                reports.add(report(sessionFile, displayName, null, resolveMimeType(sessionFile),
                        declaredSize,
                        oversized ? MaterializedSessionFile.Status.OVERSIZED
                                : MaterializedSessionFile.Status.DOWNLOAD_FAILED,
                        oversized ? "file_too_large" : "download_failed"));
                continue;
            }
            try (PushbackInputStream content = new PushbackInputStream(download, 1)) {
                int first = content.read();
                if (first == -1) {
                    log.warn("{} materialize empty content, relativePath={}",
                            agentContext.getRequestId(), relativePath);
                    reports.add(report(sessionFile, displayName, null, resolveMimeType(sessionFile),
                            declaredSize, MaterializedSessionFile.Status.EMPTY_CONTENT,
                            "empty_content"));
                    continue;
                }
                content.unread(first);
                // captureId 每次唯一：同路径重物化必须覆盖新内容，
                // 不能被 Python 幂等重放吞掉。附件已有上传侧 runtime_resources，
                // 这里只落 Home 记账，不再重复登记产物记录。
                var artifact = homeFileClient.registerArtifactStream(
                        agentContext.getUserId(), homePath, content,
                        "materialize:" + java.util.UUID.randomUUID() + ":" + homePath,
                        agentContext.getSessionId(), MAX_FILE_BYTES, false);
                materializedSize = artifact.size() == null ? 0L : artifact.size();
            } catch (Exception writeFailure) {
                boolean oversized = writeFailure instanceof
                        org.wwz.ai.domain.agent.adapter.port.HomeClientException home
                        && "HOME_UPLOAD_TOO_LARGE".equals(home.getErrorCode())
                        || writeFailure.getMessage() != null
                        && writeFailure.getMessage().contains("exceeds limit");
                log.warn("{} write session file failed, relativePath={}",
                        agentContext.getRequestId(), relativePath, writeFailure);
                reports.add(report(sessionFile, displayName, null, resolveMimeType(sessionFile),
                        declaredSize,
                        oversized ? MaterializedSessionFile.Status.OVERSIZED
                                : MaterializedSessionFile.Status.WRITE_FAILED,
                        oversized ? "file_too_large" : "write_failed"));
                continue;
            }

            usedPaths.add(relativePath.toLowerCase(Locale.ROOT));
            reports.add(report(sessionFile, displayName, relativePath, resolveMimeType(sessionFile),
                    materializedSize, MaterializedSessionFile.Status.READY, null));
            log.info("{} materialize session file ok, relativePath={}, homePath={}, bytes={}",
                    agentContext.getRequestId(), relativePath, homePath, materializedSize);
        }

        return reports;
    }

    private PathResolution resolveSafeRelativePath(AgentContext agentContext,
                                                   AgentExecutionFile sessionFile,
                                                   Set<String> usedPaths) {
        String explicitRelativePath = StringUtils.trimToNull(sessionFile.getRelativePath());
        if (explicitRelativePath == null) {
            log.warn("{} reject attachment without relativePath, slot={}",
                    agentContext.getRequestId(), sessionFile.getSlot());
            return invalidPath("missing_relative_path");
        }
        String normalized = normalizeRelativePath(explicitRelativePath);
        if (normalized == null) {
            log.warn("{} reject invalid relativePath={}",
                    agentContext.getRequestId(), explicitRelativePath);
            return invalidPath("invalid_relative_path");
        }
        return claimMaterializePath(agentContext, normalized, usedPaths);
    }

    private PathResolution claimMaterializePath(AgentContext agentContext,
                                                String relativePath,
                                                Set<String> usedPaths) {
        String candidate = relativePath;
        int suffix = 2;
        while (usedPaths.contains(candidate.toLowerCase(Locale.ROOT))) {
            candidate = appendStableSuffix(relativePath, suffix);
            suffix++;
        }
        if (!candidate.equals(relativePath)) {
            log.warn("{} duplicate relativePath in one materialize batch, renamed={}",
                    agentContext.getRequestId(), candidate);
        }
        return new PathResolution(candidate, null, null);
    }

    private String appendStableSuffix(String relativePath, int suffix) {
        int slash = relativePath.lastIndexOf('/');
        int dot = relativePath.lastIndexOf('.');
        int insertAt = dot > slash + 1 ? dot : relativePath.length();
        return relativePath.substring(0, insertAt)
                + "-" + suffix
                + relativePath.substring(insertAt);
    }

    private PathResolution invalidPath(String reason) {
        return new PathResolution(null, MaterializedSessionFile.Status.INVALID_PATH, reason);
    }

    private List<MaterializedSessionFile> workspaceUnavailable(List<AgentExecutionFile> files,
                                                               String reason) {
        List<MaterializedSessionFile> reports = new ArrayList<>(files.size());
        for (AgentExecutionFile file : files) {
            reports.add(failed(file,
                    MaterializedSessionFile.Status.WORKSPACE_UNAVAILABLE, reason));
        }
        return reports;
    }

    private MaterializedSessionFile failed(AgentExecutionFile file,
                                           MaterializedSessionFile.Status status,
                                           String reason) {
        return report(file, resolveDisplayName(file), null, resolveMimeType(file),
                file.getFileSize() == null ? null : file.getFileSize().longValue(),
                status, reason);
    }

    private MaterializedSessionFile report(AgentExecutionFile file,
                                           String displayName,
                                           String relativePath,
                                           String mimeType,
                                           Long fileSize,
                                           MaterializedSessionFile.Status status,
                                           String reason) {
        return new MaterializedSessionFile(
                displayName,
                relativePath,
                mimeType,
                fileSize,
                status,
                reason,
                file.getSlot(),
                resolveAssetKind(file)
        );
    }

    private String resolveDisplayName(AgentExecutionFile file) {
        return firstNonBlank(file.getFileName(), file.getOriginFileName(), "未命名文件");
    }

    private String resolveMimeType(AgentExecutionFile file) {
        String mimeType = StringUtils.trimToNull(file.getMimeType());
        if (mimeType != null) {
            return mimeType;
        }
        String fileType = StringUtils.trimToNull(file.getFileType());
        return fileType != null && fileType.contains("/") ? fileType : null;
    }

    private String resolveAssetKind(AgentExecutionFile file) {
        String explicitKind = AssetPlaceholderExpander.normalizeKind(file.getAssetKind());
        if (explicitKind != null) {
            return explicitKind;
        }
        String mimeType = resolveMimeType(file);
        return StringUtils.defaultString(mimeType).toLowerCase(Locale.ROOT)
                .startsWith("image/")
                ? AssetPlaceholderExpander.KIND_IMAGE
                : AssetPlaceholderExpander.KIND_FILE;
    }

    private String normalizeRelativePath(String raw) {
        String safe = WorkspaceRelativePath.sanitize(raw);
        if (StringUtils.isBlank(safe)) {
            return null;
        }
        List<String> segments = new ArrayList<>();
        for (String part : safe.split("/")) {
            String segment = part.trim().replaceAll("[\\\\/:*?\"<>|]", "_");
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                return null;
            }
            segments.add(segment);
        }
        return segments.isEmpty() ? null : String.join("/", segments);
    }

    private String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (StringUtils.isNotBlank(value)) {
                return value.trim();
            }
        }
        return null;
    }

    private record PathResolution(String relativePath,
                                  MaterializedSessionFile.Status failureStatus,
                                  String reason) {
    }
}
