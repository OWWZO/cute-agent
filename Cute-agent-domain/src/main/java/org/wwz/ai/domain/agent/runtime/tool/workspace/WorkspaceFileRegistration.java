package org.wwz.ai.domain.agent.runtime.tool.workspace;

import lombok.Builder;
import lombok.Value;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.wwz.ai.domain.agent.adapter.port.FileArtifactPort;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactSource;
import org.wwz.ai.domain.agent.runtime.dto.CodeInterpreterResponse;
import org.wwz.ai.domain.agent.runtime.dto.File;
import org.wwz.ai.domain.agent.runtime.dto.FileRequest;
import org.wwz.ai.domain.agent.runtime.dto.FileResponse;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 工作区文件 → 文件服务登记（不重复上传 content）。
 * 本地已写入 skilloutput/{fileScopeId}/... 后，只 register 元数据并返回 preview URL。
 * <p>
 * 本地文件统一走 {@link FileArtifactPort#materializeLocalFile}：共享卷部署走零拷贝 register，
 * 非共享部署由基础设施适配器改为二进制 upload，工具层不需要感知网络拓扑。
 */
public final class WorkspaceFileRegistration {

    private static final Logger log = LoggerFactory.getLogger(WorkspaceFileRegistration.class);

    private WorkspaceFileRegistration() {
    }

    /** 登记失败原因：运行时或文件服务不可用。 */
    public static final String REASON_UNAVAILABLE = "artifact_port_unavailable";
    /** 登记失败原因：本地文件不存在。 */
    public static final String REASON_FILE_MISSING = "file_not_found";
    /** 登记失败原因：文件服务返回空响应。 */
    public static final String REASON_EMPTY_RESPONSE = "artifact_register_failed";

    /**
     * 本地 workspace 文件登记预览 URL，建立工具产物关联，并同步到会话文件列表。
     * <p>
     * workspace_write/edit 仍会发送普通 {@code tool_result}；这里的 {@code file}
     * 事件仅用于填充前端“全部文件”文件夹，不应自动打开右侧预览。
     * </p>
     *
     * @param relativePath 工作区内相对路径（可含目录）
     * @param absolutePath 本地绝对路径
     * @param commandLabel 前端 file 卡片 command 文案
     * @return 结构化登记结果，失败时携带原因
     */
    public static LocalFileRegistrationResult registerLocalFile(AgentContext agentContext,
                                                                String relativePath,
                                                                Path absolutePath,
                                                                String commandLabel) {
        return registerLocalFile(agentContext, relativePath, absolutePath, commandLabel, true);
    }

    /**
     * @param emitFileEvent 是否由本方法单独发送 {@code file} 事件；
     *                      批量物化场景设为 false，由调用方聚合后发一条事件。
     */
    public static LocalFileRegistrationResult registerLocalFile(AgentContext agentContext,
                                                                String relativePath,
                                                                Path absolutePath,
                                                                String commandLabel,
                                                                boolean emitFileEvent) {
        return registerLocalFile(
                agentContext,
                relativePath,
                absolutePath,
                commandLabel,
                emitFileEvent,
                agentContext == null ? null : agentContext.getCurrentToolArtifactSource()
        );
    }

    /**
     * 异步回调线程无法继承调用线程的 ThreadLocal；由调用方显式传入创建回调时
     * 捕获的产物来源，避免报告登记丢失 toolCallId 关联。
     */
    public static LocalFileRegistrationResult registerLocalFile(AgentContext agentContext,
                                                                String relativePath,
                                                                Path absolutePath,
                                                                String commandLabel,
                                                                boolean emitFileEvent,
                                                                ToolArtifactSource artifactSource) {
        if (agentContext == null || agentContext.getRuntimeDependencies() == null) {
            return LocalFileRegistrationResult.failure(REASON_UNAVAILABLE);
        }
        if (absolutePath == null || !Files.isRegularFile(absolutePath)) {
            return LocalFileRegistrationResult.failure(REASON_FILE_MISSING);
        }
        // 阶段3：有 Home 客户端与 owner 时走上传登记（homePath 身份），
        // 不再 register localPath；无 Home 的过渡/测试路径才走旧登记。
        if (agentContext.getRuntimeDependencies().getHomeFileClient() != null
                && agentContext.getRuntimeDependencies().getHomeFileClient().isAvailable()
                && StringUtils.isNotBlank(agentContext.getUserId())) {
            String homePath = normalizeWorkspaceRelativePath(relativePath, absolutePath);
            return registerHomeFile(agentContext, homePath, absolutePath, commandLabel,
                    artifactSource == null ? homePath
                            : StringUtils.defaultIfBlank(artifactSource.getToolCallId(), homePath)
                                    + ":" + homePath);
        }
        try {
            CuteConfig cuteConfig = agentContext.getRuntimeDependencies().requireCuteConfig();
            FileArtifactPort fileArtifactPort = agentContext.getRuntimeDependencies().requireFileArtifactPort();
            if (cuteConfig == null || StringUtils.isBlank(cuteConfig.getCodeInterpreterUrl())) {
                return LocalFileRegistrationResult.failure(REASON_UNAVAILABLE);
            }

            String uploadName = normalizeWorkspaceRelativePath(relativePath, absolutePath);
            String baseName = Path.of(uploadName).getFileName().toString();
            if (StringUtils.isBlank(baseName)) {
                baseName = "workspace-file.md";
            }
            if (!baseName.contains(".")) {
                baseName = baseName + ".md";
            }

            long size = Files.size(absolutePath);
            String requestId = agentContext.fileScopeId();
            FileRequest fileRequest = FileRequest.builder()
                    .requestId(requestId)
                    .fileName(uploadName)
                    .description("workspace:" + uploadName)
                    .localPath(absolutePath.toAbsolutePath().normalize().toString())
                    .build();
            FileResponse fileResponse = fileArtifactPort.materializeLocalFile(
                    cuteConfig.getCodeInterpreterUrl(), fileRequest);
            if (fileResponse == null) {
                return LocalFileRegistrationResult.failure(REASON_EMPTY_RESPONSE);
            }
            if (fileResponse.getFileSize() == null) {
                fileResponse.setFileSize((int) Math.min(size, Integer.MAX_VALUE));
            }

            File file = File.builder()
                    .fileName(baseName)
                    .originFileName(uploadName)
                    .relativePath(uploadName)
                    .description("workspace:" + uploadName)
                    .ossUrl(fileResponse.getOssUrl())
                    .domainUrl(fileResponse.getDomainUrl())
                    .fileSize(fileResponse.getFileSize())
                    .isInternalFile(false)
                    .build();
            if (artifactSource != null) {
                agentContext.registerGeneratedArtifact(artifactSource, file);
            }

            if (emitFileEvent && agentContext.getPrinter() != null) {
                agentContext.getPrinter().send("file",
                        buildFileEvent(agentContext, artifactSource, baseName, uploadName, fileResponse, commandLabel),
                        null);
            }

            if (log.isDebugEnabled()) {
                log.debug("workspace file registered, command={}, path={}, domainUrl={}",
                        commandLabel, absolutePath, fileResponse.getDomainUrl());
            }
            return LocalFileRegistrationResult.success(uploadName, size, fileResponse);
        } catch (Exception e) {
            log.warn("workspace file register failed, path={}", absolutePath, e);
            return LocalFileRegistrationResult.failure(REASON_EMPTY_RESPONSE);
        }
    }


    /**
     * Home 登记（阶段3，5.7/5.8）：本地中转文件上传 Python 登记即记账，
     * homePath 是文件身份，register 不再传 localPath。登记成功后删除
     * Java 本地中转（捕获目录语义迁 Home，本地只是临时区）；失败不删、
     * 不进 registry。预览 URL 指向签名预览入口（Java 鉴权后 302 到
     * Python 签名 URL），旧 sessionId 公开直读已下线。
     */
    public static LocalFileRegistrationResult registerHomeFile(AgentContext agentContext,
                                                               String homePath,
                                                               Path localFile,
                                                               String commandLabel,
                                                               String captureId) {
        if (agentContext == null || agentContext.getRuntimeDependencies() == null
                || agentContext.getRuntimeDependencies().getHomeFileClient() == null
                || !agentContext.getRuntimeDependencies().getHomeFileClient().isAvailable()) {
            return LocalFileRegistrationResult.failure(REASON_UNAVAILABLE);
        }
        if (localFile == null || !Files.isRegularFile(localFile)) {
            return LocalFileRegistrationResult.failure(REASON_FILE_MISSING);
        }
        try {
            String ownerId = agentContext.getUserId();
            byte[] bytes = Files.readAllBytes(localFile);
            String hash = sha256Hex(bytes);
            String logical = normalizeWorkspaceRelativePath(homePath, localFile);
            var artifact = agentContext.getRuntimeDependencies().getHomeFileClient()
                    .registerArtifact(ownerId, logical, bytes,
                            StringUtils.defaultIfBlank(captureId, logical), 
                            agentContext.getSessionId(), hash);
            String baseName = Path.of(logical).getFileName().toString();
            // 生成物 file_record 直接 ready（5.8）；失败不挡登记结果。
            try {
                var port = agentContext.getRuntimeDependencies().getOptionalFileRecordPort();
                if (port != null) {
                    port.insert(org.wwz.ai.domain.agent.adapter.port.FileRecordPort.FileRecord.builder()
                            .id(java.util.UUID.randomUUID().toString())
                            .ownerId(ownerId).purpose("artifact")
                            .sessionId(agentContext.getSessionId())
                            .name(baseName).homePath(logical)
                            .size((long) bytes.length).hash(hash).status("ready")
                            .build());
                }
            } catch (Exception e) {
                log.warn("file_record insert failed, homePath={}", logical, e);
            }
            String previewUrl = "/api/agent/workspace/"
                    + agentContext.fileScopeId() + "/content?path="
                    + java.net.URLEncoder.encode(logical, java.nio.charset.StandardCharsets.UTF_8);
            File file = File.builder()
                    .fileName(baseName)
                    .originFileName(logical)
                    .relativePath(logical)
                    .homePath(logical)
                    .description("workspace:" + logical)
                    .ossUrl(previewUrl)
                    .domainUrl(previewUrl)
                    .fileSize((int) Math.min(bytes.length, Integer.MAX_VALUE))
                    .isInternalFile(false)
                    .build();
            ToolArtifactSource source = agentContext.getCurrentToolArtifactSource();
            if (source != null) {
                agentContext.registerGeneratedArtifact(source, file);
            }
            // 登记拿到确认后删本地中转；与 Home 同一物理文件（同机过渡）时不删。
            try {
                if (!localFile.toAbsolutePath().normalize().toString()
                        .contains("home-data")) {
                    Files.deleteIfExists(localFile);
                }
            } catch (Exception ignored) {
                // 中转清理失败不影响登记结果，staging 孤儿定期清理兜底
            }
            FileResponse response = new FileResponse();
            response.setOssUrl(previewUrl);
            response.setDomainUrl(previewUrl);
            response.setFileSize(file.getFileSize());
            return LocalFileRegistrationResult.success(logical, bytes.length, response);
        } catch (Exception e) {
            log.warn("home file register failed, homePath={}", homePath, e);
            return LocalFileRegistrationResult.failure(REASON_EMPTY_RESPONSE);
        }
    }

    static String sha256Hex(byte[] bytes) throws Exception {
        return java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static Map<String, Object> buildFileEvent(AgentContext agentContext,
                                                      ToolArtifactSource artifactSource,
                                                      String baseName,
                                                      String uploadName,
                                                      FileResponse fileResponse,
                                                      String commandLabel) {
        Map<String, Object> resultMap = new HashMap<>();
        resultMap.put("command", StringUtils.defaultIfBlank(commandLabel, "写入文件"));
        resultMap.put("requestId", agentContext.fileScopeId());
        resultMap.put("sessionId", agentContext.fileScopeId());
        resultMap.put("relativePath", uploadName);
        resultMap.put("fileListOnly", true);
        if (artifactSource != null) {
            resultMap.put("toolCallId", artifactSource.getToolCallId());
            resultMap.put("toolName", artifactSource.getToolName());
        }
        List<CodeInterpreterResponse.FileInfo> fileInfo = new ArrayList<>();
        fileInfo.add(CodeInterpreterResponse.FileInfo.builder()
                .fileName(baseName)
                .relativePath(uploadName)
                .ossUrl(fileResponse.getOssUrl())
                .domainUrl(fileResponse.getDomainUrl())
                .fileSize(fileResponse.getFileSize())
                .build());
        resultMap.put("fileInfo", fileInfo);
        return resultMap;
    }

    static String normalizeWorkspaceRelativePath(String relativePath, Path absolutePath) {
        String uploadName = StringUtils.isBlank(relativePath)
                ? (absolutePath == null || absolutePath.getFileName() == null
                ? "workspace-file"
                : absolutePath.getFileName().toString())
                : relativePath.replace('\\', '/').trim();
        while (uploadName.startsWith("./")) {
            uploadName = uploadName.substring(2);
        }
        while (uploadName.startsWith("/")) {
            uploadName = uploadName.substring(1);
        }
        if (StringUtils.isBlank(uploadName)) {
            return fallbackFileName(absolutePath);
        }
        for (String part : uploadName.split("/")) {
            if ("..".equals(part)) {
                return fallbackFileName(absolutePath);
            }
        }
        return uploadName;
    }

    private static String fallbackFileName(Path absolutePath) {
        return absolutePath == null || absolutePath.getFileName() == null
                ? "workspace-file"
                : absolutePath.getFileName().toString();
    }

    /**
     * 单个本地文件的登记结果。
     * 调用方据此决定是否把文件放进工具结果，不要把失败项当作 artifact。
     */
    @Value
    @Builder
    public static class LocalFileRegistrationResult {

        boolean success;
        /** 失败原因，取本类外层常量；成功时为空。 */
        String reason;
        /** 归一化后的 workspace 相对路径。 */
        String relativePath;
        long fileSize;
        FileResponse response;

        public static LocalFileRegistrationResult failure(String reason) {
            return LocalFileRegistrationResult.builder()
                    .success(false)
                    .reason(reason)
                    .build();
        }

        public static LocalFileRegistrationResult success(String relativePath, long fileSize, FileResponse response) {
            return LocalFileRegistrationResult.builder()
                    .success(true)
                    .relativePath(relativePath)
                    .fileSize(fileSize)
                    .response(response)
                    .build();
        }
    }
}
