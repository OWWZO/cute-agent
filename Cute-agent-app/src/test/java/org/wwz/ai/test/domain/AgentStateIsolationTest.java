package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentContextFactory;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRegistry;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.state.AgentStatePaths;
import org.wwz.ai.domain.agent.runtime.tool.state.SkillViewLoadStateStore;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceFileReadState;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadStateStore;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 每个 Agent（含子 Agent）各有一份跨轮状态：文件读取、OpenUI 目录、skill 加载互不可见。
 */
public class AgentStateIsolationTest {

    private static final String READ_STATE = "read-state.json";
    private static final String SKILL_STATE = "skill-view-loaded.json";

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void mainAndChildUseDifferentStateDirs() throws Exception {
        Path workspace = folder.newFolder("dirs").toPath();
        AgentContext parent = context(workspace, "session-main");
        AgentContext child = childContext(parent, "agent-a");

        Path parentDir = AgentStatePaths.agentStateDir(workspace.toString(), parent.getSessionId());
        Path childDir = AgentStatePaths.agentStateDir(workspace.toString(), child.getSessionId());

        Assert.assertNotEquals(parentDir, childDir);
        Assert.assertTrue(parentDir.startsWith(workspace.resolve(".cute/agent-state")));
        Assert.assertTrue(childDir.startsWith(workspace.resolve(".cute/agent-state")));
        Assert.assertEquals("sub_agent-a", child.getSessionId());
    }

    @Test
    public void childPersistsItsOwnReadStateAndMainDoesNotSeeIt() throws Exception {
        Path workspace = folder.newFolder("child-write").toPath();
        AgentContext parent = context(workspace, "session-main");
        AgentContext child = childContext(parent, "agent-b");
        String file = workspace.resolve("demo.txt").toAbsolutePath().normalize().toString();

        child.markWorkspaceFileRead(readState(file, 7));
        new WorkspaceReadStateStore().persist(child);

        Assert.assertTrue(Files.isRegularFile(AgentStatePaths
                .agentStateDir(workspace.toString(), "sub_agent-b").resolve(READ_STATE)));

        AgentContext reloadedMain = context(workspace, "session-main");
        new WorkspaceReadStateStore().hydrate(reloadedMain);
        Assert.assertFalse(reloadedMain.hasWorkspaceFileBeenRead(file));
    }

    @Test
    public void directChatOnChildSessionHydratesItsOwnState() throws Exception {
        Path workspace = folder.newFolder("child-reload").toPath();
        AgentContext parent = context(workspace, "session-main");
        AgentContext child = childContext(parent, "agent-c");
        String file = workspace.resolve("demo.txt").toAbsolutePath().normalize().toString();

        child.markWorkspaceFileRead(readState(file, 3));
        child.markSkillViewLoaded("report-design", "hash-1");
        new SkillViewLoadStateStore().persist(child);
        new WorkspaceReadStateStore().persist(child);

        // 用户从会话树点进子会话：sessionId 仍是确定性的 sub_<agentId>，工作区按血缘解析到父目录。
        AgentContext reopened = context(workspace, child.getSessionId());
        new WorkspaceReadStateStore().hydrate(reopened);
        new SkillViewLoadStateStore().hydrate(reopened);

        Assert.assertTrue(reopened.hasWorkspaceFileBeenRead(file));
        Assert.assertEquals("hash-1", reopened.getLoadedSkillViewHash("report-design"));
    }

    @Test
    public void compactionClearsOnlyCurrentAgentState() throws Exception {
        Path workspace = folder.newFolder("compact").toPath();
        AgentContext parent = context(workspace, "session-main");
        AgentContext child = childContext(parent, "agent-d");
        String file = workspace.resolve("demo.txt").toAbsolutePath().normalize().toString();

        parent.markWorkspaceFileRead(readState(file, 5));
        child.markWorkspaceFileRead(readState(file, 9));
        WorkspaceReadStateStore store = new WorkspaceReadStateStore();
        store.persist(parent);
        store.persist(child);

        store.clear(child);

        Assert.assertFalse(Files.exists(AgentStatePaths
                .agentStateDir(workspace.toString(), "sub_agent-d").resolve(READ_STATE)));
        Assert.assertTrue(Files.isRegularFile(AgentStatePaths
                .agentStateDir(workspace.toString(), "session-main").resolve(READ_STATE)));
    }

    @Test
    public void blankSessionIdStaysMemoryOnly() throws Exception {
        Path workspace = folder.newFolder("blank").toPath();
        AgentContext context = AgentContext.builder()
                .requestId("req-blank")
                .workspaceRoot(workspace.toString())
                .build();

        context.markWorkspaceFileRead(readState("demo.txt", 1));
        context.markSkillViewLoaded("report-design", "hash-1");

        new WorkspaceReadStateStore().persist(context);
        new SkillViewLoadStateStore().persist(context);
        Assert.assertFalse(Files.exists(workspace.resolve(".cute/agent-state")));
    }

    @Test
    public void skillStatePersistsPerAgent() throws Exception {
        Path workspace = folder.newFolder("skill").toPath();
        AgentContext parent = context(workspace, "session-main");
        AgentContext child = childContext(parent, "agent-e");

        parent.markSkillViewLoaded("report-design", "main-hash");
        child.markSkillViewLoaded("html-report", "child-hash");
        SkillViewLoadStateStore store = new SkillViewLoadStateStore();
        store.persist(parent);
        store.persist(child);

        AgentContext reloadedMain = context(workspace, "session-main");
        AgentContext reloadedChild = context(workspace, "sub_agent-e");
        store.hydrate(reloadedMain);
        store.hydrate(reloadedChild);

        Assert.assertEquals("main-hash", reloadedMain.getLoadedSkillViewHash("report-design"));
        Assert.assertNull(reloadedMain.getLoadedSkillViewHash("html-report"));
        Assert.assertEquals("child-hash", reloadedChild.getLoadedSkillViewHash("html-report"));
        Assert.assertNull(reloadedChild.getLoadedSkillViewHash("report-design"));
        Assert.assertTrue(Files.isRegularFile(AgentStatePaths
                .agentStateDir(workspace.toString(), "sub_agent-e").resolve(SKILL_STATE)));
    }

    @Test
    public void statePathStaysUnderWindowsLimitForLongestSessionId() throws Exception {
        Path workspace = folder.newFolder("cute-tool-skilloutput-session-1795441687436-4578").toPath();
        String sessionId = "sub_" + "a".repeat(60);

        Path stateFile = AgentStatePaths.agentStateDir(workspace.toString(), sessionId)
                .resolve(SKILL_STATE);

        Assert.assertTrue(stateFile.toString().length() < 260);
    }

    @Test
    public void dotSessionIdCannotEscapeAgentStateRoot() throws Exception {
        Path workspace = folder.newFolder("dot").toPath();

        Path dir = AgentStatePaths.agentStateDir(workspace.toString(), "..");

        Assert.assertTrue(dir.startsWith(workspace.resolve(".cute/agent-state")));
    }

    private static AgentContext context(Path workspace, String sessionId) {
        return AgentContext.builder()
                .requestId("req-" + sessionId)
                .sessionId(sessionId)
                .workspaceRoot(workspace.toString())
                .build();
    }

    private static AgentContext childContext(AgentContext parent, String agentId) {
        return SubAgentContextFactory.create(
                parent, "inspect", "inspect", new ToolCollection(), agentId,
                SubAgentRegistry.TYPE_GENERAL_PURPOSE);
    }

    private static WorkspaceFileReadState readState(String file, int lineCount) {
        return WorkspaceFileReadState.builder()
                .absolutePath(file)
                .offset(1L)
                .limit((long) lineCount)
                .mtimeMs(1L)
                .sizeBytes(lineCount)
                .revisionId("mtime:1:size:" + lineCount)
                .contentHash("hash-" + lineCount)
                .partialView(false)
                .truncatedByTokenCap(false)
                .sourceTool("Read")
                .readAt(System.currentTimeMillis())
                .build();
    }
}
