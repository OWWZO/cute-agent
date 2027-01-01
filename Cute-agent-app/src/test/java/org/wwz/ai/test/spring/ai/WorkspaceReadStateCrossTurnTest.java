package org.wwz.ai.test.spring.ai;

import org.wwz.ai.test.support.FsHomeClient;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceEditTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadStateStore;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentContextFactory;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRegistry;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * 跨轮：readState 元数据进 agent_restart_checkpoints 后，新 AgentContext hydrate 可 stub 去重并允许 edit。
 */
public class WorkspaceReadStateCrossTurnTest {

    private Path workspaceRoot;
    private Path targetFile;
    private WorkspaceService workspaceService;
    private WorkspaceRuntimeOptions options;
    private WorkspaceReadStateStore store;

    @Before
    public void setUp() throws Exception {
        workspaceRoot = Files.createDirectories(Files.createTempDirectory("cute-ws-cross-turn").resolve("1/home/workspace"));
        targetFile = workspaceRoot.resolve("demo.txt");
        Files.writeString(targetFile, "hello cross turn\n", StandardCharsets.UTF_8);

        options = WorkspaceRuntimeOptions.builder()
                .enabled(true)
                .homeRoot(workspaceRoot.getParent().getParent().getParent().toString())
                .build();
        workspaceService = new WorkspaceService(options, new WorkspacePathGuard(), null, new org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths(org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions.builder().enabled(false).build()));
        workspaceService.setHomeFileClient(new FsHomeClient(workspaceRoot.getParent().getParent().getParent()));
        store = new WorkspaceReadStateStore(new org.wwz.ai.domain.agent.adapter.port.SessionStatePort() {
            private final java.util.Map<String, String> data = new java.util.HashMap<>();
            public java.util.Map<String, String> loadAll(String sid) { return java.util.Map.of(); }
            public String load(String sid, String kind) { return data.get(sid + "|" + kind); }
            public void upsert(String sid, String kind, String json) { data.put(sid + "|" + kind, json); }
            public void delete(String sid, String kind) { data.remove(sid + "|" + kind); }
        });
    }

    @Test
    public void shouldHydrateAndSkipRereadThenAllowEdit() throws Exception {
        AgentContext turn1 = AgentContext.builder()
                .requestId("req-1")
                .sessionId("session-x")
                .userId("1").workspaceRoot("home:1")
                .build();
        WorkspaceReadTool read1 = new WorkspaceReadTool(workspaceService, options);
        String first = String.valueOf(read1.execute(Map.of("file_path", "demo.txt"), turn1));
        Assert.assertTrue(first.contains("hello cross turn"));
        store.persist(turn1);

        // 模拟下一轮新请求
        AgentContext turn2 = AgentContext.builder()
                .requestId("req-2")
                .sessionId("session-x")
                .userId("1").workspaceRoot("home:1")
                .build();
        store.hydrate(turn2);
        Assert.assertTrue(turn2.hasWorkspaceFileBeenRead(targetFile.toAbsolutePath().normalize().toString()));

        WorkspaceReadTool read2 = new WorkspaceReadTool(workspaceService, options);
        String second = String.valueOf(read2.execute(Map.of("file_path", "demo.txt"), turn2));
        Assert.assertTrue(second.contains("file_unchanged"));

        WorkspaceEditTool edit = new WorkspaceEditTool(workspaceService, options);
        String editResult = String.valueOf(edit.execute(Map.of(
                "file_path", "demo.txt",
                "old_string", "hello cross turn",
                "new_string", "hello next turn"
        ), turn2));
        Assert.assertTrue("edit should succeed: " + editResult,
                editResult.contains("structuredPatch") || editResult.contains("hello next turn"));
        Assert.assertFalse(editResult.contains("File has been modified") || editResult.contains("must use workspace_read"));
        Assert.assertTrue(Files.readString(targetFile, StandardCharsets.UTF_8).contains("hello next turn"));
    }

    @Test
    public void shouldAllowFullRereadAfterCompactionClearsReadState() throws Exception {
        AgentContext turn1 = AgentContext.builder()
                .requestId("req-compact-1")
                .sessionId("session-x")
                .userId("1").workspaceRoot("home:1")
                .build();
        WorkspaceReadTool read1 = new WorkspaceReadTool(workspaceService, options);
        Assert.assertTrue(String.valueOf(read1.execute(Map.of("file_path", "demo.txt"), turn1)).contains("hello cross turn"));
        store.persist(turn1);

        // 模拟压缩成功：清内存 + 落盘（cc-haha clear readFileState）
        store.clear(turn1);
        Assert.assertFalse(turn1.hasWorkspaceFileBeenRead(targetFile.toAbsolutePath().normalize().toString()));

        AgentContext turn2 = AgentContext.builder()
                .requestId("req-compact-2")
                .sessionId("session-x")
                .userId("1").workspaceRoot("home:1")
                .build();
        store.hydrate(turn2);
        Assert.assertFalse(turn2.hasWorkspaceFileBeenRead(targetFile.toAbsolutePath().normalize().toString()));

        WorkspaceReadTool read2 = new WorkspaceReadTool(workspaceService, options);
        String second = String.valueOf(read2.execute(Map.of("file_path", "demo.txt"), turn2));
        Assert.assertFalse(second.contains("file_unchanged"));
        Assert.assertTrue(second.contains("hello cross turn"));
    }

    @Test
    public void persistEmptySnapshotDeletesStaleReadStateFile() throws Exception {
        AgentContext turn1 = AgentContext.builder()
                .requestId("req-empty-1")
                .sessionId("session-x")
                .userId("1").workspaceRoot("home:1")
                .build();
        WorkspaceReadTool read1 = new WorkspaceReadTool(workspaceService, options);
        read1.execute(Map.of("file_path", "demo.txt"), turn1);
        store.persist(turn1);
        AgentContext check = AgentContext.builder().requestId("req-empty-check")
                .sessionId("session-x").userId("1").workspaceRoot("home:1").build();
        store.hydrate(check);
        Assert.assertTrue(check.hasWorkspaceFileBeenRead(
                targetFile.toAbsolutePath().normalize().toString()));

        turn1.clearWorkspaceReadState();
        store.persist(turn1);
        AgentContext check2 = AgentContext.builder().requestId("req-empty-check2")
                .sessionId("session-x").userId("1").workspaceRoot("home:1").build();
        store.hydrate(check2);
        Assert.assertFalse(check2.hasWorkspaceFileBeenRead(
                targetFile.toAbsolutePath().normalize().toString()));
    }

    @Test
    public void keepsLongOffsetAndLimitReadStateKeysDistinct() throws Exception {
        long offset = (long) Integer.MAX_VALUE + 10L;
        long limit = (long) Integer.MAX_VALUE + 20L;
        AgentContext turn1 = AgentContext.builder()
                .requestId("req-long-range")
                .sessionId("session-long-range")
                .userId("1").workspaceRoot("home:1")
                .build();
        WorkspaceReadTool read = new WorkspaceReadTool(workspaceService, options);
        Map<?, ?> data = (Map<?, ?>) ((org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload) read.execute(
                Map.of("file_path", "demo.txt", "offset", offset, "limit", limit), turn1)).getLlmData();
        Assert.assertEquals(offset, ((Number) data.get("startLine")).longValue());
        Assert.assertEquals("", data.get("content"));
        String absolutePath = targetFile.toAbsolutePath().normalize().toString();
        Assert.assertNotNull(turn1.getWorkspaceFileReadState(absolutePath, offset, limit));
        store.persist(turn1);

        AgentContext turn2 = AgentContext.builder()
                .requestId("req-long-range-reload")
                .sessionId("session-long-range")
                .userId("1").workspaceRoot("home:1")
                .build();
        store.hydrate(turn2);
        Assert.assertNotNull(turn2.getWorkspaceFileReadState(absolutePath, offset, limit));
        Assert.assertNull(turn2.getWorkspaceFileReadState(absolutePath, 1L, 1L));
    }

    @Test
    public void subAgentKeepsItsOwnReadStateWithoutPollutingMain() throws Exception {
        AgentContext parent = AgentContext.builder()
                .requestId("req-parent")
                .sessionId("session-x")
                .userId("1").workspaceRoot("home:1")
                .build();
        WorkspaceReadTool parentRead = new WorkspaceReadTool(workspaceService, options);
        String first = String.valueOf(parentRead.execute(Map.of("file_path", "demo.txt"), parent));
        Assert.assertTrue(first.contains("hello cross turn"));
        store.persist(parent);

        AgentContext child = SubAgentContextFactory.create(
                parent,
                "inspect demo.txt",
                "inspect file",
                new ToolCollection(),
                "child-read-2",
                SubAgentRegistry.TYPE_GENERAL_PURPOSE);
        store.hydrate(child);

        Assert.assertFalse(child.hasWorkspaceFileBeenRead(targetFile.toAbsolutePath().normalize().toString()));
        WorkspaceReadTool childRead = new WorkspaceReadTool(workspaceService, options);
        String childResult = String.valueOf(childRead.execute(Map.of("file_path", "demo.txt"), child));
        Assert.assertFalse(childResult.contains("file_unchanged"));
        Assert.assertTrue(childResult.contains("hello cross turn"));

        childRead.execute(Map.of("file_path", "demo.txt", "offset", 1, "limit", 1), child);
        store.persist(child);
        Assert.assertFalse(Files.exists(workspaceRoot.resolve(".cute/agent-state")));
        AgentContext mainReload = AgentContext.builder()
                .requestId("req-main-reload")
                .sessionId("session-x")
                .userId("1").workspaceRoot("home:1")
                .build();
        store.hydrate(mainReload);
        Assert.assertNull(mainReload.getWorkspaceFileReadState(
                targetFile.toAbsolutePath().normalize().toString()).getLimit());
    }

    @Test
    public void subAgentStartsWithoutOpenUiCatalogMarker() {
        AgentContext parent = AgentContext.builder()
                .requestId("req-parent-openui")
                .sessionId("session-x")
                .userId("1").workspaceRoot("home:1")
                .loadedCuteUiCatalogVersion("main-catalog-version")
                .build();

        AgentContext child = SubAgentContextFactory.create(
                parent,
                "inspect openui",
                "inspect catalog",
                new ToolCollection(),
                "child-openui",
                SubAgentRegistry.TYPE_GENERAL_PURPOSE);

        Assert.assertNull(child.getLoadedCuteUiCatalogVersion());
    }
}
