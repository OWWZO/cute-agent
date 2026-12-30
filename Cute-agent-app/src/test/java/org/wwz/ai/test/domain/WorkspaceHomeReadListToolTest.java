package org.wwz.ai.test.domain;

import org.wwz.ai.test.support.FsHomeClient;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.adapter.port.HomeClientException;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentContextFactory;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceListTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRef;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceWriteTool;
import org.wwz.ai.infrastructure.workspace.LocalFsWorkspaceProvider;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 阶段1读路径：read/list 走 HomeFileClient（cwd 为基准），
 * write 与 read 同一 cwd 语义互通；无 userId 直接报错（阶段6删本地降级）。
 */
public class WorkspaceHomeReadListToolTest {

    private WorkspaceService newService(Path homeData, WorkspaceRuntimeOptions options) {
        return new WorkspaceService(options, new WorkspacePathGuard(), null,
                new SkillVirtualPaths(SkillRuntimeOptions.builder().enabled(false).build()));
    }

    @Test
    public void readAndListGoThroughHomeClientWithCwdBase() throws Exception {
        Path homeData = Files.createTempDirectory("cute-home-read");
        Path demo = homeData.resolve("user-1").resolve("home")
                .resolve("workspace").resolve("projects").resolve("demo");
        Files.createDirectories(demo);
        Files.writeString(demo.resolve("note.txt"), "hello-home\nsecond\n", StandardCharsets.UTF_8);

        WorkspaceRuntimeOptions options = WorkspaceRuntimeOptions.builder()
                .enabled(true).homeRoot(homeData.toString()).build();
        WorkspaceService service = newService(homeData, options);
        WorkspaceReadTool readTool = new WorkspaceReadTool(service, options);
        readTool.setHomeFileClient(new FsHomeClient(homeData));
        WorkspaceListTool listTool = new WorkspaceListTool(service, options);
        listTool.setHomeFileClient(new FsHomeClient(homeData));

        AgentContext context = AgentContext.builder()
                .requestId("req-home").sessionId("session-a").userId("user-1")
                .workspaceRoot(service.resolveHomeRoot("user-1").toString())
                .cwd("workspace/projects/demo")
                .build();

        ToolResultPayload payload = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "note.txt"), context);
        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals("workspace/projects/demo/note.txt", data.get("filePath"));
        Assert.assertTrue(String.valueOf(data.get("content")).contains("hello-home"));

        // 第二次读命中 unchanged（已读登记 mtime/size 一致）
        ToolResultPayload again = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "note.txt"), context);
        Map<?, ?> againData = (Map<?, ?>) again.getLlmData();
        Assert.assertEquals("file_unchanged", againData.get("type"));

        ToolResultPayload listPayload = (ToolResultPayload) listTool.execute(
                Map.of(), context);
        Assert.assertFalse(Boolean.TRUE.equals(listPayload.getFailed()));
        Map<?, ?> listData = (Map<?, ?>) listPayload.getLlmData();
        Assert.assertEquals("workspace/projects/demo", listData.get("path"));
        List<?> entries = (List<?>) listData.get("entries");
        Assert.assertEquals(1, entries.size());
        Assert.assertEquals("workspace/projects/demo/note.txt", ((Map<?, ?>) entries.get(0)).get("path"));

        // 缺失文件是探索性业务结果：不爆红，exists=false 明示
        ToolResultPayload missing = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "nope.txt"), context);
        Assert.assertFalse(Boolean.TRUE.equals(missing.getFailed()));
        Assert.assertEquals(Boolean.FALSE,
                ((Map<?, ?>) missing.getLlmData()).get("exists"));
    }

    @Test
    public void writeAndHomeReadShareCwdSemantics() throws Exception {
        Path homeData = Files.createTempDirectory("cute-home-write-read");
        WorkspaceRuntimeOptions options = WorkspaceRuntimeOptions.builder()
                .enabled(true).homeRoot(homeData.toString()).build();
        WorkspaceService service = newService(homeData, options);
        Path home = service.resolveAndEnsureHomeRoot("user-2");
        AgentContext context = AgentContext.builder()
                .requestId("req-wr").sessionId("session-b").userId("user-2")
                .workspaceRoot(home.toString()).cwd("workspace").build();

        WorkspaceWriteTool writeTool = new WorkspaceWriteTool(service, options);
        writeTool.setHomeFileClient(new FsHomeClient(homeData));
        ToolResultPayload written = (ToolResultPayload) writeTool.execute(
                Map.of("file_path", "draft.txt", "content", "from-write\n"), context);
        Assert.assertFalse(String.valueOf(written.getLlmData()),
                Boolean.TRUE.equals(written.getFailed()));
        Assert.assertTrue("written=" + written.getLlmData() + " home=" + home,
                Files.exists(home.resolve("workspace").resolve("draft.txt")));

        // 另一会话读同一 Home（同会话 write 后 read 会命中 file_unchanged）
        AgentContext otherSession = AgentContext.builder()
                .requestId("req-rd").sessionId("session-c").userId("user-2")
                .workspaceRoot(home.toString()).cwd("workspace").build();
        WorkspaceReadTool readTool = new WorkspaceReadTool(service, options);
        readTool.setHomeFileClient(new FsHomeClient(homeData));
        ToolResultPayload read = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "draft.txt"), otherSession);
        Assert.assertFalse(Boolean.TRUE.equals(read.getFailed()));
        Assert.assertTrue(String.valueOf(((Map<?, ?>) read.getLlmData()).get("content"))
                .contains("from-write"));
    }

    @Test
    public void withoutUserIdIsRejectedNotLocalFallback() throws Exception {
        Path workspaceRoot = Files.createTempDirectory("cute-home-fallback");
        Files.writeString(workspaceRoot.resolve("local.txt"), "local-only\n", StandardCharsets.UTF_8);
        WorkspaceRuntimeOptions options = WorkspaceRuntimeOptions.builder()
                .enabled(true).build();
        WorkspaceService service = newService(workspaceRoot, options);
        WorkspaceReadTool readTool = new WorkspaceReadTool(service, options);
        readTool.setHomeFileClient(new FsHomeClient(workspaceRoot));

        ToolResultPayload payload = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "local.txt"), AgentContext.builder()
                        .requestId("req-local").sessionId("sess-local")
                        .workspaceRoot(workspaceRoot.toString()).build());
        Assert.assertTrue(Boolean.TRUE.equals(payload.getFailed()));
    }

    @Test
    public void filePanelSeesSameHomeAcrossSessions() throws Exception {
        Path homeData = Files.createTempDirectory("cute-home-panel");
        Path workspace = homeData.resolve("user-3").resolve("home").resolve("workspace");
        Files.createDirectories(workspace);
        Files.writeString(workspace.resolve("shared.txt"), "shared", StandardCharsets.UTF_8);
        WorkspaceRuntimeOptions options = WorkspaceRuntimeOptions.builder()
                .enabled(true).homeRoot(homeData.toString()).build();
        WorkspaceService service = newService(homeData, options);
        org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository ledger =
                org.mockito.Mockito.mock(
                        org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository.class);
        org.mockito.Mockito.when(ledger.querySessionEntity("session-a")).thenReturn(
                org.wwz.ai.domain.agent.ledger.entity.DialogueSession.builder()
                        .sessionId("session-a").userId("user-3").build());
        org.mockito.Mockito.when(ledger.querySessionEntity("session-b")).thenReturn(
                org.wwz.ai.domain.agent.ledger.entity.DialogueSession.builder()
                        .sessionId("session-b").userId("user-3").build());
        service.setExecutionLedgerReadRepository(ledger);
        LocalFsWorkspaceProvider provider =
                new LocalFsWorkspaceProvider(service, new WorkspacePathGuard());
        {
            var treeA = provider.list(new WorkspaceRef("local", "session-a"),
                    "workspace", 100, 2, true);
            var treeB = provider.list(new WorkspaceRef("local", "session-b"),
                    "workspace", 100, 2, true);
            Assert.assertTrue(treeA.files().stream()
                    .anyMatch(e -> e.relativePath().endsWith("shared.txt")));
            Assert.assertTrue(treeB.files().stream()
                    .anyMatch(e -> e.relativePath().endsWith("shared.txt")));
        }
    }

    @Test
    public void exploratoryListAndImageReadAreBusinessResultsNotFailures() throws Exception {
        Path homeData = Files.createTempDirectory("cute-home-explore");
        Path workspace = homeData.resolve("user-9").resolve("home").resolve("workspace");
        Files.createDirectories(workspace);
        Files.write(workspace.resolve("chart.png"), new byte[]{1, 2, 3});
        WorkspaceRuntimeOptions options = WorkspaceRuntimeOptions.builder()
                .enabled(true).homeRoot(homeData.toString()).build();
        WorkspaceService service = newService(homeData, options);
        WorkspaceListTool listTool = new WorkspaceListTool(service, options);
        listTool.setHomeFileClient(new FsHomeClient(homeData));
        WorkspaceReadTool readTool = new WorkspaceReadTool(service, options);
        readTool.setHomeFileClient(new FsHomeClient(homeData));
        AgentContext context = AgentContext.builder()
                .requestId("req-explore").sessionId("session-explore").userId("user-9")
                .workspaceRoot(service.resolveHomeRoot("user-9").toString())
                .cwd("workspace").supportsImage(false).build();

        // 目录尚不存在时先列目录：业务结果 exists=false，不爆红
        ToolResultPayload listed = (ToolResultPayload) listTool.execute(
                Map.of("path", "workspace/accept-new"), context);
        Assert.assertFalse(String.valueOf(listed.getLlmData()),
                Boolean.TRUE.equals(listed.getFailed()));
        Assert.assertEquals(Boolean.FALSE,
                ((Map<?, ?>) listed.getLlmData()).get("exists"));

        // 列文件路径仍是真错误
        ToolResultPayload notDir = (ToolResultPayload) listTool.execute(
                Map.of("path", "chart.png"), context);
        Assert.assertTrue(Boolean.TRUE.equals(notDir.getFailed()));

        // 模型不支持读图：业务结果 supported=false，不爆红
        ToolResultPayload image = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "chart.png"), context);
        Assert.assertFalse(String.valueOf(image.getLlmData()),
                Boolean.TRUE.equals(image.getFailed()));
        Assert.assertEquals(Boolean.FALSE,
                ((Map<?, ?>) image.getLlmData()).get("supported"));
    }

    @Test
    public void cwdInheritedByForkAndSubAgent() {
        AgentContext parent = AgentContext.builder()
                .requestId("req-parent").sessionId("session-parent").userId("user-1")
                .workspaceRoot("/tmp/home").cwd("workspace/projects/demo").build();
        Assert.assertEquals("workspace/projects/demo",
                parent.forkForParallelTask("task").getCwd());
        AgentContext child = SubAgentContextFactory.create(
                parent, "prompt", "desc", null, "agent-1", "general");
        Assert.assertEquals("workspace/projects/demo", child.getCwd());
        Assert.assertEquals("workspace", AgentContext.builder().build().getCwd());
    }
}
