package org.wwz.ai.infrastructure.imagegeneration;

import com.alibaba.fastjson.JSONObject;
import lombok.extern.slf4j.Slf4j;
import okhttp3.OkHttpClient;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.wwz.ai.domain.agent.runtime.util.StringUtil;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.image.port.ImageGenerationGatewayPort;
import org.wwz.ai.domain.agent.image.model.ImageGenerationGatewayFile;
import org.wwz.ai.domain.agent.image.model.ImageGenerationGatewayRequest;
import org.wwz.ai.domain.agent.image.model.ImageGenerationGatewayResponse;
import org.wwz.ai.infrastructure.gateway.CuteFileGateway;
import org.wwz.ai.types.agent.config.ImageGenerationProperties;
import org.wwz.ai.infrastructure.gateway.dto.ConversationUploadFileDTO;

import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Java 端图片生成网关：直连 OpenAI 兼容生图接口，产物上传文件服务。
 */
@Slf4j
@Component
public class CuteImageGenerationGateway implements ImageGenerationGatewayPort {

    private static final Pattern UNSAFE_FILE_CHARS = Pattern.compile("[<>:\"/\\\\|?*\\x00-\\x1F]+");

    @Resource
    private ImageGenerationProperties imageGenerationProperties;

    @Resource
    private CuteConfig cuteConfig;

    @Resource
    private CuteFileGateway cuteFileGateway;

    @Resource
    private OkHttpClient sharedHttpClient;

    @Override
    public ImageGenerationGatewayResponse generate(ImageGenerationGatewayRequest requestDTO) {
        if (requestDTO == null) {
            throw new IllegalArgumentException("生图请求不能为空");
        }
        if (!StringUtils.hasText(requestDTO.getPrompt())) {
            throw new IllegalArgumentException("prompt 不能为空");
        }

        // 模型只从后端配置读取，忽略入口携带的 model，避免 Agent 或前端覆盖线上配置。
        // 网关屏蔽具体提供方和文件服务：先完成模型调用，再把远端/内联图片物化并上传到统一文件服务。
        ImageGenerationClient client = buildClient(requestDTO.getTimeoutSeconds());
        ImageGenerationClient.GenerationResult result = client.generate(
                ImageGenerationClient.GenerationRequest.builder()
                        .requestId(requestDTO.getRequestId())
                        .prompt(requestDTO.getPrompt())
                        .mode(requestDTO.getMode())
                        .fileNames(requestDTO.getFileNames())
                        .maskFileNames(requestDTO.getMaskFileNames())
                        .size(requestDTO.getSize())
                        .n(requestDTO.getN())
                        .build()
        );

        List<ImageGenerationGatewayFile> files = uploadGeneratedImages(
                requestDTO.getRequestId(),
                requestDTO.getFileName(),
                client,
                result.getImages()
        );
        if (files.isEmpty()) {
            throw new IllegalStateException("图片生成成功，但上传产物失败");
        }

        String summary = buildSummary(result.getMode(), files, result.isUsedFallback());
        return ImageGenerationGatewayResponse.builder()
                .requestId(requestDTO.getRequestId())
                .mode(result.getMode())
                .data(summary)
                .usedFallback(result.isUsedFallback())
                .fileInfo(normalizeFileInfo(files))
                .rawResponse(buildRawResponse(result, files))
                .build();
    }

    /** 上游响应统一收敛为 JSON 对象，避免下游消费方再做无类型转换。 */
    private JSONObject buildRawResponse(ImageGenerationClient.GenerationResult result,
                                        List<ImageGenerationGatewayFile> files) {
        JSONObject rawResponse = new JSONObject();
        rawResponse.put("model", result.getModel());
        rawResponse.put("size", result.getSize());
        rawResponse.put("notes", result.getNotes() == null ? List.of() : result.getNotes());
        rawResponse.put("imageCount", files.size());
        return rawResponse;
    }

    private ImageGenerationClient buildClient(Integer timeoutSeconds) {
        String baseUrl = firstText(
                imageGenerationProperties.getBaseUrl(),
                imageGenerationProperties.getUrl()
        );
        String apiKey = imageGenerationProperties.getApiKey();
        if (!StringUtils.hasText(baseUrl)) {
            throw new IllegalStateException("autobots.autoagent.image_generation.base_url 未配置");
        }
        if (!StringUtils.hasText(apiKey)) {
            throw new IllegalStateException("autobots.autoagent.image_generation.api_key 未配置");
        }
        long timeout = ImageGenerationClient.normalizeTimeoutSeconds(timeoutSeconds == null ? null : timeoutSeconds.longValue());
        return new ImageGenerationClient(ImageGenerationClient.ClientConfig.builder()
                .baseUrl(baseUrl)
                .apiKey(apiKey)
                .defaultModel(firstText(imageGenerationProperties.getModel(), "gpt-image-2.5-flare"))
                .grokBaseUrl(firstText(imageGenerationProperties.getGrokBaseUrl(), baseUrl))
                .grokApiKey(firstText(imageGenerationProperties.getGrokApiKey(), apiKey))
                .defaultGrokModel(firstText(imageGenerationProperties.getGrokModel(), "grok-imagine-image-lite"))
                .previewBaseUrl(cuteConfig.getCodeInterpreterUrl())
                .timeoutSeconds(timeout)
                .proxy(cuteConfig.getLlmProxy())
                .build(), sharedHttpClient);
    }

    private List<ImageGenerationGatewayFile> uploadGeneratedImages(String requestId,
                                                                   String rawFileName,
                                                                   ImageGenerationClient client,
                                                                   List<ImageGenerationClient.GeneratedImage> images) {
        if (images == null || images.isEmpty()) {
            return Collections.emptyList();
        }
        String baseName = sanitizeOutputName(rawFileName);
        List<ImageGenerationGatewayFile> files = new ArrayList<>(images.size());
        for (int i = 0; i < images.size(); i++) {
            ImageGenerationClient.GeneratedImage image = images.get(i);
            // 生成结果可能是 URL、data URL 或模型返回的 Base64；materialize 统一成字节后再上传。
            byte[] bytes = client.materialize(image);
            String mimeType = client.guessMime(bytes);
            String extension = extensionFromMime(mimeType);
            String fileName = buildOutputFileName(baseName, i, images.size(), extension);
            ConversationUploadFileDTO uploaded = cuteFileGateway.uploadBinaryFile(
                    StringUtils.hasText(requestId) ? requestId : "image-generation",
                    fileName,
                    bytes,
                    mimeType
            );
            files.add(ImageGenerationGatewayFile.builder()
                    .fileName(uploaded.getName())
                    .ossUrl(firstText(uploaded.getDownloadUrl(), uploaded.getUrl()))
                    .domainUrl(firstText(uploaded.getPreviewUrl(), uploaded.getUrl(), uploaded.getDownloadUrl()))
                    .downloadUrl(firstText(uploaded.getDownloadUrl(), uploaded.getUrl()))
                    .previewUrl(firstText(uploaded.getPreviewUrl(), uploaded.getUrl(), uploaded.getDownloadUrl()))
                    .fileSize(uploaded.getSize())
                    .mimeType(firstText(uploaded.getMimeType(), mimeType))
                    .build());
        }
        return files;
    }

    private List<ImageGenerationGatewayFile> normalizeFileInfo(List<ImageGenerationGatewayFile> fileInfoList) {
        if (fileInfoList == null || fileInfoList.isEmpty()) {
            return Collections.emptyList();
        }
        for (ImageGenerationGatewayFile fileInfo : fileInfoList) {
            if (fileInfo == null) {
                continue;
            }
            String downloadUrl = StringUtil.firstNonBlank(
                    fileInfo.getDownloadUrl(),
                    fileInfo.getOssUrl(),
                    fileInfo.getDomainUrl()
            );
            String previewUrl = StringUtil.firstNonBlank(
                    fileInfo.getPreviewUrl(),
                    fileInfo.getDomainUrl(),
                    downloadUrl,
                    fileInfo.getOssUrl()
            );
            fileInfo.setDownloadUrl(downloadUrl);
            fileInfo.setPreviewUrl(previewUrl);
            if (!StringUtils.hasText(fileInfo.getOssUrl())) {
                fileInfo.setOssUrl(downloadUrl);
            }
            if (!StringUtils.hasText(fileInfo.getDomainUrl())) {
                fileInfo.setDomainUrl(previewUrl);
            }
        }
        return fileInfoList;
    }

    private String buildSummary(String mode, List<ImageGenerationGatewayFile> files, boolean usedFallback) {
        String action = "edits".equalsIgnoreCase(mode) ? "图片编辑" : "图片生成";
        StringBuilder names = new StringBuilder();
        for (ImageGenerationGatewayFile file : files) {
            if (file == null || !StringUtils.hasText(file.getFileName())) {
                continue;
            }
            if (names.length() > 0) {
                names.append("、");
            }
            names.append(file.getFileName());
        }
        String fallbackHint = usedFallback ? "；已自动切换兼容接口" : "";
        return action + "完成，共生成 " + files.size() + " 个图片文件：" + names + fallbackHint;
    }

    private String sanitizeOutputName(String rawName) {
        String normalized = StringUtils.hasText(rawName) ? rawName.trim() : "图片生成结果";
        normalized = UNSAFE_FILE_CHARS.matcher(normalized).replaceAll("_").trim();
        while (normalized.endsWith(".")) {
            normalized = normalized.substring(0, normalized.length() - 1).trim();
        }
        if (!StringUtils.hasText(normalized)) {
            return "图片生成结果";
        }
        return normalized.length() > 120 ? normalized.substring(0, 120) : normalized;
    }

    private String buildOutputFileName(String baseName, int index, int total, String extension) {
        String stem = baseName;
        int dot = baseName.lastIndexOf('.');
        if (dot > 0) {
            stem = baseName.substring(0, dot);
        }
        String suffix = "." + extension;
        if (total <= 1) {
            return stem + suffix;
        }
        return stem + "_" + (index + 1) + suffix;
    }

    private String extensionFromMime(String mimeType) {
        if (!StringUtils.hasText(mimeType)) {
            return "png";
        }
        String mime = mimeType.toLowerCase(Locale.ROOT);
        if (mime.contains("jpeg") || mime.contains("jpg")) {
            return "jpg";
        }
        if (mime.contains("webp")) {
            return "webp";
        }
        if (mime.contains("gif")) {
            return "gif";
        }
        if (mime.contains("bmp")) {
            return "bmp";
        }
        return "png";
    }

    private String firstText(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value.trim();
            }
        }
        return null;
    }
}
