package org.wwz.ai.domain.agent.runtime.tool.common.cuteui;

import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentContextFactory;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRegistry;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.state.AgentStatePaths;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public class CuteUiCatalogLoadStateStoreTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void persistThenHydrateRestoresVersion() throws Exception {
        Path workspace = folder.newFolder("roundtrip").toPath();
        CuteUiCatalogLoadStateStore store = new CuteUiCatalogLoadStateStore();
        AgentContext first = context(workspace, "req-1", null);
        store.persist(first, "v1");

        AgentContext second = context(workspace, "req-2", null);
        store.hydrate(second);

        Assert.assertEquals("v1", second.getLoadedCuteUiCatalogVersion());
    }

    @Test
    public void clearRemovesPersistedState() throws Exception {
        Path workspace = folder.newFolder("clear").toPath();
        CuteUiCatalogLoadStateStore store = new CuteUiCatalogLoadStateStore();
        AgentContext context = context(workspace, "req-clear", null);
        store.persist(context, "v1");

        store.clear(context);

        Assert.assertNull(context.getLoadedCuteUiCatalogVersion());
        Assert.assertFalse(Files.exists(storeFile(workspace, "session-catalog")));
    }

    @Test
    public void brokenJsonDoesNotThrow() throws Exception {
        Path workspace = folder.newFolder("broken").toPath();
        Files.createDirectories(storeFile(workspace, "session-catalog").getParent());
        Files.writeString(storeFile(workspace, "session-catalog"), "{not-json", StandardCharsets.UTF_8);
        AgentContext context = context(workspace, "req-broken", null);

        new CuteUiCatalogLoadStateStore().hydrate(context);

        Assert.assertNull(context.getLoadedCuteUiCatalogVersion());
    }

    @Test
    public void blankWorkspaceDoesNotWriteFile() {
        AgentContext context = AgentContext.builder().requestId("req-blank").build();

        new CuteUiCatalogLoadStateStore().persist(context, "v1");

        Assert.assertNull(context.getLoadedCuteUiCatalogVersion());
    }

    @Test
    public void persistWithEmptyVersionRemovesPreviousSidecar() throws Exception {
        Path workspace = folder.newFolder("empty-version").toPath();
        CuteUiCatalogLoadStateStore store = new CuteUiCatalogLoadStateStore();
        AgentContext context = context(workspace, "req-1", null);
        store.persist(context, "v1");
        Assert.assertTrue(Files.isRegularFile(storeFile(workspace, "session-catalog")));

        store.persist(context, null);

        // 空快照必须删文件，否则下一轮 hydrate 会把上一轮的状态读回来。
        Assert.assertFalse(Files.exists(storeFile(workspace, "session-catalog")));
    }

    @Test
    public void subAgentUsesItsOwnStateFileAndDoesNotTouchMainState() throws Exception {
        Path workspace = folder.newFolder("subagent").toPath();
        CuteUiCatalogLoadStateStore store = new CuteUiCatalogLoadStateStore();
        AgentContext parent = context(workspace, "req-parent", null);
        store.persist(parent, "main-v1");

        AgentContext child = SubAgentContextFactory.create(
                parent, "prompt", "desc", new ToolCollection(), "catalog-child",
                SubAgentRegistry.TYPE_GENERAL_PURPOSE);
        store.hydrate(child);
        Assert.assertNull(child.getLoadedCuteUiCatalogVersion());

        child.setLoadedCuteUiCatalogVersion("child-v1");
        store.persist(child, "child-v1");
        Assert.assertTrue(Files.readString(storeFile(workspace, child.getSessionId()), StandardCharsets.UTF_8)
                .contains("child-v1"));
        Assert.assertTrue(Files.readString(storeFile(workspace, "session-catalog"), StandardCharsets.UTF_8)
                .contains("main-v1"));

        store.clear(child);
        Assert.assertNull(child.getLoadedCuteUiCatalogVersion());
        Assert.assertFalse(Files.exists(storeFile(workspace, child.getSessionId())));
        Assert.assertTrue(Files.isRegularFile(storeFile(workspace, "session-catalog")));
    }

    private AgentContext context(Path workspace, String requestId, String version) {
        return AgentContext.builder()
                .requestId(requestId)
                .sessionId("session-catalog")
                .workspaceRoot(workspace.toString())
                .loadedCuteUiCatalogVersion(version)
                .build();
    }

    private Path storeFile(Path workspace, String sessionId) {
        return AgentStatePaths.agentStateDir(workspace.toString(), sessionId)
                .resolve(CuteUiCatalogLoadStateStore.STORE_FILE_NAME);
    }
}
