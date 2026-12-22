package org.wwz.ai.domain.agent.image.service.impl;

import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;
import org.wwz.ai.domain.agent.runtime.util.StringUtil;
import org.wwz.ai.domain.agent.image.port.ImageGenerationGatewayPort;
import org.wwz.ai.domain.agent.image.model.ImageGenerationExecuteCommand;
import org.wwz.ai.domain.agent.image.model.ImageGenerationExecutionResult;
import org.wwz.ai.domain.agent.image.model.ImageGenerationGatewayFile;
import org.wwz.ai.domain.agent.image.model.ImageGenerationGatewayRequest;
import org.wwz.ai.domain.agent.image.model.ImageGenerationGatewayResponse;
import org.wwz.ai.domain.agent.image.model.WorkspaceImageFile;
import org.wwz.ai.domain.agent.image.service.IImageGenerationExecutionKernel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 生图执行内核实现，统一请求归一化与结果归一化。
 */
@Service
@RequiredArgsConstructor
public class ImageGenerationExecutionKernelImpl implements IImageGenerationExecutionKernel {

    private static final String DEFAULT_IMAGE_SIZE = "1024x1024";
    private static final int DEFAULT_TIMEOUT_SECONDS = 900;
    private static final int DEFAULT_BATCH_SIZE = 1;
    private static final String MODE_IMAGES = "images";
    private static final String MODE_EDITS = "edits";

    private final ImageGenerationGatewayPort imageGenerationGateway;

    @Override
    public ImageGenerationExecutionResult execute(ImageGenerationExecuteCommand command) {
        if (command == null) {
            throw new IllegalArgumentException("生图执行命令不能为空");
        }
        if (StringUtils.isBlank(command.getPrompt())) {
            throw new IllegalArgumentException("prompt不能为空");
        }

        List<String> fileNames = defaultList(command.getFileNames());
        List<String> maskFileNames = defaultList(command.getMaskFileNames());
        String mode = fileNames.stream().anyMatch(StringUtils::isNotBlank) ? MODE_EDITS : MODE_IMAGES;

        // 内核把领域命令收敛成网关契约：默认值和空值处理集中在这里，避免各入口各自拼请求。
        ImageGenerationGatewayRequest request = ImageGenerationGatewayRequest.builder()
                .requestId(command.getRequestId())
                .prompt(StringUtils.trim(command.getPrompt()))
                .mode(mode)
                .fileNames(fileNames)
                .maskFileNames(maskFileNames)
                .fileName(StringUtils.trimToNull(command.getFileName()))
                .fileDescription(StringUtils.trimToNull(command.getFileDescription()))
                .model(StringUtils.trimToNull(command.getModel()))
                .size(StringUtils.defaultIfBlank(StringUtils.trim(command.getSize()), DEFAULT_IMAGE_SIZE))
                .n(command.getN() == null ? DEFAULT_BATCH_SIZE : command.getN())
                .timeoutSeconds(command.getTimeoutSeconds() == null ? DEFAULT_TIMEOUT_SECONDS : command.getTimeoutSeconds())
                .stream(Boolean.FALSE)
                .build();

        ImageGenerationGatewayResponse response = imageGenerationGateway.generate(request);
        // 网关只负责外部调用，内核再把不同提供方的文件 URL 归一成工作台可消费的文件模型。
        List<WorkspaceImageFile> files = normalizeFiles(response == null ? null : response.getFileInfo());

        return ImageGenerationExecutionResult.builder()
                .requestId(request.getRequestId())
                .prompt(request.getPrompt())
                .mode(StringUtils.defaultIfBlank(response == null ? null : response.getMode(), request.getMode()))
                .summary(StringUtils.defaultIfBlank(response == null ? null : response.getData(), "生成完成"))
                .size(request.getSize())
                .batchCount(request.getN())
                .sourceImageCount(request.getFileNames().size())
                .maskImageCount((int) request.getMaskFileNames().stream().filter(StringUtils::isNotBlank).count())
                .usedFallback(Boolean.TRUE.equals(response == null ? null : response.getUsedFallback()))
                .rawResponse(response == null ? null : response.getRawResponse())
                .files(files)
                .build();
    }

    private List<String> defaultList(List<String> values) {
        if (CollectionUtils.isEmpty(values)) {
            return Collections.emptyList();
        }
        List<String> normalized = new ArrayList<>(values.size());
        for (String value : values) {
            normalized.add(value == null ? "" : value.trim());
        }
        return normalized;
    }

    private List<WorkspaceImageFile> normalizeFiles(List<ImageGenerationGatewayFile> fileInfoList) {
        if (CollectionUtils.isEmpty(fileInfoList)) {
            return Collections.emptyList();
        }
        List<WorkspaceImageFile> files = new ArrayList<>(fileInfoList.size());
        for (ImageGenerationGatewayFile fileInfo : fileInfoList) {
            if (fileInfo == null) {
                continue;
            }
            files.add(WorkspaceImageFile.builder()
                    .fileName(fileInfo.getFileName())
                    .ossUrl(fileInfo.getOssUrl())
                    .domainUrl(fileInfo.getDomainUrl())
                    .downloadUrl(StringUtil.firstNonBlank(fileInfo.getDownloadUrl(), fileInfo.getOssUrl(), fileInfo.getDomainUrl()))
                    .previewUrl(StringUtil.firstNonBlank(fileInfo.getPreviewUrl(), fileInfo.getDomainUrl(), fileInfo.getDownloadUrl(), fileInfo.getOssUrl()))
                    .fileSize(fileInfo.getFileSize())
                    .mimeType(fileInfo.getMimeType())
                    .build());
        }
        return files;
    }
}
