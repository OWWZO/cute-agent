package org.wwz.ai.test.spring.ai;

import org.wwz.ai.test.support.FsHomeClient;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.llm.content.ImageBlock;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentContextFactory;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRegistry;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.ToolObservationFormatter;
import org.wwz.ai.domain.agent.runtime.tool.ToolObservationSerializer;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceEditTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;

/**
 * 同 range + mtime 未变时 read 返回 file_unchanged；
 * 外部修改后 edit 要求重读。
 */
public class WorkspaceReadDedupTest {

    private static final String PNG_BASE64 =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=";

    private Path workspaceRoot;
    private Path targetFile;
    private AgentContext agentContext;
    private WorkspaceReadTool readTool;
    private WorkspaceEditTool editTool;

    @Before
    public void setUp() throws Exception {
        workspaceRoot = Files.createDirectories(Files.createTempDirectory("cute-ws-dedup").resolve("1/home/workspace"));
        targetFile = workspaceRoot.resolve("demo.txt");
        Files.writeString(targetFile, "alpha\nbeta\n", StandardCharsets.UTF_8);

        WorkspaceRuntimeOptions options = WorkspaceRuntimeOptions.builder()
                .enabled(true)
                .homeRoot(workspaceRoot.getParent().getParent().getParent().toString())
                .build();
        WorkspaceService service = new WorkspaceService(options, new WorkspacePathGuard(), null,
                new org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths(
                        org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions.builder().enabled(false).build()));
        service.setHomeFileClient(new FsHomeClient(workspaceRoot.getParent().getParent().getParent()));
        agentContext = AgentContext.builder()
                .requestId("req-dedup")
                .sessionId("session-dedup")
                .userId("1").workspaceRoot("home:1")
                .supportsImage(true)
                .build();
        readTool = new WorkspaceReadTool(service, options);
        editTool = new WorkspaceEditTool(service, options);
    }

    @Test
    public void shouldReturnUnchangedStubOnSameRangeAndMtime() {
        String first = String.valueOf(readTool.execute(
                Map.of("file_path", "demo.txt", "offset", 1, "limit", 20), agentContext));
        Assert.assertTrue(first.contains("alpha"));

        ToolResultPayload second = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "demo.txt", "offset", 1, "limit", 20), agentContext);
        Assert.assertEquals("file_unchanged", ((Map<?, ?>) second.getLlmData()).get("type"));
        Assert.assertEquals(WorkspaceReadTool.FILE_UNCHANGED_STUB,
                ToolObservationFormatter.format("workspace_read", second.getLlmData()));
    }

    @Test
    public void shouldRereadWhenSameMtimeSameSizeButContentChanged() throws Exception {
        readTool.execute(Map.of("file_path", "demo.txt", "offset", 1, "limit", 20), agentContext);
        java.nio.file.attribute.FileTime mtime = Files.getLastModifiedTime(targetFile);
        // 同 size 改内容并把 mtime 拨回：只比 mtime+size 会误报 unchanged。
        Files.writeString(targetFile, "omega\nzeta\n", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(targetFile, mtime);

        ToolResultPayload second = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "demo.txt", "offset", 1, "limit", 20), agentContext);
        Assert.assertEquals("text", ((Map<?, ?>) second.getLlmData()).get("type"));
        Assert.assertTrue(String.valueOf(second.getLlmData()).contains("omega"));
    }

    @Test
    public void shouldRereadWhenRangeDiffers() {
        readTool.execute(Map.of("file_path", "demo.txt", "offset", 1, "limit", 1), agentContext);
        String second = String.valueOf(readTool.execute(
                Map.of("file_path", "demo.txt", "offset", 1, "limit", 20), agentContext));
        Assert.assertFalse(second.contains("file_unchanged"));
        Assert.assertTrue(second.contains("beta") || second.contains("alpha"));
    }

    @Test
    public void shouldNotReuseParentReadStateInSubAgent() {
        readTool.execute(Map.of("file_path", "demo.txt", "offset", 1, "limit", 20), agentContext);

        ToolCollection childTools = new ToolCollection();
        childTools.addTool(readTool);
        AgentContext child = SubAgentContextFactory.create(
                agentContext,
                "inspect demo.txt",
                "inspect file",
                childTools,
                "child-read-1",
                SubAgentRegistry.TYPE_GENERAL_PURPOSE);
        childTools.setAgentContext(child);

        ToolResultPayload childPayload = (ToolResultPayload) childTools.execute(
                "workspace_read", Map.of("file_path", "demo.txt", "offset", 1, "limit", 20), child);
        Assert.assertEquals("text", ((Map<?, ?>) childPayload.getLlmData()).get("type"));
        Assert.assertEquals("1\talpha\n2\tbeta\n3\t",
                ToolObservationFormatter.format("workspace_read", childPayload.getLlmData()));
    }

    @Test
    public void shouldNotReuseParentReadStateInParallelFork() {
        readTool.execute(Map.of("file_path", "demo.txt", "offset", 1, "limit", 20), agentContext);

        AgentContext child = agentContext.forkForParallelTask("inspect file");
        Assert.assertFalse(child.hasWorkspaceFileBeenRead(targetFile.toAbsolutePath().normalize().toString()));
    }

    @Test
    public void shouldRequireRereadWhenFileChangedBeforeEdit() throws Exception {
        readTool.execute(Map.of("file_path", "demo.txt"), agentContext);
        Thread.sleep(5);
        Files.writeString(targetFile, "alpha\nbeta\nchanged\n", StandardCharsets.UTF_8);

        String editResult = String.valueOf(editTool.execute(Map.of(
                "file_path", "demo.txt",
                "old_string", "beta",
                "new_string", "BETA"
        ), agentContext));
        Assert.assertTrue(editResult.contains("modified since read") || editResult.contains("Read it again"));
    }

    @Test
    public void shouldReturnTextMetadataAndImageContentBlock() throws Exception {
        ToolResultPayload textPayload = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "demo.txt", "offset", 2, "limit", 1), agentContext);
        Assert.assertTrue(textPayload.getLlmData() instanceof Map<?, ?>);
        Map<?, ?> textData = (Map<?, ?>) textPayload.getLlmData();
        Assert.assertEquals("text", textData.get("type"));
        Assert.assertEquals(2L, textData.get("startLine"));
        Assert.assertEquals("beta", textData.get("content"));
        Assert.assertFalse(textData.containsKey("file"));

        byte[] png = Base64.getDecoder().decode(PNG_BASE64);
        Path image = workspaceRoot.resolve("pixel.png");
        Files.write(image, png);
        ToolResultPayload payload = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "pixel.png"), agentContext);
        ImageBlock imageBlock = firstImageBlock(payload);
        Assert.assertNotNull(imageBlock);
        Assert.assertTrue(imageBlock.getDataUrl().startsWith("data:image/png;base64,"));
        Assert.assertEquals("image/png", imageBlock.getMediaType());
        Map<?, ?> imageData = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals("image", imageData.get("type"));
        Assert.assertEquals(Base64.getEncoder().encodeToString(png), imageData.get("base64"));
        Assert.assertEquals(Boolean.FALSE, imageData.get("compressed"));
        Assert.assertTrue(payload.getModelContent().hasMedia());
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

    @Test
    public void shouldExposeTextContentOnlyOnceInLlmObservation() {
        ToolResultPayload payload = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "demo.txt", "offset", 1, "limit", 20), agentContext);
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals("alpha\nbeta\n", data.get("content"));
        Assert.assertEquals(3, data.get("totalLines"));
        Assert.assertEquals(3, data.get("numLines"));
        Assert.assertEquals("1\talpha\n2\tbeta\n3\t",
                ToolObservationFormatter.format("workspace_read", payload.getLlmData()));

        String observation = ToolObservationSerializer.serializePayload(payload);
        Assert.assertEquals(observation.indexOf("alpha"), observation.lastIndexOf("alpha"));
    }
}
