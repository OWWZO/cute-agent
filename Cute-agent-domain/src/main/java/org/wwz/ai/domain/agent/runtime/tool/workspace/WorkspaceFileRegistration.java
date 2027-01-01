package org.wwz.ai.domain.agent.runtime.tool.workspace;

import lombok.Builder;
import lombok.Value;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactSource;
import org.wwz.ai.domain.agent.runtime.dto.File;
import org.wwz.ai.domain.agent.runtime.dto.FileResponse;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 工作区文件 → Home 登记：内容流式直传 Python 登记即记账，
 * homePath 是文件身份。阶段6起无 Home 身份/服务直接失败，
 * 不再走旧 localPath register 与公开预览 URL。第二批起生成物
 * （生图/DeepSearch/RunSql）走 {@link #registerHomeStream}，
 * Java 不写临时文件；第三批起 CLI 产物在独立工作夹里流式登记，
 * write/edit 已落 Home 的文件只登记记录不重传字节。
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
    /** 登记失败原因：内容超过本次上限（显式报错，不截断不落半成品）。 */
    public static final String REASON_TOO_LARGE = "artifact_too_large";
    /** 登记失败原因：目标已存在且 ifAbsent 不允许覆盖，调用方换名重试。 */
    public static final String REASON_EXISTS = "artifact_exists";
    /** 登记失败原因：内容为空。 */
    public static final String REASON_EMPTY_CONTENT = "artifact_empty";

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
        return registerLocalFile(agentContext, relativePath, absolutePath, commandLabel,
                agentContext == null ? null : agentContext.getCurrentToolArtifactSource());
    }

    /**
     * 异步回调线程无法继承调用线程的 ThreadLocal；由调用方显式传入创建回调时
     * 捕获的产物来源，避免报告登记丢失 toolCallId 关联。
     */
    public static LocalFileRegistrationResult registerLocalFile(AgentContext agentContext,
                                                                String relativePath,
                                                                Path absolutePath,
                                                                String commandLabel,
                                                                ToolArtifactSource artifactSource) {
        if (agentContext == null || agentContext.getRuntimeDependencies() == null) {
            return LocalFileRegistrationResult.failure(REASON_UNAVAILABLE);
        }
        if (absolutePath == null || !Files.isRegularFile(absolutePath)) {
            return LocalFileRegistrationResult.failure(REASON_FILE_MISSING);
        }
        if (agentContext.getRuntimeDependencies().getHomeFileClient() != null
                && agentContext.getRuntimeDependencies().getHomeFileClient().isAvailable()
                && StringUtils.isNotBlank(agentContext.getUserId())) {
            String homePath = normalizeWorkspaceRelativePath(relativePath, absolutePath);
            return registerHomeFile(agentContext, homePath, absolutePath, commandLabel,
                    artifactSource == null ? homePath
                            : StringUtils.defaultIfBlank(artifactSource.getToolCallId(), homePath)
                                    + ":" + homePath);
        }
        return LocalFileRegistrationResult.failure(REASON_UNAVAILABLE);
    }

    /**
     * Home 登记（第三批）：本地工作夹文件流式上传 Python 登记即记账，
     * homePath 是文件身份，不整包进内存、不传 localPath。本地文件是
     * Java 临时工作夹产物，登记后由工作夹统一删除，这里不删。
     */
    public static LocalFileRegistrationResult registerHomeFile(AgentContext agentContext,
                                                               String homePath,
                                                               Path localFile,
                                                               String commandLabel,
                                                               String captureId) {
        if (!homeAvailable(agentContext)) {
            return LocalFileRegistrationResult.failure(REASON_UNAVAILABLE);
        }
        if (localFile == null || !Files.isRegularFile(localFile)) {
            return LocalFileRegistrationResult.failure(REASON_FILE_MISSING);
        }
        try {
            long size = Files.size(localFile);
            String logical = normalizeWorkspaceRelativePath(homePath, localFile);
            try (java.io.InputStream in = Files.newInputStream(localFile)) {
                return registerHomeStream(agentContext, logical, in,
                        StringUtils.defaultIfBlank(captureId, logical),
                        Math.max(size, 1), false,
                        agentContext.getCurrentToolArtifactSource());
            }
        } catch (Exception e) {
            log.warn("home file register failed, homePath={}", homePath, e);
            return failureOf(e);
        }
    }

    /**
     * 已落 Home 文件的登记（workspace_write/edit 第三批）：内容已由
     * Home API 写入口落位记账，这里只补 runtime_resources ready、带票
     * previewUrl 与工具产物关联，不重传字节（防编码/BOM 被改写）。
     */
    public static LocalFileRegistrationResult registerExistingHomeFile(
            AgentContext agentContext, String homePath, long size, String hash) {
        if (!homeAvailable(agentContext)) {
            return LocalFileRegistrationResult.failure(REASON_UNAVAILABLE);
        }
        String logical = normalizeWorkspaceRelativePath(homePath, null);
        var source = agentContext.getCurrentToolArtifactSource();
        String captureId = (source == null ? logical
                : StringUtils.defaultIfBlank(source.getToolCallId(), logical))
                + ":" + logical;
        return finishRegistration(agentContext, logical, size,
                StringUtils.defaultIfBlank(hash, logical), captureId, source);
    }

    /**
     * 流式 Home 登记（第二批）：内容逐块直传 Python 落 Home 指定相对
     * 路径，Java 不写临时文件、不整包进内存；Python 边收边算哈希、
     * 原子落位记账，返回的 homePath/size/hash 与带票 previewUrl、
     * runtime_resources ready 口径与现有直传一致。超 {@code maxBytes}
     * 显式失败（{@link #REASON_TOO_LARGE}）不留半成品；{@code ifAbsent}
     * 撞名回 {@link #REASON_EXISTS} 由调用方换名重试；空内容不落盘。
     * {@code artifactSource} 非空才登记工具产物关联（生图自有登记链
     * 传 null 避免重复）；调用方负责关闭 {@code content}。
     */
    public static LocalFileRegistrationResult registerHomeStream(
            AgentContext agentContext, String homePath,
            java.io.InputStream content, String captureId,
            long maxBytes, boolean ifAbsent, ToolArtifactSource artifactSource) {
        if (!homeAvailable(agentContext)) {
            return LocalFileRegistrationResult.failure(REASON_UNAVAILABLE,
                    "Home file service unavailable or session has no Home identity");
        }
        if (content == null) {
            return LocalFileRegistrationResult.failure(REASON_EMPTY_CONTENT,
                    "artifact content is empty: " + homePath);
        }
        String logical = normalizeWorkspaceRelativePath(homePath, null);
        try {
            java.io.PushbackInputStream peek =
                    new java.io.PushbackInputStream(content, 1);
            int first = peek.read();
            if (first == -1) {
                return LocalFileRegistrationResult.failure(REASON_EMPTY_CONTENT,
                        "artifact content is empty: " + logical);
            }
            peek.unread(first);
            var artifact = agentContext.getRuntimeDependencies().getHomeFileClient()
                    .registerArtifactStream(agentContext.getUserId(), logical, peek,
                            StringUtils.defaultIfBlank(captureId, logical),
                            agentContext.getSessionId(), maxBytes, ifAbsent);
            long size = artifact.size() == null ? 0L : artifact.size();
            return finishRegistration(agentContext,
                    StringUtils.defaultIfBlank(artifact.homePath(), logical),
                    size, artifact.hash(), captureId, artifactSource);
        } catch (Exception e) {
            log.warn("home stream register failed, homePath={}", homePath, e);
            return failureOf(e);
        }
    }

    private static boolean homeAvailable(AgentContext agentContext) {
        return agentContext != null
                && agentContext.getRuntimeDependencies() != null
                && agentContext.getRuntimeDependencies().getHomeFileClient() != null
                && agentContext.getRuntimeDependencies().getHomeFileClient().isAvailable()
                && StringUtils.isNotBlank(agentContext.getUserId());
    }

    /** 登记异常 → 结构化失败：超限/撞名单独成因，其余透传消息不吞。 */
    private static LocalFileRegistrationResult failureOf(Exception e) {
        if (e instanceof org.wwz.ai.domain.agent.adapter.port.HomeClientException home) {
            if ("HOME_UPLOAD_TOO_LARGE".equals(home.getErrorCode())) {
                return LocalFileRegistrationResult.failure(REASON_TOO_LARGE, home.getMessage());
            }
            if ("HOME_ARTIFACT_EXISTS".equals(home.getErrorCode())) {
                return LocalFileRegistrationResult.failure(REASON_EXISTS, home.getMessage());
            }
            return LocalFileRegistrationResult.failure(REASON_EMPTY_RESPONSE,
                    home.getErrorCode() + ": " + home.getMessage());
        }
        return LocalFileRegistrationResult.failure(REASON_EMPTY_RESPONSE,
                StringUtils.defaultIfBlank(e.getMessage(), e.getClass().getSimpleName()));
    }

    /**
     * 落位确认后的统一尾巴：runtime_resources 直接 ready（确定性 id 幂等
     * 重放不重复插入）、带票 previewUrl、工具产物关联。
     */
    private static LocalFileRegistrationResult finishRegistration(
            AgentContext agentContext, String logical, long size, String hash,
            String captureId, ToolArtifactSource artifactSource) {
        String ownerId = agentContext.getUserId();
        String baseName = Path.of(logical).getFileName().toString();
        var port = agentContext.getRuntimeDependencies().getOptionalFileRecordPort();
        if (port == null) {
            log.error("runtime_resources port unavailable, homePath={}", logical);
            return LocalFileRegistrationResult.failure(REASON_UNAVAILABLE,
                    "runtime_resources port unavailable: " + logical);
        }
        String recordId = org.wwz.ai.domain.agent.adapter.port.FileRecordPort
                .deterministicId(ownerId + "|" + captureId + "|" + hash);
        boolean inserted = port.insert(
                org.wwz.ai.domain.agent.adapter.port.FileRecordPort.FileRecord.builder()
                        .id(recordId)
                        .ownerId(ownerId).purpose("artifact")
                        .sessionId(agentContext.getSessionId())
                        .name(baseName).homePath(logical)
                        .size(size).hash(hash).status("ready")
                        .build());
        if (!inserted) {
            var existing = port.findById(recordId);
            if (existing == null || !ownerId.equals(existing.getOwnerId())
                    || !logical.equals(existing.getHomePath())
                    || !StringUtils.equals(hash, existing.getHash())
                    || !"ready".equals(existing.getStatus())) {
                log.error("runtime_resources replay mismatch, homePath={}", logical);
                return LocalFileRegistrationResult.failure(REASON_EMPTY_RESPONSE,
                        "runtime_resources replay mismatch: " + logical);
            }
        }
        // content 入口无票一律 401（img 不带 Authorization），
        // 产物 previewUrl 必须带绑定 owner+homePath 的 preview 票。
        String ticket = agentContext.getRuntimeDependencies()
                .previewTicket(ownerId, logical);
        String previewUrl = "/api/agent/workspace/"
                + agentContext.fileScopeId() + "/content?path="
                + java.net.URLEncoder.encode(logical, java.nio.charset.StandardCharsets.UTF_8)
                + "&ticket=" + java.net.URLEncoder.encode(
                        ticket, java.nio.charset.StandardCharsets.UTF_8);
        File file = File.builder()
                .fileName(baseName)
                .originFileName(logical)
                .relativePath(logical)
                .homePath(logical)
                .description("workspace:" + logical)
                .ossUrl(previewUrl)
                .domainUrl(previewUrl)
                .fileSize((int) Math.min(size, Integer.MAX_VALUE))
                .isInternalFile(false)
                .build();
        if (artifactSource != null) {
            agentContext.registerGeneratedArtifact(artifactSource, file);
        }
        FileResponse response = new FileResponse();
        response.setOssUrl(previewUrl);
        response.setDomainUrl(previewUrl);
        response.setFileSize(file.getFileSize());
        return LocalFileRegistrationResult.success(logical, size, response);
    }

    static String sha256Hex(byte[] bytes) throws Exception {
        return java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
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
        /** 失败详情（透传给工具报错）；成功时为空。 */
        String message;
        /** 归一化后的 workspace 相对路径。 */
        String relativePath;
        long fileSize;
        FileResponse response;

        public static LocalFileRegistrationResult failure(String reason) {
            return failure(reason, null);
        }

        public static LocalFileRegistrationResult failure(String reason, String message) {
            return LocalFileRegistrationResult.builder()
                    .success(false)
                    .reason(reason)
                    .message(message)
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
