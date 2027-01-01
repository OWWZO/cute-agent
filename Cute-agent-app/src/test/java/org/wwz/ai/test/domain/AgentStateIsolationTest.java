package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.adapter.port.SessionStatePort;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentContextFactory;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRegistry;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.state.SkillViewLoadStateStore;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceFileReadState;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadStateStore;

import java.util.HashMap;
import java.util.Map;

/** 状态迁 agent_restart_checkpoints 后：主/子 Agent 按 sessionId 隔离，磁盘无状态文件。 */
public class AgentStateIsolationTest {

    static SessionStatePort fakePort() {
        return new SessionStatePort() {
            private final Map<String, String> data = new HashMap<>();
            public Map<String, String> loadAll(String s) {
                Map<String, String> out = new HashMap<>();
                data.forEach((k, v) -> {
                    if (k.startsWith(s + "\u0000")) out.put(k.substring(s.length() + 1), v);
                });
                return out;
            }
            public String load(String s, String kind) { return data.get(s + "\u0000" + kind); }
            public void upsert(String s, String kind, String json) { data.put(s + "\u0000" + kind, json); }
            public void delete(String s, String kind) { data.remove(s + "\u0000" + kind); }
        };
    }

    @Test
    public void childStateIsolatedFromMainAndReopenHydrates() {
        SessionStatePort port = fakePort();
        WorkspaceReadStateStore readStore = new WorkspaceReadStateStore(port);
        SkillViewLoadStateStore skillStore = new SkillViewLoadStateStore(port);
        AgentContext parent = context("session-main");
        AgentContext child = SubAgentContextFactory.create(parent, "inspect", "inspect",
                new ToolCollection(), "agent-b", SubAgentRegistry.TYPE_GENERAL_PURPOSE);
        Assert.assertEquals("sub_agent-b", child.getSessionId());
        child.markWorkspaceFileRead(readState("workspace/demo.txt", 7));
        child.markSkillViewLoaded("report-design", "hash-1");
        readStore.persist(child);
        skillStore.persist(child);
        Assert.assertNotNull(port.load("sub_agent-b", SessionStatePort.KIND_WORKSPACE_READ));

        AgentContext reloadedMain = context("session-main");
        readStore.hydrate(reloadedMain);
        Assert.assertFalse(reloadedMain.hasWorkspaceFileBeenRead("workspace/demo.txt"));

        AgentContext reopened = context(child.getSessionId());
        readStore.hydrate(reopened);
        skillStore.hydrate(reopened);
        Assert.assertTrue(reopened.hasWorkspaceFileBeenRead("workspace/demo.txt"));
        Assert.assertEquals("hash-1", reopened.getLoadedSkillViewHash("report-design"));

        readStore.clear(child);
        Assert.assertNull(port.load("sub_agent-b", SessionStatePort.KIND_WORKSPACE_READ));
    }

    @Test
    public void blankSessionIdStaysMemoryOnly() {
        SessionStatePort port = fakePort();
        AgentContext context = AgentContext.builder().requestId("req-blank").build();
        context.markWorkspaceFileRead(readState("workspace/demo.txt", 1));
        new WorkspaceReadStateStore(port).persist(context);
        Assert.assertTrue(port.loadAll("").isEmpty());
    }

    private static AgentContext context(String sessionId) {
        return AgentContext.builder().requestId("req-" + sessionId).sessionId(sessionId).build();
    }

    private static WorkspaceFileReadState readState(String file, int lineCount) {
        return WorkspaceFileReadState.builder().absolutePath(file).offset(1L)
                .limit((long) lineCount).mtimeMs(1L).sizeBytes(lineCount)
                .revisionId("mtime:1:size:" + lineCount).contentHash("hash-" + lineCount)
                .partialView(false).truncatedByTokenCap(false).sourceTool("Read")
                .readAt(System.currentTimeMillis()).build();
    }
}
