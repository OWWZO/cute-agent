package org.wwz.ai.test.spring.ai;

import org.wwz.ai.test.support.FsHomeClient;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.llm.content.ImageBlock;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
import java.io.ByteArrayOutputStream;

/**
 * 图片读取护栏：20MB 输入、5MB base64，本轮原图透传，不缩放、不压缩。
 */
public class WorkspaceReadImageLimitTest {

    private Path workspaceRoot;
    private WorkspaceReadTool readTool;
    private AgentContext agentContext;

    @Before
    public void setUp() throws Exception {
        workspaceRoot = Files.createDirectories(Files.createTempDirectory("cute-ws-image-limit").resolve("1/home/workspace"));
        WorkspaceRuntimeOptions options = WorkspaceRuntimeOptions.builder()
                .enabled(true)
                .homeRoot(workspaceRoot.getParent().getParent().getParent().toString())
                .build();
        WorkspaceService service = new WorkspaceService(options, new WorkspacePathGuard(), null,
                new SkillVirtualPaths(SkillRuntimeOptions.builder().enabled(false).build()));
        service.setHomeFileClient(new FsHomeClient(workspaceRoot.getParent().getParent().getParent()));
        readTool = new WorkspaceReadTool(service, options);
        agentContext = AgentContext.builder()
                .requestId("req-image-limit")
                .sessionId("session-image-limit")
                .userId("1").workspaceRoot("home:1")
                .supportsImage(true)
                .build();
    }

    @Test
    public void loadsSmallImageAsMultimodalContentWithoutChangingBytes() throws Exception {
        byte[] png = Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");
        Files.write(workspaceRoot.resolve("small.png"), png);

        ToolResultPayload payload = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "small.png"), agentContext);

        ImageBlock imageBlock = firstImageBlock(payload);
        Assert.assertNotNull(imageBlock);
        Assert.assertTrue(imageBlock.getDataUrl().startsWith("data:image/png;base64,"));
        Assert.assertEquals("image/png", imageBlock.getMediaType());
        Assert.assertNotEquals(Boolean.TRUE, payload.getFailed());
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals(Base64.getEncoder().encodeToString(png), data.get("base64"));
        Assert.assertEquals(png.length, data.get("originalSize"));
        Assert.assertEquals(png.length, data.get("transformedSize"));
        Assert.assertEquals(Boolean.FALSE, data.get("resized"));
        Assert.assertEquals(Boolean.FALSE, data.get("compressed"));
        Assert.assertEquals("original", data.get("compressionStrategy"));
        Assert.assertNotNull(data.get("dimensions"));
    }

    @Test
    public void refusesImageWhenModelDoesNotSupportImages() throws Exception {
        byte[] png = Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");
        Files.write(workspaceRoot.resolve("small.png"), png);
        AgentContext textOnly = AgentContext.builder()
                .requestId("req-image-text-only")
                .sessionId("session-image-limit")
                .userId("1").workspaceRoot("home:1")
                .build();

        ToolResultPayload payload = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "small.png"), textOnly);

        Assert.assertNull(firstImageBlock(payload));
        // 不支持读图是能力业务结果，不爆红
        Assert.assertEquals(Boolean.FALSE, payload.getFailed());
        Assert.assertEquals(Boolean.FALSE,
                ((Map<?, ?>) payload.getLlmData()).get("supported"));
        Assert.assertEquals("read_image_unsupported_model",
                ((Map<?, ?>) payload.getLlmData()).get("errorCode"));
    }

    @Test
    public void refusesOversizedImageWithoutReadingIt() throws Exception {
        long oversized = WorkspaceReadTool.READ_IMAGE_MAX_INPUT_BYTES + 1;
        Files.write(workspaceRoot.resolve("big.png"), new byte[(int) oversized]);

        ToolResultPayload payload = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "big.png"), agentContext);

        Assert.assertNull("超大图不得加载成多模态", firstImageBlock(payload));
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals("read_image_input_too_large", data.get("errorCode"));
        Assert.assertEquals(Boolean.TRUE, payload.getFailed());
        Assert.assertTrue(String.valueOf(data.get("message")).contains("20MB"));
    }

    @Test
    public void refusesImageWhoseBase64ExceedsLimit() throws Exception {
        int size = (int) (WorkspaceReadTool.READ_IMAGE_MAX_BASE64_BYTES * 3 / 4) + 16;
        Files.write(workspaceRoot.resolve("edge.png"), new byte[size]);

        ToolResultPayload payload = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "edge.png"), agentContext);

        Assert.assertNull(firstImageBlock(payload));
        Assert.assertEquals("read_image_base64_too_large",
                ((Map<?, ?>) payload.getLlmData()).get("errorCode"));
    }

    @Test
    public void rejectsCorruptImageAndExtensionMismatch() throws Exception {
        Files.write(workspaceRoot.resolve("broken.png"),
                "this is not an image".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        ToolResultPayload broken = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "broken.png"), agentContext);
        Assert.assertEquals(Boolean.TRUE, broken.getFailed());
        Assert.assertEquals("read_image_invalid",
                ((Map<?, ?>) broken.getLlmData()).get("errorCode"));
        Assert.assertNull(firstImageBlock(broken));

        byte[] png = Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");
        Files.write(workspaceRoot.resolve("wrong.jpg"), png);
        ToolResultPayload mismatch = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "wrong.jpg"), agentContext);
        Assert.assertEquals("read_image_invalid",
                ((Map<?, ?>) mismatch.getLlmData()).get("errorCode"));
    }

    @Test
    public void passesGifAndWebpThroughUnchanged() throws Exception {
        // 手工 1x1 GIF89a 字节：ImageIO.write("gif") 会命中 classpath 上
        // jai-imageio 的 GIF writer，对 1x1 ARGB 图在 PaletteBuilder 里 NPE，
        // 且是否命中取决于 SPI 注册顺序（flaky）。夹具字节与 webp 部分同理手工构造。
        byte[] gifRaw = Base64.getDecoder().decode(
                "R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7");
        ByteArrayOutputStream gifBytes = new ByteArrayOutputStream();
        gifBytes.write(gifRaw);
        Files.write(workspaceRoot.resolve("tiny.gif"), gifBytes.toByteArray());
        ToolResultPayload gif = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "tiny.gif"), agentContext);
        Assert.assertNotEquals(Boolean.TRUE, gif.getFailed());
        Assert.assertEquals("image/gif", ((Map<?, ?>) gif.getLlmData()).get("mimeType"));
        Assert.assertEquals(Base64.getEncoder().encodeToString(gifBytes.toByteArray()),
                ((Map<?, ?>) gif.getLlmData()).get("base64"));

        ByteArrayOutputStream webp = new ByteArrayOutputStream();
        webp.write(new byte[]{'R', 'I', 'F', 'F'});
        webp.write(new byte[]{12, 0, 0, 0});
        webp.write(new byte[]{'W', 'E', 'B', 'P'});
        webp.write(new byte[]{'V', 'P', '8', ' '});
        webp.write(new byte[]{0, 0, 0, 0});
        Files.write(workspaceRoot.resolve("tiny.webp"), webp.toByteArray());
        ToolResultPayload webpPayload = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "tiny.webp"), agentContext);
        Assert.assertNotEquals(Boolean.TRUE, webpPayload.getFailed());
        Map<?, ?> webpData = (Map<?, ?>) webpPayload.getLlmData();
        Assert.assertEquals("image/webp", webpData.get("mimeType"));
        Assert.assertEquals(Base64.getEncoder().encodeToString(webp.toByteArray()), webpData.get("base64"));
        Assert.assertEquals(Boolean.FALSE, webpData.get("compressed"));
        Assert.assertEquals(Boolean.FALSE, webpData.get("resized"));
    }

    private static ImageBlock firstImageBlock(ToolResultPayload payload) {
        if (payload.getModelContent() == null) {
            return null;
        }
        return payload.getModelContent().blocks().stream()
                .filter(ImageBlock.class::isInstance)
                .map(ImageBlock.class::cast)
                .findFirst()
                .orElse(null);
    }
}
