package org.wwz.ai.test.domain;

import com.alibaba.fastjson.JSONObject;
import org.apache.commons.lang3.StringUtils;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.adapter.port.FileArtifactPort;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactSource;
import org.wwz.ai.domain.agent.runtime.llm.content.ResourceLinkBlock;
import org.wwz.ai.domain.agent.runtime.printer.Printer;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.types.agent.config.ImageGenerationProperties;
import org.wwz.ai.domain.agent.runtime.tool.common.ImageGenerationTool;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.ImageGenerationToolOutput;
import org.wwz.ai.domain.agent.image.model.ImageGenerationExecuteCommand;
import org.wwz.ai.domain.agent.image.model.ImageGenerationExecutionResult;
import org.wwz.ai.domain.agent.image.model.WorkspaceImageFile;
import org.wwz.ai.domain.agent.image.service.IImageGenerationExecutionKernel;
import org.wwz.ai.test.domain.support.CuteRuntimeTestSupport;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * image_generation typed output 回归。
 */
public class ImageGenerationToolTest {

    @Test
    public void shouldUseSharedKernelAndReturnRichStructuredOutput() throws Exception {
        Path workspace = newHomeRoot("cute-image-structured-ws");
        FileArtifactPort fileArtifactPort = Mockito.mock(FileArtifactPort.class);
        Mockito.when(fileArtifactPort.openStream(
                        Mockito.eq("https://file.example.com/poster.png"),
                        Mockito.eq(60L),
                        Mockito.eq(32L * 1024 * 1024)))
                .thenAnswer(inv -> new java.io.ByteArrayInputStream(new byte[]{1, 2, 3}));
        IImageGenerationExecutionKernel kernel = Mockito.mock(IImageGenerationExecutionKernel.class);
        ArgumentCaptor<ImageGenerationExecuteCommand> commandCaptor = ArgumentCaptor.forClass(ImageGenerationExecuteCommand.class);
        Mockito.when(kernel.execute(commandCaptor.capture())).thenReturn(ImageGenerationExecutionResult.builder()
                .requestId("session-image-001")
                .prompt("生成活动海报")
                .mode("images")
                .summary("已生成图片文件：poster.png")
                .size("1536x1024")
                .batchCount(1)
                .sourceImageCount(0)
                .maskImageCount(0)
                .usedFallback(true)
                .files(List.of(WorkspaceImageFile.builder()
                        .fileName("poster.png")
                        .ossUrl("https://file.example.com/poster.png")
                        .domainUrl("https://file.example.com/preview/poster.png")
                        .downloadUrl("https://file.example.com/poster.png")
                        .previewUrl("https://file.example.com/preview/poster.png")
                        .fileSize(256L)
                        .mimeType("image/png")
                        .build()))
                .build());

        CuteConfig cuteConfig = buildConfig();
        RecordingPrinter printer = new RecordingPrinter();
        ToolCollection toolCollection = new ToolCollection();
        AgentContext context = AgentContext.builder()
                .requestId("req-image-001")
                .sessionId("session-image-001")
                .query("生成活动海报")
                .isStream(true)
                .printer(printer)
                .toolCollection(toolCollection)
                .userId("1").workspaceRoot("home:1")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(cuteConfig, kernel, CuteRuntimeTestSupport.testEnvironment(), null, null, buildImageGenerationProperties())
                        .toBuilder()
                        .fileArtifactPort(fileArtifactPort)
                        .homeFileClient(homeClientFor(workspace))
                        .build())
                .build();
        toolCollection.setAgentContext(context);

        ImageGenerationTool tool = new ImageGenerationTool();
        Map<?, ?> schemaProperties = (Map<?, ?>) tool.toParams().get("properties");
        Assert.assertFalse(schemaProperties.containsKey("model"));
        Assert.assertFalse(schemaProperties.containsKey("n"));
        Assert.assertFalse(schemaProperties.containsKey("mode"));
        Assert.assertTrue(schemaProperties.containsKey("fileName"));
        Assert.assertEquals(List.of("prompt", "fileName"), tool.toParams().get("required"));
        ToolArtifactSource artifactSource = ToolArtifactSource.builder()
                .sessionId(context.getSessionId())
                .requestId(context.getRequestId())
                .toolCallId("call-image-001")
                .toolName("image_generation")
                .build();

        ToolResultPayload payload;
        context.bindCurrentToolArtifactSource(artifactSource);
        try {
            payload = (ToolResultPayload) tool.execute(JSONObject.parseObject("""
                    {"prompt":"生成活动海报","n":2,"size":"1536x1024","fileName":"output/poster.png"}
                    """), context);
        } finally {
            context.clearCurrentToolArtifactSource();
        }

        ImageGenerationToolOutput structuredOutput = (ImageGenerationToolOutput) payload.getStructuredOutput();
        Assert.assertTrue(String.valueOf(payload.getLlmData()).contains("poster.png"));
        Assert.assertNotNull(payload.getModelContent());
        Assert.assertTrue(payload.getModelContent().text().contains("已生成图片文件"));
        // 模型通道只给 Home 相对路径：签名 URL 不进 modelContent / llmData，
        // 否则模型会把长签名 URL 原样贴进终答正文。
        Assert.assertTrue(payload.getModelContent().blocks().stream()
                .filter(ResourceLinkBlock.class::isInstance)
                .map(ResourceLinkBlock.class::cast)
                .anyMatch(link -> "output/poster.png".equals(link.getUri())
                        && "poster.png".equals(link.getName())));
        Assert.assertFalse(payload.getModelContent().toJson().contains("ticket="));
        Assert.assertFalse(String.valueOf(payload.getLlmData()).contains("ticket="));
        // 账本/前端通道不变：structuredOutput.fileRefs 仍带签名 previewUrl。
        Assert.assertTrue(structuredOutput.getFileRefs().get(0).getPreviewUrl().contains("ticket="));
        Assert.assertNotNull(structuredOutput);
        Assert.assertFalse(payload.getFailed());
        Assert.assertEquals("生成活动海报", structuredOutput.getPrompt());
        Assert.assertEquals("1536x1024", structuredOutput.getSize());
        Assert.assertEquals(Integer.valueOf(1), structuredOutput.getBatchCount());
        Assert.assertTrue(structuredOutput.getUsedFallback());
        Assert.assertFalse(structuredOutput.getFileRefs().isEmpty());
        Assert.assertEquals(List.of("file"), printer.messageTypes());
        Assert.assertTrue(printer.lastMessage() instanceof Map<?, ?>);
        Map<?, ?> fileMessage = (Map<?, ?>) printer.lastMessage();
        Assert.assertEquals("call-image-001", fileMessage.get("toolCallId"));
        Assert.assertEquals("image_generation", fileMessage.get("toolName"));
        Assert.assertEquals(1, context.getVisibleArtifactFiles().size());
        Assert.assertEquals("poster.png", context.getVisibleArtifactFiles().get(0).getFileName());
        Assert.assertEquals("output/poster.png", context.getVisibleArtifactFiles().get(0).getRelativePath());
        Assert.assertTrue(Files.isRegularFile(workspace.resolve("output/poster.png")));

        ImageGenerationExecuteCommand command = commandCaptor.getValue();
        Assert.assertEquals("home-1", command.getRequestId());
        Assert.assertNull(command.getModel());
        Assert.assertEquals(Integer.valueOf(900), command.getTimeoutSeconds());
        Assert.assertEquals(Integer.valueOf(1), command.getN());
    }

    @Test
    public void shouldWriteGeneratedImageToRequestedWorkspacePathAndExposeRelativePath() throws Exception {
        Path workspace = newHomeRoot("cute-image-write-ws");
        byte[] imageBytes = new byte[]{1, 2, 3, 4};
        FileArtifactPort fileArtifactPort = Mockito.mock(FileArtifactPort.class);
        Mockito.when(fileArtifactPort.openStream(
                        Mockito.eq("https://file.example.com/download/poster.png"),
                        Mockito.eq(60L),
                        Mockito.eq(32L * 1024 * 1024)))
                .thenAnswer(inv -> new java.io.ByteArrayInputStream(imageBytes));
        IImageGenerationExecutionKernel kernel = Mockito.mock(IImageGenerationExecutionKernel.class);
        ArgumentCaptor<ImageGenerationExecuteCommand> commandCaptor = ArgumentCaptor.forClass(ImageGenerationExecuteCommand.class);
        List<WorkspaceImageFile> files = List.of(WorkspaceImageFile.builder()
                .fileName("poster.png")
                .ossUrl("https://file.example.com/poster.png")
                .domainUrl("https://file.example.com/preview/poster.png")
                .downloadUrl("https://file.example.com/download/poster.png")
                .previewUrl("https://file.example.com/preview/poster.png")
                .fileSize(256L)
                .mimeType("image/png")
                .build());
        Mockito.when(kernel.execute(commandCaptor.capture())).thenReturn(ImageGenerationExecutionResult.builder()
                .requestId("session-image-write-001")
                .prompt("生成海报")
                .mode("images")
                .summary("已生成图片文件：poster.png")
                .size("1024x1024")
                .batchCount(1)
                .sourceImageCount(0)
                .maskImageCount(0)
                .usedFallback(false)
                .files(files)
                .build());

        JSONObject params = new JSONObject();
        params.put("prompt", "生成海报");
        params.put("fileName", "output/design/poster.png");
        ExecutionOutcome outcome = executeWithFileArtifactPort(workspace, kernel, fileArtifactPort, params);

        Assert.assertFalse(outcome.payload().getFailed());
        Path written = workspace.resolve("output/design/poster.png");
        Assert.assertTrue(Files.isRegularFile(written));
        Assert.assertArrayEquals(imageBytes, Files.readAllBytes(written));
        Assert.assertEquals("poster.png", commandCaptor.getValue().getFileName());
        Assert.assertEquals(Integer.valueOf(1), commandCaptor.getValue().getN());

        Assert.assertEquals("output/design/poster.png", files.get(0).getRelativePath());
        Assert.assertEquals(Long.valueOf(imageBytes.length), files.get(0).getFileSize());
        Map<String, Object> llmData = (Map<String, Object>) outcome.payload().getLlmData();
        List<Map<String, Object>> produced = (List<Map<String, Object>>) llmData.get("produced_files");
        Assert.assertEquals("output/design/poster.png", produced.get(0).get("relative_path"));
        Assert.assertEquals("poster.png", produced.get(0).get("file_name"));
        Assert.assertFalse("produced_files 不得带签名 URL 给模型", produced.get(0).containsKey("url"));
        Assert.assertTrue(String.valueOf(llmData.get("hint")).contains("relative_path"));
        Assert.assertTrue(outcome.payload().getModelContent().text().contains("output/design/poster.png"));

        ImageGenerationToolOutput structuredOutput = (ImageGenerationToolOutput) outcome.payload().getStructuredOutput();
        Assert.assertEquals("output/design/poster.png", structuredOutput.getFileRefs().get(0).getRelativePath());
        Assert.assertEquals("output/design/poster.png",
                outcome.context().getVisibleArtifactFiles().get(0).getRelativePath());
    }

    @Test
    public void shouldAppendGeneratedExtensionWhenRequestedFileNameHasNoExtension() throws Exception {
        Path workspace = newHomeRoot("cute-image-write-ext-ws");
        byte[] imageBytes = new byte[]{9, 8, 7};
        FileArtifactPort fileArtifactPort = Mockito.mock(FileArtifactPort.class);
        Mockito.when(fileArtifactPort.openStream(
                        Mockito.eq("https://file.example.com/download/cat.png"),
                        Mockito.eq(60L),
                        Mockito.eq(32L * 1024 * 1024)))
                .thenAnswer(inv -> new java.io.ByteArrayInputStream(imageBytes));
        IImageGenerationExecutionKernel kernel = Mockito.mock(IImageGenerationExecutionKernel.class);
        ArgumentCaptor<ImageGenerationExecuteCommand> commandCaptor = ArgumentCaptor.forClass(ImageGenerationExecuteCommand.class);
        List<WorkspaceImageFile> files = List.of(WorkspaceImageFile.builder()
                .fileName("cat.png")
                .downloadUrl("https://file.example.com/download/cat.png")
                .previewUrl("https://file.example.com/preview/cat.png")
                .mimeType("image/png")
                .build());
        Mockito.when(kernel.execute(commandCaptor.capture())).thenReturn(ImageGenerationExecutionResult.builder()
                .requestId("session-image-write-ext-001")
                .prompt("画一只猫")
                .mode("images")
                .summary("已生成图片文件：cat.png")
                .batchCount(1)
                .files(files)
                .build());

        JSONObject params = new JSONObject();
        params.put("prompt", "画一只猫");
        params.put("fileName", "output/cat");
        ExecutionOutcome outcome = executeWithFileArtifactPort(workspace, kernel, fileArtifactPort, params);

        Assert.assertFalse(outcome.payload().getFailed());
        Assert.assertEquals("cat", commandCaptor.getValue().getFileName());
        Assert.assertTrue(Files.isRegularFile(workspace.resolve("output/cat.png")));
        Assert.assertEquals("output/cat.png", files.get(0).getRelativePath());
    }

    @Test
    public void shouldRejectInvalidOutputPathsBeforeGeneration() throws Exception {
        Path workspace = newHomeRoot("cute-image-invalid-ws");
        for (String fileName : List.of("../escape.png", "/tmp/escape.png", "C:/escape.png",
                "output/", "skills/foo.png", "bad|name.png")) {
            IImageGenerationExecutionKernel kernel = Mockito.mock(IImageGenerationExecutionKernel.class);
            FileArtifactPort fileArtifactPort = Mockito.mock(FileArtifactPort.class);
            JSONObject params = new JSONObject();
            params.put("prompt", "画一只猫");
            params.put("fileName", fileName);

            ExecutionOutcome outcome = executeWithFileArtifactPort(workspace, kernel, fileArtifactPort, params);

            Assert.assertTrue("expected failure for " + fileName, outcome.payload().getFailed());
            Mockito.verifyNoInteractions(kernel);
            Mockito.verifyNoInteractions(fileArtifactPort);
        }
        Assert.assertTrue(Files.notExists(workspace.resolve("escape.png")));
        Assert.assertTrue(Files.notExists(workspace.resolve("output")));
        Assert.assertTrue(Files.notExists(workspace.resolve("skills")));
    }

    @Test
    public void shouldFailClosedWhenFileNameRequestedWithoutWorkspace() {
        IImageGenerationExecutionKernel kernel = Mockito.mock(IImageGenerationExecutionKernel.class);
        Mockito.when(kernel.execute(Mockito.any(ImageGenerationExecuteCommand.class)))
                .thenReturn(ImageGenerationExecutionResult.builder()
                        .requestId("session-image-no-ws")
                        .prompt("画一只猫")
                        .mode("images")
                        .summary("已生成图片文件：cat.png")
                        .batchCount(1)
                        .files(List.of(WorkspaceImageFile.builder()
                                .fileName("cat.png")
                                .downloadUrl("https://file.example.com/download/cat.png")
                                .mimeType("image/png")
                                .build()))
                        .build());
        FileArtifactPort fileArtifactPort = Mockito.mock(FileArtifactPort.class);
        JSONObject params = new JSONObject();
        params.put("prompt", "画一只猫");
        params.put("fileName", "output/cat.png");

        ExecutionOutcome outcome = executeWithFileArtifactPort(null, kernel, fileArtifactPort, params);

        Assert.assertTrue(outcome.payload().getFailed());
        Assert.assertTrue(String.valueOf(outcome.payload().getErrorMsg()).contains("工作区"));
        Mockito.verifyNoInteractions(fileArtifactPort);
        Assert.assertTrue(outcome.context().getVisibleArtifactFiles().isEmpty());
        Assert.assertTrue(outcome.printer().messageTypes().isEmpty());
    }

    @Test
    public void shouldKeepMissingGeneratedFileFailureForNullAndEmptyLists() throws Exception {
        Path workspace = newHomeRoot("cute-image-empty-files-ws");
        JSONObject params = new JSONObject();
        params.put("prompt", "画一只猫");
        params.put("fileName", "output/cat.png");

        List<List<WorkspaceImageFile>> fileLists = new ArrayList<>();
        fileLists.add(null);
        fileLists.add(List.of());
        for (List<WorkspaceImageFile> files : fileLists) {
            IImageGenerationExecutionKernel kernel = Mockito.mock(IImageGenerationExecutionKernel.class);
            Mockito.when(kernel.execute(Mockito.any(ImageGenerationExecuteCommand.class)))
                    .thenReturn(ImageGenerationExecutionResult.builder()
                            .summary("图片生成完成")
                            .files(files)
                            .build());
            FileArtifactPort fileArtifactPort = Mockito.mock(FileArtifactPort.class);

            ExecutionOutcome outcome = executeWithFileArtifactPort(workspace, kernel, fileArtifactPort, params);

            Assert.assertTrue(outcome.payload().getFailed());
            Assert.assertTrue(String.valueOf(outcome.payload().getErrorMsg()).contains("图片生成未返回文件"));
            ImageGenerationToolOutput structuredOutput =
                    (ImageGenerationToolOutput) outcome.payload().getStructuredOutput();
            Assert.assertNotNull(structuredOutput);
            Assert.assertTrue(structuredOutput.getFileRefs().isEmpty());
            Assert.assertTrue(outcome.context().getVisibleArtifactFiles().isEmpty());
            Assert.assertTrue(outcome.printer().messageTypes().isEmpty());
            Mockito.verifyNoInteractions(fileArtifactPort);
        }
    }

    @Test
    public void shouldRejectMissingFileNameBeforeCallingKernel() throws Exception {
        Path workspace = newHomeRoot("cute-image-missing-name-ws");
        IImageGenerationExecutionKernel kernel = Mockito.mock(IImageGenerationExecutionKernel.class);
        FileArtifactPort fileArtifactPort = Mockito.mock(FileArtifactPort.class);
        JSONObject params = new JSONObject();
        params.put("prompt", "画一只猫");

        ExecutionOutcome outcome = executeWithFileArtifactPort(workspace, kernel, fileArtifactPort, params);

        Assert.assertTrue(outcome.payload().getFailed());
        Assert.assertTrue(String.valueOf(outcome.payload().getErrorMsg()).contains("fileName"));
        Mockito.verifyNoInteractions(kernel, fileArtifactPort);
    }

    @Test
    public void shouldPassReferenceImagesToKernelForModeDerivation() throws Exception {
        Assert.assertTrue(executeCapturing(List.of(), "req-image-mode-1", "session-image-mode-1", null)
                .getFileNames().isEmpty());

        Path workspace = newHomeRoot("cute-image-mode-ws");
        Files.writeString(workspace.resolve("cat.png"), "cat-bytes");
        Assert.assertEquals(1,
                executeCapturing(List.of("cat.png"), "req-image-mode-2", "session-image-mode-2",
                        workspace.toString()).getFileNames().size());
    }

    @Test
    public void shouldRejectMaskWithoutReferenceImagesBeforeCallingKernel() throws Exception {
        Path workspace = newHomeRoot("cute-image-mask-only-ws");
        IImageGenerationExecutionKernel kernel = Mockito.mock(IImageGenerationExecutionKernel.class);
        FileArtifactPort fileArtifactPort = Mockito.mock(FileArtifactPort.class);
        JSONObject params = new JSONObject();
        params.put("prompt", "修改图片");
        params.put("fileName", "output/edited.png");
        params.put("maskFileNames", List.of("mask.png"));

        ExecutionOutcome outcome = executeWithFileArtifactPort(workspace, kernel, fileArtifactPort, params);

        Assert.assertTrue(outcome.payload().getFailed());
        Assert.assertTrue(String.valueOf(outcome.payload().getErrorMsg()).contains("maskFileNames"));
        Mockito.verifyNoInteractions(kernel, fileArtifactPort);
    }

    @Test
    public void shouldReadWorkspaceRelativePathAsDataUrl() throws Exception {
        Path workspace = newHomeRoot("cute-image-ws-root");
        Files.writeString(workspace.resolve("cat.png"), "cat-bytes");

        List<String> resolved = executeCapturing(List.of("cat.png"), "req-image-ws-1", "session-image-ws-1",
                workspace.toString()).getFileNames();

        Assert.assertEquals(1, resolved.size());
        Assert.assertTrue(resolved.get(0).startsWith("data:image/png;base64,"));
        Assert.assertEquals(
                Base64.getEncoder().encodeToString("cat-bytes".getBytes(StandardCharsets.UTF_8)),
                StringUtils.substringAfter(resolved.get(0), "base64,")
        );
    }

    @Test
    public void shouldKeepSubDirectoryPathWhenReadingWorkspaceImage() throws Exception {
        Path workspace = newHomeRoot("cute-image-ws-subdir");
        Files.createDirectories(workspace.resolve("output"));
        Files.writeString(workspace.resolve("cat.png"), "root-image");
        Files.writeString(workspace.resolve("output/cat.png"), "subdir-image");

        List<String> resolved = executeCapturing(List.of("output/cat.png"), "req-image-ws-2", "session-image-ws-2",
                workspace.toString()).getFileNames();

        Assert.assertEquals(1, resolved.size());
        Assert.assertEquals(
                Base64.getEncoder().encodeToString("subdir-image".getBytes(StandardCharsets.UTF_8)),
                StringUtils.substringAfter(resolved.get(0), "base64,")
        );
    }

    @Test
    public void shouldRejectPathTraversalAndAbsolutePathFromImageReference() throws Exception {
        // 越界与绝对路径都走不到本地读取，最终保留原值交给下游报错
        for (String reference : List.of("../../etc/passwd", "/etc/passwd")) {
            List<String> resolved = executeCapturing(List.of(reference), "req-image-ws-3", "session-image-ws-3", null)
                    .getFileNames();
            Assert.assertEquals(List.of(reference), resolved);
        }
    }

    @Test
    public void shouldPassThroughNetworkUrlAndDataUrlUnchanged() throws Exception {
        List<String> refs = List.of(
                "https://example.com/a.png",
                "data:image/png;base64,xxx"
        );
        Assert.assertEquals(refs,
                executeCapturing(refs, "req-image-ws-4", "session-image-ws-4", null).getFileNames());
    }

    @Test
    public void shouldKeepOriginalValueWhenWorkspaceImageMissing() throws Exception {
        // 工作区内不存在：保留原值，由下游报出明确错误，不静默吞掉
        Assert.assertEquals(List.of("missing.png"),
                executeCapturing(List.of("missing.png"), "req-image-ws-5", "session-image-ws-5", null).getFileNames());
    }

    /** 以给定引用执行工具，捕获发给下游内核的命令；workspaceRoot 为 null 时取临时目录。 */
    private ImageGenerationExecuteCommand executeCapturing(List<String> references,
                                                           String requestId,
                                                           String sessionId,
                                                           String workspaceRootOverride) throws Exception {
        IImageGenerationExecutionKernel kernel = Mockito.mock(IImageGenerationExecutionKernel.class);
        ArgumentCaptor<ImageGenerationExecuteCommand> commandCaptor = ArgumentCaptor.forClass(ImageGenerationExecuteCommand.class);
        Mockito.when(kernel.execute(commandCaptor.capture())).thenReturn(ImageGenerationExecutionResult.builder()
                .requestId(sessionId)
                .prompt("图片编辑")
                .mode("edits")
                .summary("图片编辑完成")
                .batchCount(1)
                .usedFallback(false)
                .files(List.of(WorkspaceImageFile.builder()
                        .fileName("edited.png")
                        .domainUrl("https://file.example.com/preview/edited.png")
                        .downloadUrl("https://file.example.com/download/edited.png")
                        .fileSize(128L)
                        .mimeType("image/png")
                        .build()))
                .build());

        CuteConfig cuteConfig = buildConfig();
        RecordingPrinter printer = new RecordingPrinter();
        ToolCollection toolCollection = new ToolCollection();
        FileArtifactPort fileArtifactPort = Mockito.mock(FileArtifactPort.class);
        Mockito.when(fileArtifactPort.openStream(
                        Mockito.eq("https://file.example.com/download/edited.png"),
                        Mockito.eq(60L),
                        Mockito.eq(32L * 1024 * 1024)))
                .thenAnswer(inv -> new java.io.ByteArrayInputStream(new byte[]{9, 9, 9}));
        String workspaceRoot = workspaceRootOverride == null
                ? newHomeRoot("cute-image-ws").toString()
                : workspaceRootOverride;
        AgentContext context = AgentContext.builder()
                .requestId(requestId)
                .sessionId(sessionId)
                .query("图片编辑")
                .isStream(true)
                .printer(printer)
                .toolCollection(toolCollection)
                .userId("1").workspaceRoot("home:1")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(cuteConfig, kernel, CuteRuntimeTestSupport.testEnvironment(), null, null, buildImageGenerationProperties())
                        .toBuilder()
                        .fileArtifactPort(fileArtifactPort)
                        .homeFileClient(homeClientFor(Path.of(workspaceRoot)))
                        .build())
                .build();
        toolCollection.setAgentContext(context);

        context.bindCurrentToolArtifactSource(ToolArtifactSource.builder()
                .sessionId(sessionId)
                .requestId(requestId)
                .toolCallId("call-" + requestId)
                .toolName("image_generation")
                .build());
        try {
            JSONObject params = new JSONObject();
            params.put("prompt", "图片编辑");
            params.put("fileNames", references);
            params.put("fileName", "output/edited.png");
            Assert.assertFalse(((ToolResultPayload) new ImageGenerationTool().execute(params, context)).getFailed());
        } finally {
            context.clearCurrentToolArtifactSource();
        }
        return commandCaptor.getValue();
    }

    private ExecutionOutcome executeWithFileArtifactPort(Path workspaceRoot,
                                                         IImageGenerationExecutionKernel kernel,
                                                         FileArtifactPort fileArtifactPort,
                                                         JSONObject params) {
        CuteConfig cuteConfig = buildConfig();
        RecordingPrinter printer = new RecordingPrinter();
        ToolCollection toolCollection = new ToolCollection();
        org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies dependencies = CuteRuntimeTestSupport
                .runtimeDependencies(cuteConfig, kernel, CuteRuntimeTestSupport.testEnvironment(), null, null,
                        buildImageGenerationProperties())
                .toBuilder()
                .fileArtifactPort(fileArtifactPort)
                .homeFileClient(workspaceRoot == null ? null : homeClientFor(workspaceRoot))
                .build();
        AgentContext context = AgentContext.builder()
                .requestId("req-image-write")
                .sessionId("session-image-write")
                .query("生成图片")
                .isStream(true)
                .printer(printer)
                .toolCollection(toolCollection)
                .userId(workspaceRoot == null ? null : "1")
                .workspaceRoot(workspaceRoot == null ? null : "home:1")
                .runtimeDependencies(dependencies)
                .build();
        toolCollection.setAgentContext(context);
        context.bindCurrentToolArtifactSource(ToolArtifactSource.builder()
                .sessionId(context.getSessionId())
                .requestId(context.getRequestId())
                .toolCallId("call-image-write")
                .toolName("image_generation")
                .build());
        try {
            ToolResultPayload payload = (ToolResultPayload) new ImageGenerationTool().execute(params, context);
            return new ExecutionOutcome(payload, context, printer);
        } finally {
            context.clearCurrentToolArtifactSource();
        }
    }

    /** Home 根夹具：<tmp>/1/home，生成图 relativePath 相对此根（迁移前口径）。 */
    private static Path newHomeRoot(String prefix) throws Exception {
        return Files.createDirectories(
                Files.createTempDirectory(prefix).resolve("1/home"));
    }

    private static org.wwz.ai.test.support.FsHomeClient homeClientFor(Path homeRoot) {
        return new org.wwz.ai.test.support.FsHomeClient(
                homeRoot.getParent().getParent());
    }

    private record ExecutionOutcome(ToolResultPayload payload, AgentContext context, RecordingPrinter printer) {
    }

    private CuteConfig buildConfig() {
        return new CuteConfig();
    }

    /** image_* 已从 CuteConfig 拆到 ImageGenerationProperties；codeInterpreterUrl 仍在 CuteConfig。 */
    private static ImageGenerationProperties buildImageGenerationProperties() {
        return ImageGenerationProperties.builder()
                .baseUrl("https://image-provider.example")
                .apiKey("test-key")
                .model("gpt-image-2.5-flare")
                .build();
    }

    private static class RecordingPrinter implements Printer {
        private final List<String> messageTypes = new ArrayList<>();
        private final AtomicReference<Object> lastMessage = new AtomicReference<>();

        @Override
        public void send(String messageId, String messageType, Object message, String digitalEmployee, Boolean isFinal) {
            messageTypes.add(messageType);
            lastMessage.set(message);
        }

        @Override
        public void send(String messageId, String messageType, Object message, Map<String, Object> extraResultMap, String digitalEmployee, Boolean isFinal) {
            messageTypes.add(messageType);
            lastMessage.set(message);
        }

        @Override
        public void send(String messageType, Object message) {
            messageTypes.add(messageType);
            lastMessage.set(message);
        }

        @Override
        public void send(String messageType, Object message, String digitalEmployee) {
            messageTypes.add(messageType);
            lastMessage.set(message);
        }

        @Override
        public void send(String messageId, String messageType, Object message, Boolean isFinal) {
            messageTypes.add(messageType);
            lastMessage.set(message);
        }

        @Override
        public void sendWithResultMap(String messageId, String messageType, Object message, Map<String, Object> extraResultMap, Boolean isFinal) {
            messageTypes.add(messageType);
            lastMessage.set(message);
        }

        @Override
        public void sendWithResultMap(String messageType, Object message, Map<String, Object> extraResultMap) {
            messageTypes.add(messageType);
            lastMessage.set(message);
        }

        @Override
        public void close() {
        }

        @Override
        public void updateAgentType(org.wwz.ai.domain.agent.runtime.enums.AgentType agentType) {
        }

        private List<String> messageTypes() {
            return messageTypes;
        }

        private Object lastMessage() {
            return lastMessage.get();
        }
    }
}
