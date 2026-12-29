package org.wwz.ai.domain.agent.runtime.tool.common.cuteui;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.adapter.port.SessionStatePort;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;

import java.util.HashMap;
import java.util.Map;

public class CuteUiCatalogLoadStateStoreTest {

    private final Map<String, String> data = new HashMap<>();
    private final SessionStatePort port = new SessionStatePort() {
        public Map<String, String> loadAll(String s) { return Map.of(); }
        public String load(String s, String kind) { return data.get(s + "|" + kind); }
        public void upsert(String s, String kind, String json) { data.put(s + "|" + kind, json); }
        public void delete(String s, String kind) { data.remove(s + "|" + kind); }
    };
    private final CuteUiCatalogLoadStateStore store = new CuteUiCatalogLoadStateStore(port);

    private AgentContext ctx(String sessionId) {
        return AgentContext.builder().requestId("r").sessionId(sessionId).build();
    }

    @Test
    public void persistThenHydrateRestoresVersion() {
        store.persist(ctx("s1"), "v1");
        AgentContext second = ctx("s1");
        store.hydrate(second);
        Assert.assertEquals("v1", second.getLoadedCuteUiCatalogVersion());
    }

    @Test
    public void clearAndEmptyVersionRemoveState() {
        AgentContext c = ctx("s1");
        store.persist(c, "v1");
        store.persist(c, null);
        Assert.assertNull(port.load("s1", SessionStatePort.KIND_CUTEUI_CATALOG));
        store.persist(c, "v2");
        store.clear(c);
        Assert.assertNull(port.load("s1", SessionStatePort.KIND_CUTEUI_CATALOG));
    }

    @Test
    public void brokenJsonDoesNotThrow() {
        port.upsert("s1", SessionStatePort.KIND_CUTEUI_CATALOG, "{not-json");
        AgentContext c = ctx("s1");
        store.hydrate(c);
        Assert.assertNull(c.getLoadedCuteUiCatalogVersion());
    }

    @Test
    public void subAgentIsolated() {
        store.persist(ctx("main"), "main-v1");
        AgentContext child = ctx("sub_x");
        store.hydrate(child);
        Assert.assertNull(child.getLoadedCuteUiCatalogVersion());
        store.persist(child, "child-v1");
        store.clear(child);
        Assert.assertNotNull(port.load("main", SessionStatePort.KIND_CUTEUI_CATALOG));
    }
}
