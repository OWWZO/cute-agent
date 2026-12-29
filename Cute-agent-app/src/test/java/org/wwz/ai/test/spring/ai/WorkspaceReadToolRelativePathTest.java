package org.wwz.ai.test.spring.ai;

import org.wwz.ai.test.support.FsHomeClient;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * workspace_read relative path under session cwd.
 */
public class WorkspaceReadToolRelativePathTest {

    @Test
    public void shouldReadRelativePathUnderWorkspaceRoot() throws Exception {
        Path workspaceRoot = Files.createDirectories(Files.createTempDirectory("cute-workspace-read-rel").resolve("1/home/workspace"));
        try {
            Path file = workspaceRoot.resolve("note.txt");
            Files.writeString(file, "hello-rel\n", StandardCharsets.UTF_8);

            WorkspaceRuntimeOptions options = WorkspaceRuntimeOptions.builder()
                    .enabled(true)
                    .homeRoot(workspaceRoot.getParent().getParent().getParent().toString())
                    .build();
            WorkspaceService service = new WorkspaceService(
                    options,
                    new WorkspacePathGuard(),
                    null,
                    new SkillVirtualPaths(SkillRuntimeOptions.builder().enabled(false).build()));
        service.setHomeFileClient(new FsHomeClient(workspaceRoot.getParent().getParent().getParent()));
            WorkspaceReadTool readTool = new WorkspaceReadTool(service, options);

            ToolResultPayload payload = (ToolResultPayload) readTool.execute(
                    Map.of("file_path", "note.txt"), AgentContext.builder()
                            .requestId("req-rel")
                            .sessionId("sess-rel")
                            .userId("1").workspaceRoot("home:1")
                            .build());
            Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
            Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
            Assert.assertEquals("note.txt", data.get("filePath"));
            Assert.assertTrue(String.valueOf(data.get("content")).contains("hello-rel"));
            Assert.assertEquals(Boolean.FALSE, data.get("truncated"));
        } finally {
            try (var walk = Files.walk(workspaceRoot)) {
                walk.sorted((a, b) -> b.compareTo(a)).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (Exception ignored) {
                    }
                });
            }
        }
    }
}
