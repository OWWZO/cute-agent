package org.wwz.ai.test.spring.ai;

import org.wwz.ai.test.support.FsHomeClient;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.core.io.ClassPathResource;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.skill.DefaultSkillRegistry;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillMarkdownParser;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillPathGuard;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillScriptDiscoverer;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceGlobTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceGrepTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceListTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceWriteTool;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * skill 路径已并入 workspace 可读根：用 workspace_* 访问 skill 目录。
 */
public class SkillFileAccessToolTest {

    private Path skillRoot;
    private Path metricsFile;
    private Path scriptsDirectory;
    private Path workspaceRoot;
    private WorkspaceService workspaceService;
    private WorkspaceRuntimeOptions workspaceOptions;
    private AgentContext agentContext;

    @Before
    public void setUp() throws Exception {
        skillRoot = new ClassPathResource("skills/sql-analysis").getFile().toPath().toAbsolutePath().normalize();
        metricsFile = skillRoot.resolve("references/metrics.md");
        scriptsDirectory = skillRoot.resolve("scripts");
        workspaceRoot = Files.createDirectories(Files.createTempDirectory("ws-skill-merge").resolve("1/home/workspace"));

        DefaultSkillRegistry skillRegistry = createRegistry();
        skillRegistry.refresh();

        workspaceOptions = WorkspaceRuntimeOptions.builder()
                .enabled(true)
                .homeRoot(workspaceRoot.getParent().getParent().getParent().toString())
                .maxListEntries(50)
                .build();
        workspaceService = new WorkspaceService(workspaceOptions, new WorkspacePathGuard(), skillRegistry, new org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths(org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions.builder().enabled(false).build()));
        workspaceService.setHomeFileClient(new FsHomeClient(
                workspaceRoot.getParent().getParent().getParent(), skillRoot.getParent()));
        agentContext = AgentContext.builder()
                .requestId("req-skill-ws")
                .sessionId("session-skill-ws")
                .userId("1").workspaceRoot("home:1")
                .build();
    }

    @Test
    public void shouldReadSkillFilesViaWorkspaceTools() {
        WorkspaceReadTool readTool = new WorkspaceReadTool(workspaceService, workspaceOptions);

        ToolResultPayload payload = (ToolResultPayload) readTool.execute(Map.of(
                "file_path", "skills/sql-analysis/references/metrics.md",
                "offset", 1,
                "limit", 20
        ), agentContext);
        Assert.assertNotEquals(Boolean.TRUE, payload.getFailed());
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals("text", data.get("type"));
        Assert.assertTrue(String.valueOf(data.get("content")).length() > 0);
    }

    @Test
    public void shouldListGlobGrepSkillDirectoryViaWorkspaceTools() {
        WorkspaceListTool listTool = new WorkspaceListTool(workspaceService, workspaceOptions);
        WorkspaceGlobTool globTool = new WorkspaceGlobTool(workspaceService, workspaceOptions);
        WorkspaceGrepTool grepTool = new WorkspaceGrepTool(workspaceService, workspaceOptions);

        Assert.assertTrue(String.valueOf(listTool.execute(Map.of("path", "skills/sql-analysis/scripts", "max_depth", 2), agentContext))
                .contains("summarize.py"));
        Assert.assertTrue(String.valueOf(globTool.execute(Map.of(
                "path", "skills/sql-analysis",
                "pattern", "references/**/*.md"
        ), agentContext)).contains("metrics.md"));
        Assert.assertTrue(String.valueOf(grepTool.execute(Map.of(
                "path", "skills/sql-analysis",
                "pattern", "gross_margin"
        ), agentContext)).contains("metrics.md"));
    }

    @Test
    public void shouldRejectWriteIntoSkillDirectory() throws Exception {
        Path skillFile = skillRoot.resolve("should-not-write.md");
        WorkspaceWriteTool writeTool = new WorkspaceWriteTool(workspaceService, workspaceOptions);

        String result = String.valueOf(writeTool.execute(Map.of(
                "file_path", skillFile.toString(),
                "content", "nope"
        ), agentContext));
        Assert.assertTrue(result.contains("outside allowed roots") || result.contains("outside workspace"));
        Assert.assertFalse(Files.exists(skillFile));
    }

    @Test
    public void shouldRejectPathsOutsideWorkspaceAndSkill() throws Exception {
        Path outside = Files.createTempFile("outside-skill-ws", ".md");
        Files.writeString(outside, "outside", StandardCharsets.UTF_8);
        WorkspaceReadTool readTool = new WorkspaceReadTool(workspaceService, workspaceOptions);
        Assert.assertTrue(String.valueOf(readTool.execute(Map.of("file_path", outside.toString()), agentContext))
                .contains("outside allowed roots"));
    }

    private DefaultSkillRegistry createRegistry() {
        SkillPathGuard skillPathGuard = new SkillPathGuard();
        return new DefaultSkillRegistry(
                SkillRuntimeOptions.builder()
                        .enabled(true)
                        .directories(List.of(skillRoot.getParent().toString()))
                        .maxListEntries(50)
                        .build(),
                new SkillMarkdownParser(),
                new SkillScriptDiscoverer(skillPathGuard),
                skillPathGuard
        );
    }
}
