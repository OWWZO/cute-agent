package org.wwz.ai.test.spring.ai;

import org.wwz.ai.test.support.FsHomeClient;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceEditTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceStructuredPatch;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceWriteTool;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * workspace_edit 的基本语义。
 */
public class WorkspaceEditToolTest {

    private Path workspaceRoot;
    private Path targetFile;
    private WorkspaceService workspaceService;
    private WorkspaceRuntimeOptions options;
    private AgentContext agentContext;
    private WorkspaceReadTool readTool;
    private WorkspaceEditTool editTool;

    @Before
    public void setUp() throws Exception {
        workspaceRoot = Files.createDirectories(Files.createTempDirectory("cute-workspace-edit").resolve("1/home/workspace"));
        targetFile = workspaceRoot.resolve("demo.txt");
        Files.writeString(targetFile, "alpha\nbeta\ngamma\n", StandardCharsets.UTF_8);

        options = WorkspaceRuntimeOptions.builder()
                .enabled(true)
                .homeRoot(workspaceRoot.getParent().getParent().getParent().toString())
                .build();
        workspaceService = new WorkspaceService(options, new WorkspacePathGuard(), null,
                new org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths(
                        org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions.builder().enabled(false).build()));
        workspaceService.setHomeFileClient(new FsHomeClient(workspaceRoot.getParent().getParent().getParent()));
        agentContext = AgentContext.builder()
                .requestId("req-edit-001")
                .sessionId("session-edit-001")
                .userId("1").workspaceRoot("home:1")
                .build();

        readTool = new WorkspaceReadTool(workspaceService, options);
        editTool = new WorkspaceEditTool(workspaceService, options);
    }

    @Test
    public void shouldFailEditWithoutPriorRead() throws Exception {
        String result = String.valueOf(editTool.execute(Map.of(
                "file_path", "demo.txt",
                "old_string", "beta",
                "new_string", "BETA"
        ), agentContext));
        Assert.assertTrue(result.contains("workspace_read"));
        Assert.assertTrue(Files.readString(targetFile, StandardCharsets.UTF_8).contains("beta"));
    }

    @Test
    public void shouldEditAfterReadWhenUnique() throws Exception {
        readTool.execute(Map.of("file_path", "demo.txt"), agentContext);
        ToolResultPayload payload = (ToolResultPayload) editTool.execute(Map.of(
                "file_path", "demo.txt",
                "old_string", "beta",
                "new_string", "BETA"
        ), agentContext);
        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals("demo.txt", data.get("filePath"));
        Assert.assertEquals("beta", data.get("oldString"));
        Assert.assertEquals("BETA", data.get("newString"));
        Assert.assertEquals("alpha\nbeta\ngamma\n", data.get("originalFile"));
        Assert.assertEquals(Boolean.FALSE, data.get("replaceAll"));
        Assert.assertEquals("alpha\nBETA\ngamma\n", Files.readString(targetFile, StandardCharsets.UTF_8));
    }

    @Test
    public void shouldFailWhenNotUniqueUnlessReplaceAll() throws Exception {
        Files.writeString(targetFile, "x y x\n", StandardCharsets.UTF_8);
        readTool.execute(Map.of("file_path", "demo.txt"), agentContext);

        String uniqueFail = String.valueOf(editTool.execute(Map.of(
                "file_path", "demo.txt",
                "old_string", "x",
                "new_string", "z"
        ), agentContext));
        Assert.assertTrue(uniqueFail.contains("matches") || uniqueFail.contains("replace_all"));

        ToolResultPayload replaceAll = (ToolResultPayload) editTool.execute(Map.of(
                "file_path", "demo.txt",
                "old_string", "x",
                "new_string", "z",
                "replace_all", true
        ), agentContext);
        Assert.assertFalse(Boolean.TRUE.equals(replaceAll.getFailed()));
        Assert.assertEquals(Boolean.TRUE, ((Map<?, ?>) replaceAll.getLlmData()).get("replaceAll"));
        Assert.assertEquals("z y z\n", Files.readString(targetFile, StandardCharsets.UTF_8));
    }

    @Test
    public void shouldFailWhenOldStringMissing() throws Exception {
        readTool.execute(Map.of("file_path", "demo.txt"), agentContext);
        ToolResultPayload payload = (ToolResultPayload) editTool.execute(Map.of(
                "file_path", "demo.txt",
                "old_string", "not-exist",
                "new_string", "x"
        ), agentContext);
        Assert.assertTrue(Boolean.TRUE.equals(payload.getFailed()));
        Assert.assertTrue(payload.getLlmData() instanceof Map<?, ?>);
        Map<?, ?> detail = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals("workspace_edit", detail.get("tool"));
        Assert.assertTrue(String.valueOf(detail.get("message")).contains("not found"));
    }

    @Test
    public void shouldReturnStructuredPatchWithRealLineNumbers() throws Exception {
        readTool.execute(Map.of("file_path", "demo.txt"), agentContext);
        ToolResultPayload payload = (ToolResultPayload) editTool.execute(Map.of(
                "file_path", "demo.txt",
                "old_string", "beta",
                "new_string", "BETA"
        ), agentContext);

        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        List<?> patch = (List<?>) data.get("structuredPatch");
        Assert.assertEquals(1, patch.size());
        Map<?, ?> hunk = (Map<?, ?>) patch.get(0);
        Assert.assertEquals(1, hunk.get("oldStart"));
        Assert.assertEquals(3, hunk.get("oldLines"));
        Assert.assertEquals(1, hunk.get("newStart"));
        Assert.assertEquals(3, hunk.get("newLines"));
        Assert.assertEquals(List.of(" alpha", "-beta", "+BETA", " gamma"), hunk.get("lines"));

        String unified = WorkspaceStructuredPatch.toUnifiedDiff("demo.txt", patch);
        Assert.assertTrue(unified, unified.contains("@@ -1,3 +1,3 @@"));
        Assert.assertTrue(unified, unified.contains("-beta\n+BETA\n"));
    }

    @Test
    public void shouldEmitMultipleHunksForReplaceAll() throws Exception {
        StringBuilder content = new StringBuilder();
        for (int line = 1; line <= 20; line++) {
            content.append(line == 3 || line == 15 ? "TOKEN" : "L" + line).append('\n');
        }
        Files.writeString(targetFile, content.toString(), StandardCharsets.UTF_8);
        readTool.execute(Map.of("file_path", "demo.txt"), agentContext);

        ToolResultPayload payload = (ToolResultPayload) editTool.execute(Map.of(
                "file_path", "demo.txt",
                "old_string", "TOKEN",
                "new_string", "TOKEN2",
                "replace_all", true
        ), agentContext);

        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        List<?> patch = (List<?>) data.get("structuredPatch");
        Assert.assertEquals(2, patch.size());
        Assert.assertEquals(1, ((Map<?, ?>) patch.get(0)).get("oldStart"));
        Assert.assertEquals(12, ((Map<?, ?>) patch.get(1)).get("oldStart"));
    }

    @Test
    public void shouldPreserveUtf8BomAndCrlfAfterEdit() throws Exception {
        byte[] bom = {(byte) 0xef, (byte) 0xbb, (byte) 0xbf};
        Files.write(targetFile, concatBytes(bom, "alpha\r\nbeta\r\n".getBytes(StandardCharsets.UTF_8)));

        readTool.execute(Map.of("file_path", "demo.txt"), agentContext);
        ToolResultPayload payload = (ToolResultPayload) editTool.execute(Map.of(
                "file_path", "demo.txt",
                "old_string", "beta",
                "new_string", "BETA"
        ), agentContext);

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        Assert.assertArrayEquals(
                concatBytes(bom, "alpha\r\nBETA\r\n".getBytes(StandardCharsets.UTF_8)),
                Files.readAllBytes(targetFile));
    }

    @Test
    public void fullWriteKeepsEncodingAndLineEndingsWithoutInventingBom() throws Exception {
        byte[] bom = {(byte) 0xef, (byte) 0xbb, (byte) 0xbf};
        Files.write(targetFile, concatBytes(bom, "old\r\n".getBytes(StandardCharsets.UTF_8)));
        readTool.execute(Map.of("file_path", "demo.txt"), agentContext);

        WorkspaceWriteTool writeTool = new WorkspaceWriteTool(workspaceService, options);
        ToolResultPayload payload = (ToolResultPayload) writeTool.execute(Map.of(
                "file_path", "demo.txt", "content", "new\n"), agentContext);

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        Assert.assertArrayEquals("new\r\n".getBytes(StandardCharsets.UTF_8),
                Files.readAllBytes(targetFile));
    }

    private static byte[] concatBytes(byte[] prefix, byte[] body) {
        byte[] result = new byte[prefix.length + body.length];
        System.arraycopy(prefix, 0, result, 0, prefix.length);
        System.arraycopy(body, 0, result, prefix.length, body.length);
        return result;
    }
}
