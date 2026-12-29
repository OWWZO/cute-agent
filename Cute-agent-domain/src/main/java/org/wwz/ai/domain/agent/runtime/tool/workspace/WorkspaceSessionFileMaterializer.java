package org.wwz.ai.domain.agent.runtime.tool.workspace;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.adapter.port.FileArtifactPort;
import org.wwz.ai.domain.agent.runtime.artifact.WorkspaceRelativePath;
import org.wwz.ai.domain.agent.runtime.command.AgentExecutionFile;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * 将会话上传附件物化到 workspace 本地目录，使 agent 能通过 workspace_* 工具读取。
 * 失败只记日志，不阻断主链路。
 * <p>
 * 必须按二进制下载写入：xlsx/pdf/图片等不能用 UTF-8 文本读写，否则 ZIP 包会损坏。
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
        String workspaceRootText = agentContext.homePhysicalRoot() == null
                ? null : agentContext.homePhysicalRoot().toString();
        if (StringUtils.isBlank(workspaceRootText)) {
            return workspaceUnavailable(files, "workspace_root_missing");
        }

        Path workspaceRoot;
        try {
            workspaceRoot = Path.of(workspaceRootText).toAbsolutePath().normalize();
        } catch (Exception e) {
            log.warn("{} invalid workspace root: {}", agentContext.getRequestId(), workspaceRootText, e);
            return workspaceUnavailable(files, "workspace_root_invalid");
        }
        try {
            Files.createDirectories(workspaceRoot);
        } catch (Exception e) {
            log.warn("{} create workspace root failed: {}", agentContext.getRequestId(), workspaceRoot, e);
            return workspaceUnavailable(files, "workspace_root_create_failed");
        }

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
            byte[] bytes;
            try {
                // 始终二进制下载，避免 xlsx/pdf/png 被当文本 UTF-8 转码损坏
                // relativePath 是逻辑身份；目录层级必须保留，否则 HTML/CSS 相对引用会失效。
                bytes = fileArtifactPort.readBytes(sourceUrl, READ_TIMEOUT_SECONDS, MAX_FILE_BYTES);
            } catch (Exception e) {
                log.warn("{} materialize session file failed, relativePath={}",
                        agentContext.getRequestId(), relativePath, e);
                reports.add(report(sessionFile, displayName, null, resolveMimeType(sessionFile),
                        declaredSize, MaterializedSessionFile.Status.DOWNLOAD_FAILED, "download_failed"));
                continue;
            }
            if (bytes == null || bytes.length == 0) {
                log.warn("{} materialize empty content, relativePath={}",
                        agentContext.getRequestId(), relativePath);
                reports.add(report(sessionFile, displayName, null, resolveMimeType(sessionFile),
                        declaredSize, MaterializedSessionFile.Status.EMPTY_CONTENT, "empty_content"));
                continue;
            }
            if (bytes.length > MAX_FILE_BYTES) {
                log.warn("{} materialize skip oversized file, relativePath={}, size={}",
                        agentContext.getRequestId(), relativePath, bytes.length);
                reports.add(report(sessionFile, displayName, null, resolveMimeType(sessionFile),
                        (long) bytes.length, MaterializedSessionFile.Status.OVERSIZED, "file_too_large"));
                continue;
            }

            Path target = workspaceRoot.resolve(relativePath).normalize();
            if (!target.startsWith(workspaceRoot)) {
                log.warn("{} reject materialize path outside workspace, relativePath={}",
                        agentContext.getRequestId(), relativePath);
                reports.add(failed(sessionFile, MaterializedSessionFile.Status.INVALID_PATH,
                        "path_outside_workspace"));
                continue;
            }
            try {
                Path parent = target.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.write(target, bytes);
            } catch (Exception writeFailure) {
                try {
                    Files.deleteIfExists(target);
                } catch (Exception ignored) {
                    // 清理失败不能覆盖真正的写入失败原因。
                }
                log.warn("{} write session file failed, relativePath={}",
                        agentContext.getRequestId(), relativePath, writeFailure);
                reports.add(report(sessionFile, displayName, null, resolveMimeType(sessionFile),
                        (long) bytes.length, MaterializedSessionFile.Status.WRITE_FAILED, "write_failed"));
                continue;
            }

            usedPaths.add(relativePath.toLowerCase(Locale.ROOT));
            reports.add(report(sessionFile, displayName, relativePath, resolveMimeType(sessionFile),
                    (long) bytes.length, MaterializedSessionFile.Status.READY, null));
            log.info("{} materialize session file ok, relativePath={}, bytes={}, magic={}",
                    agentContext.getRequestId(), relativePath, bytes.length, magicHint(bytes));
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

    private static String magicHint(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return "empty";
        }
        int n = Math.min(4, bytes.length);
        StringBuilder sb = new StringBuilder(n * 2);
        for (int i = 0; i < n; i++) {
            sb.append(String.format("%02x", bytes[i]));
        }
        return sb.toString();
    }

    private record PathResolution(String relativePath,
                                  MaterializedSessionFile.Status failureStatus,
                                  String reason) {
    }
}
