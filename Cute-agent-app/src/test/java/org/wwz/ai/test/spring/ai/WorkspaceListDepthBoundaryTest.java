package org.wwz.ai.test.spring.ai;

import org.wwz.ai.test.support.FsHomeClient;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceListTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public class WorkspaceListDepthBoundaryTest {

    @Test
    public void directoryAtMaxDepthIsReportedAsDirectory() throws Exception {
        Path workspaceRoot = Files.createDirectories(Files.createTempDirectory("cute-workspace-list-boundary").resolve("1/home/workspace"));
        Files.createDirectories(workspaceRoot.resolve("boundary-dir"));
        WorkspaceRuntimeOptions options = WorkspaceRuntimeOptions.builder()
                .enabled(true)
                .homeRoot(workspaceRoot.getParent().getParent().getParent().toString())
                .build();
        WorkspaceService workspaceService = new WorkspaceService(
                options,
                new WorkspacePathGuard(),
                null,
                new SkillVirtualPaths(SkillRuntimeOptions.builder().enabled(false).build()));
        workspaceService.setHomeFileClient(new FsHomeClient(workspaceRoot.getParent().getParent().getParent()));
        AgentContext context = AgentContext.builder()
                .requestId("req-workspace-list-boundary")
                .sessionId("session-workspace-list-boundary")
                .userId("1").workspaceRoot("home:1")
                .build();

        ToolResultPayload payload = (ToolResultPayload) new WorkspaceListTool(workspaceService, options)
                .execute(Map.of("path", workspaceRoot.toString(), "max_depth", 1), context);
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        List<?> entries = (List<?>) data.get("entries");
        Map<?, ?> boundary = entries.stream()
                .map(Map.class::cast)
                .filter(entry -> "boundary-dir".equals(entry.get("path")))
                .findFirst()
                .orElseThrow();

        Assert.assertEquals("DIR", boundary.get("type"));
    }
}
