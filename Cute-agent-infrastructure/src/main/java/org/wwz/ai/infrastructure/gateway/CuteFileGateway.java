package org.wwz.ai.infrastructure.gateway;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import lombok.extern.slf4j.Slf4j;
import okhttp3.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.artifact.WorkspaceRelativePath;
import org.wwz.ai.infrastructure.gateway.dto.ConversationUploadFileDTO;
import okio.BufferedSink;

import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.TimeUnit;

/**
 * Cute Tool 文件服务网关。
 */
@Slf4j
@Component
public class CuteFileGateway {

    private static final MediaType DEFAULT_MEDIA_TYPE = MediaType.parse("application/octet-stream");
    private static final int STREAM_BUFFER_SIZE = 8 * 1024;

    private final OkHttpClient uploadClient;

    @Autowired
    public CuteFileGateway(OkHttpClient sharedClient) {
        this.uploadClient = sharedClient.newBuilder()
                .connectTimeout(60, TimeUnit.SECONDS)
                .readTimeout(300, TimeUnit.SECONDS)
                .writeTimeout(300, TimeUnit.SECONDS)
                .callTimeout(300, TimeUnit.SECONDS)
                .build();
    }

    @Resource
    private CuteConfig cuteConfig;

    /**
     * 把前端上传的二进制附件转发到 cute-tool，获取稳定访问地址。
     */
    public ConversationUploadFileDTO uploadConversationFile(String sessionId, MultipartFile file) {
        if (!StringUtils.hasText(sessionId)) {
            throw new IllegalArgumentException("sessionId 不能为空");
        }
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("上传文件不能为空");
        }

        String originalFileName = StringUtils.hasText(file.getOriginalFilename())
                ? Objects.requireNonNull(file.getOriginalFilename()).trim()
                : "uploaded-file";
        try {
            return uploadConversationFile(
                    sessionId,
                    originalFileName,
                    file.getContentType(),
                    file.getSize(),
                    file.getInputStream()
            );
        } catch (IOException e) {
            log.error("对话附件上传异常 sessionId={}, fileName={}", sessionId, originalFileName, e);
            throw new IllegalStateException("文件服务调用失败", e);
        }
    }

    /**
     * 协议无关的会话附件上传入口（供 ConversationFilePort 适配）。
     */
    public ConversationUploadFileDTO uploadConversationFile(String sessionId,
                                                            String originalFileName,
                                                            String contentType,
                                                            long size,
                                                            InputStream content) {
        if (!StringUtils.hasText(sessionId)) {
            throw new IllegalArgumentException("sessionId 不能为空");
        }
        if (content == null) {
            throw new IllegalArgumentException("上传文件不能为空");
        }
        if (!StringUtils.hasText(cuteConfig.getCodeInterpreterUrl())) {
            throw new IllegalStateException("autobots.autoagent.code_interpreter_url 未配置");
        }

        String resolvedName = StringUtils.hasText(originalFileName) ? originalFileName.trim() : "uploaded-file";
        try {
            MediaType mediaType = resolveMediaType(contentType);
            StreamingInputStreamRequestBody fileBody = new StreamingInputStreamRequestBody(content, mediaType, size);
            return uploadBinary(
                    sessionId,
                    resolvedName,
                    mediaType,
                    fileBody,
                    size,
                    contentType,
                    buildUploadRelativePath(resolvedName)
            );
        } catch (IOException e) {
            log.error("对话附件上传异常 sessionId={}, fileName={}", sessionId, resolvedName, e);
            throw new IllegalStateException("文件服务调用失败", e);
        }
    }

    /**
     * 上传内存中的二进制产物（如 Java 端直接生成的图片）到 cute-tool 文件服务。
     */
    public ConversationUploadFileDTO uploadBinaryFile(String sessionId,
                                                      String fileName,
                                                      byte[] content,
                                                      String contentType) {
        if (!StringUtils.hasText(sessionId)) {
            throw new IllegalArgumentException("sessionId 不能为空");
        }
        if (content == null || content.length == 0) {
            throw new IllegalArgumentException("上传文件不能为空");
        }
        String originalFileName = StringUtils.hasText(fileName) ? fileName.trim() : "uploaded-file";
        MediaType mediaType = resolveMediaType(contentType);
        try {
            return uploadBinary(
                    sessionId,
                    originalFileName,
                    mediaType,
                    RequestBody.create(mediaType, content),
                    content.length,
                    contentType,
                    null
            );
        } catch (IOException e) {
            log.error("二进制产物上传异常 sessionId={}, fileName={}", sessionId, originalFileName, e);
            throw new IllegalStateException("文件服务调用失败", e);
        }
    }

    private ConversationUploadFileDTO uploadBinary(String sessionId,
                                                   String originalFileName,
                                                   MediaType mediaType,
                                                   RequestBody fileBody,
                                                   long fileSize,
                                                   String contentType,
                                                   String relativePath) throws IOException {
        // gateway 只负责把 domain 文件对象翻译成 cute-tool 的 multipart 协议，不在此处持久化文件内容。
        String baseUrl = cuteConfig.getCodeInterpreterUrl();
        if (!StringUtils.hasText(baseUrl)) {
            throw new IllegalStateException("autobots.autoagent.code_interpreter_url 未配置");
        }
        String uploadUrl = trimTrailingSlash(baseUrl) + "/v1/file_tool/upload_file_data";
        MultipartBody.Builder requestBodyBuilder = new MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                // 下游用 requestId 作为文件归属范围；这里传 sessionId 以保持会话内附件隔离。
                .addFormDataPart("requestId", sessionId)
                .addFormDataPart("file", originalFileName, fileBody);
        if (StringUtils.hasText(relativePath)) {
            requestBodyBuilder.addFormDataPart("relativePath", relativePath);
        }
        MultipartBody requestBody = requestBodyBuilder.build();
        Request request = new Request.Builder()
                .url(uploadUrl)
                .post(requestBody)
                .build();
        try (Response response = uploadClient.newCall(request).execute()) {
            String responseText = response.body() == null ? null : response.body().string();
            if (!response.isSuccessful()) {
                log.error("文件上传失败 sessionId={}, fileName={}, code={}, body={}",
                        sessionId, originalFileName, response.code(), responseText);
                throw new IllegalStateException(resolveUploadFailureMessage(response.code()));
            }
            if (!StringUtils.hasText(responseText)) {
                throw new IllegalStateException("文件服务返回为空");
            }
            JSONObject result = JSON.parseObject(responseText);
            // URL 只是访问入口，resourceKey 用会话、文件名和内容特征构造，供上层稳定去重与回放。
            String previewUrl = firstText(result.getString("domainUrl"), result.getString("downloadUrl"));
            String downloadUrl = firstText(result.getString("downloadUrl"), result.getString("domainUrl"));
            String sha256Hex = fileBody instanceof StreamingInputStreamRequestBody streamingBody
                    ? streamingBody.getSha256Hex()
                    : null;
            String resourceKey = buildStableResourceKey(sessionId, originalFileName, fileSize, sha256Hex);
            Long responseSize = result.getLong("fileSize");
            String returnedRelativePath = firstText(
                    result.getString("relativePath"),
                    relativePath
            );
            if (!StringUtils.hasText(returnedRelativePath)) {
                throw new IllegalStateException("文件服务未返回工作区路径");
            }
            return ConversationUploadFileDTO.of(
                    originalFileName,
                    previewUrl,
                    resolveFileExtension(originalFileName),
                    responseSize == null ? fileSize : responseSize,
                    downloadUrl,
                    previewUrl,
                    resourceKey,
                    contentType,
                    originalFileName,
                    returnedRelativePath
            );
        }
    }

    static String buildUploadRelativePath(String originalFileName) {
        String name = StringUtils.hasText(originalFileName)
                ? originalFileName.trim().replace('\\', '/')
                : "uploaded-file";
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (!StringUtils.hasText(name) || ".".equals(name) || "..".equals(name)) {
            name = "uploaded-file";
        }
        String token = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String relativePath = WorkspaceRelativePath.sanitize(
                "attachments/" + token + "/" + name
        );
        return StringUtils.hasText(relativePath)
                ? relativePath
                : "attachments/" + token + "/uploaded-file";
    }

    private String trimTrailingSlash(String value) {
        String target = value == null ? "" : value.trim();
        while (target.endsWith("/")) {
            target = target.substring(0, target.length() - 1);
        }
        return target;
    }

    /**
     * resourceKey 用于会话内文件去重，不能依赖可能变化的外部 URL。
     */
    private String buildStableResourceKey(String sessionId, String originalFileName, long fileSize, String sha256Hex) {
        String stableSuffix = StringUtils.hasText(sha256Hex) ? sha256Hex : String.valueOf(fileSize);
        return sessionId + ":" + originalFileName + ":" + stableSuffix;
    }

    private String resolveUploadFailureMessage(int statusCode) {
        if (statusCode == 404 || statusCode == 405) {
            return "文件服务未开启 multipart 上传接口 /v1/file_tool/upload_file_data";
        }
        return "文件服务上传失败";
    }

    private String firstText(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value;
            }
        }
        return null;
    }

    private String resolveFileExtension(String fileName) {
        if (!StringUtils.hasText(fileName)) {
            return "";
        }
        int dotIndex = fileName.lastIndexOf('.');
        if (dotIndex < 0 || dotIndex == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(dotIndex + 1).toLowerCase(Locale.ROOT);
    }

    private MediaType resolveMediaType(String contentType) {
        MediaType parsedMediaType = StringUtils.hasText(contentType)
                ? MediaType.parse(contentType)
                : DEFAULT_MEDIA_TYPE;
        return parsedMediaType == null ? DEFAULT_MEDIA_TYPE : parsedMediaType;
    }

    /**
     * 通过流式方式把 InputStream 写入下游。
     */
    private static final class StreamingInputStreamRequestBody extends RequestBody {

        private final InputStream inputStream;
        private final MediaType mediaType;
        private final long contentLength;
        private volatile String sha256Hex;

        private StreamingInputStreamRequestBody(InputStream inputStream, MediaType mediaType, long contentLength) {
            this.inputStream = inputStream;
            this.mediaType = mediaType;
            this.contentLength = contentLength;
        }

        @Override
        public MediaType contentType() {
            return mediaType;
        }

        @Override
        public long contentLength() {
            return contentLength >= 0 ? contentLength : -1L;
        }

        @Override
        public void writeTo(BufferedSink sink) throws IOException {
            // 上传和 SHA-256 在同一遍读取中完成，避免为大附件额外缓存完整 byte[]。
            MessageDigest messageDigest = newSha256Digest();
            byte[] buffer = new byte[STREAM_BUFFER_SIZE];
            int readLength;
            while ((readLength = inputStream.read(buffer)) != -1) {
                messageDigest.update(buffer, 0, readLength);
                sink.write(buffer, 0, readLength);
            }
            this.sha256Hex = toHex(messageDigest.digest());
        }

        private String getSha256Hex() {
            return sha256Hex;
        }

        private MessageDigest newSha256Digest() {
            try {
                return MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException("JVM 不支持 SHA-256", e);
            }
        }

        private String toHex(byte[] value) {
            StringBuilder builder = new StringBuilder(value.length * 2);
            for (byte current : value) {
                builder.append(String.format("%02x", current));
            }
            return builder.toString();
        }
    }
}
