package org.wwz.ai.test.spring.ai;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.llm.content.ImageBlock;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentContextFactory;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRegistry;
import org.wwz.ai.domain.agent.runtime.tool.ToolObservationSerializer;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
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
 * 同 range + mtime 未变时 read 返回 unchanged stub；
 * 外部修改后 edit 要求重读。
 */
public class WorkspaceReadDedupTest {

    private Path workspaceRoot;
    private Path targetFile;
    private AgentContext agentContext;
    private WorkspaceReadTool readTool;
    private WorkspaceEditTool editTool;

    @Before
    public void setUp() throws Exception {
        workspaceRoot = Files.createTempDirectory("cute-ws-dedup");
        targetFile = workspaceRoot.resolve("demo.txt");
        Files.writeString(targetFile, "alpha\nbeta\n", StandardCharsets.UTF_8);

        WorkspaceRuntimeOptions options = WorkspaceRuntimeOptions.builder()
                .enabled(true)
                .rootTemplate(workspaceRoot.toString())
                .maxReadChars(10000)
                .maxWriteChars(100000)
                .build();
        WorkspaceService service = new WorkspaceService(options, new WorkspacePathGuard(), null, new org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths(org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions.builder().enabled(false).build()));
        agentContext = AgentContext.builder()
                .requestId("req-dedup")
                .sessionId("session-dedup")
                .workspaceRoot(workspaceRoot.toString())
                .build();
        readTool = new WorkspaceReadTool(service, options);
        editTool = new WorkspaceEditTool(service, options);
    }

    @Test
    public void shouldReturnUnchangedStubOnSameRangeAndMtime() {
        String first = String.valueOf(readTool.execute(Map.of("path", "demo.txt", "start_line", 1, "line_count", 20), agentContext));
        Assert.assertTrue(first.contains("alpha"));

        String second = String.valueOf(readTool.execute(Map.of("path", "demo.txt", "start_line", 1, "line_count", 20), agentContext));
        Assert.assertTrue(second.contains(WorkspaceReadTool.FILE_UNCHANGED_STUB));
        Assert.assertFalse(second.contains("1 | alpha"));
    }

    @Test
    public void shouldRereadWhenRangeDiffers() {
        readTool.execute(Map.of("path", "demo.txt", "start_line", 1, "line_count", 1), agentContext);
        String second = String.valueOf(readTool.execute(Map.of("path", "demo.txt", "start_line", 1, "line_count", 20), agentContext));
        Assert.assertFalse(second.contains(WorkspaceReadTool.FILE_UNCHANGED_STUB));
        Assert.assertTrue(second.contains("beta") || second.contains("alpha"));
    }

    @Test
    public void shouldNotReuseParentReadStateInSubAgent() {
        readTool.execute(Map.of("path", "demo.txt", "start_line", 1, "line_count", 20), agentContext);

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

        String childResult = String.valueOf(childTools.execute(
                "workspace_read", Map.of("path", "demo.txt", "start_line", 1, "line_count", 20), child));
        Assert.assertFalse(childResult.contains(WorkspaceReadTool.FILE_UNCHANGED_STUB));
        Assert.assertTrue(childResult.contains("1 | alpha"));
    }

    @Test
    public void shouldNotReuseParentReadStateInParallelFork() {
        readTool.execute(Map.of("path", "demo.txt", "start_line", 1, "line_count", 20), agentContext);

        AgentContext child = agentContext.forkForParallelTask("inspect file");
        Assert.assertFalse(child.hasWorkspaceFileBeenRead(targetFile.toAbsolutePath().normalize().toString()));
    }

    @Test
    public void shouldRequireRereadWhenFileChangedBeforeEdit() throws Exception {
        readTool.execute(Map.of("path", "demo.txt"), agentContext);
        // 模拟外部修改
        Thread.sleep(5);
        Files.writeString(targetFile, "alpha\nbeta\nchanged\n", StandardCharsets.UTF_8);

        String editResult = String.valueOf(editTool.execute(Map.of(
                "path", "demo.txt",
                "old_string", "beta",
                "new_string", "BETA"
        ), agentContext));
        Assert.assertTrue(editResult.contains("modified since read") || editResult.contains("Read it again"));
    }

    @Test
    public void shouldReturnTextMetadataAndImageContentBlock() throws Exception {
        ToolResultPayload textPayload = (ToolResultPayload) readTool.execute(Map.of("file_path", "demo.txt", "offset", 2, "limit", 1), agentContext);
        Assert.assertTrue(textPayload.getLlmData() instanceof Map<?, ?>);
        Map<?, ?> textData = (Map<?, ?>) textPayload.getLlmData();
        Assert.assertEquals("text", textData.get("type"));
        Assert.assertEquals(2, textData.get("startLine"));
        Assert.assertTrue(String.valueOf(textData.get("content")).contains("beta"));
        Assert.assertFalse(textData.containsKey("file"));

        Path image = workspaceRoot.resolve("pixel.png");
        Files.write(image, Base64.getDecoder().decode("iVBORw0KGgo="));
        Object raw = readTool.execute(Map.of("path", "pixel.png"), agentContext);
        Assert.assertTrue(raw instanceof org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload);
        org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload payload =
                (org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload) raw;
        ImageBlock imageBlock = firstImageBlock(payload);
        Assert.assertNotNull(imageBlock);
        Assert.assertTrue(imageBlock.getDataUrl().startsWith("data:image/png;base64,"));
        Assert.assertEquals("image/png", imageBlock.getMediaType());
        String llmData = String.valueOf(payload.getLlmData());
        Assert.assertTrue(llmData.contains("type=image") || llmData.contains("\"type\":\"image\""));
        Assert.assertTrue(payload.getLlmData() instanceof Map<?, ?>);
        Assert.assertFalse(((Map<?, ?>) payload.getLlmData()).containsKey("file"));
        Assert.assertFalse("observation must not embed full image base64",
                llmData.contains("base64=") || llmData.contains("\"base64\""));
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
        Object raw = readTool.execute(Map.of("path", "demo.txt", "start_line", 1, "line_count", 20), agentContext);
        Assert.assertTrue(raw instanceof ToolResultPayload);

        ToolResultPayload payload = (ToolResultPayload) raw;
        Assert.assertTrue(payload.getLlmData() instanceof Map<?, ?>);
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        Assert.assertTrue(String.valueOf(data.get("content")).contains("1 | alpha"));

        Assert.assertFalse(data.containsKey("file"));
        Assert.assertEquals(2, data.get("totalLines"));
        Assert.assertEquals(2, data.get("numLines"));

        String observation = ToolObservationSerializer.serializePayload(payload);
        Assert.assertEquals(observation.indexOf("1 | alpha"), observation.lastIndexOf("1 | alpha"));
    }
}
