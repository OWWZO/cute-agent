package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePaths;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;

import java.nio.file.Files;
import java.nio.file.Path;

public class WorkspacePathsTest {

    @Test
    public void shouldResolveRepoRootContainingCuteTool() {
        Path root = WorkspacePaths.resolveRepoRoot();
        Assert.assertTrue(Files.isDirectory(root.resolve("cute-tool")));
    }

    @Test
    public void homePhysicalRootUnderHomeData() {
        Path home = WorkspacePaths.homePhysicalRoot("user-1");
        Assert.assertTrue(home.endsWith(Path.of("user-1", "home")));
        Assert.assertEquals("home-user-1",
                WorkspacePaths.fileScopeIdFromWorkspaceRoot("home:user-1"));
        Assert.assertEquals("home-user-1",
                WorkspacePaths.fileScopeIdFromWorkspaceRoot(home.toString()));
    }

    @Test
    public void resolveSessionHomeLogicalId() throws Exception {
        Path homeData = Files.createTempDirectory("cute-home-data");
        WorkspaceService service = new WorkspaceService(
                WorkspaceRuntimeOptions.builder()
                        .enabled(true)
                        .homeRoot(homeData.toString())
                        .build(),
                null, null, null);
        Assert.assertEquals("home:user-1",
                service.resolveSessionHomeLogicalId("session-a", "user-1"));
        Assert.assertNull(service.resolveSessionHomeLogicalId("session-a", null));
    }

    @Test
    public void shouldPreferMonorepoWhenParentAlsoHasCuteTool() throws Exception {
        // 用临时目录搭出「上级目录也有 cute-tool、其下 Cute-agent 才是
        // monorepo」的布局，不依赖本机 checkout/worktree 的真实目录结构
        // （Orca worktree 的父目录下没有 cute-tool，旧写法必然误判）。
        Path parent = Files.createTempDirectory("cute-ws-parent");
        Files.createDirectories(parent.resolve("cute-tool"));
        Path monorepo = parent.resolve("Cute-agent");
        Files.createDirectories(monorepo.resolve("cute-tool"));
        Files.createDirectories(monorepo.resolve("Cute-agent-app"));

        String previous = System.getProperty("user.dir");
        try {
            System.setProperty("user.dir", parent.toString());
            Path resolved = WorkspacePaths.resolveRepoRoot();
            Assert.assertEquals(monorepo.normalize(), resolved.normalize());
        } finally {
            if (previous == null) {
                System.clearProperty("user.dir");
            } else {
                System.setProperty("user.dir", previous);
            }
        }
    }

}
