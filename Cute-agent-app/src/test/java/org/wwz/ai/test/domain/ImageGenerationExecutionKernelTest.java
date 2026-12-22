package org.wwz.ai.test.domain;

import com.alibaba.fastjson.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.image.port.ImageGenerationGatewayPort;
import org.wwz.ai.domain.agent.image.model.ImageGenerationExecuteCommand;
import org.wwz.ai.domain.agent.image.model.ImageGenerationExecutionResult;
import org.wwz.ai.domain.agent.image.model.ImageGenerationGatewayFile;
import org.wwz.ai.domain.agent.image.model.ImageGenerationGatewayRequest;
import org.wwz.ai.domain.agent.image.model.ImageGenerationGatewayResponse;
import org.wwz.ai.domain.agent.image.service.impl.ImageGenerationExecutionKernelImpl;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

public class ImageGenerationExecutionKernelTest {

    @Test
    public void test_executeNormalizesGatewayRequestAndResponse() {
        ImageGenerationGatewayPort gateway = Mockito.mock(ImageGenerationGatewayPort.class);
        AtomicReference<ImageGenerationGatewayRequest> captured = new AtomicReference<>();
        Mockito.when(gateway.generate(Mockito.any(ImageGenerationGatewayRequest.class)))
                .thenAnswer(invocation -> {
                    ImageGenerationGatewayRequest request = invocation.getArgument(0);
                    captured.set(request);
                    JSONObject rawResponse = new JSONObject();
                    rawResponse.put("traceId", "raw-1");
                    return ImageGenerationGatewayResponse.builder()
                            .requestId(request.getRequestId())
                            .mode("images")
                            .data("生成完成")
                            .usedFallback(true)
                            .rawResponse(rawResponse)
                            .fileInfo(List.of(
                                    ImageGenerationGatewayFile.builder()
                                            .fileName("poster.png")
                                            .domainUrl("https://file.example.com/poster.png")
                                            .fileSize(512L)
                                            .mimeType("image/png")
                                            .build()
                            ))
                            .build();
                });

        ImageGenerationExecutionKernelImpl kernel = new ImageGenerationExecutionKernelImpl(gateway);
        ImageGenerationExecutionResult result = kernel.execute(ImageGenerationExecuteCommand.builder()
                .requestId("req-kernel-001")
                .prompt(" 生成海报 ")
                .size("")
                .n(2)
                .model("gpt-image-1")
                .build());

        Assert.assertEquals("req-kernel-001", captured.get().getRequestId());
        Assert.assertEquals("生成海报", captured.get().getPrompt());
        Assert.assertEquals("images", captured.get().getMode());
        Assert.assertEquals("1024x1024", captured.get().getSize());
        Assert.assertEquals("gpt-image-1", captured.get().getModel());
        Assert.assertEquals(Integer.valueOf(900), captured.get().getTimeoutSeconds());
        Assert.assertEquals(Boolean.FALSE, captured.get().getStream());
        Assert.assertEquals(Integer.valueOf(2), result.getBatchCount());
        Assert.assertTrue(result.getUsedFallback());
        Assert.assertEquals("https://file.example.com/poster.png", result.getFiles().get(0).getPreviewUrl());
    }
}
